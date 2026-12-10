package com.horchestra.providers

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.ExportResult
import com.horchestra.logging.LogEntry
import com.horchestra.security.KeyRotationResult
import com.horchestra.security.ProviderSecrets
import com.horchestra.security.SecurityManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ProviderRegistryTestApplication::class)
class ConfiguredProviderRegistryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val security = FakeSecurityManager()
    private lateinit var db: AppDatabase
    private lateinit var manager: InMemoryProviderManager

    @Before fun setUp() {
        context.deleteDatabase("provider-registry-test.db")
        db = openDatabase()
        manager = InMemoryProviderManager()
    }

    @After fun tearDown() {
        if (::db.isInitialized && db.isOpen) db.close()
        context.deleteDatabase("provider-registry-test.db")
    }

    private fun openDatabase() = Room.databaseBuilder(
        context, AppDatabase::class.java, "provider-registry-test.db"
    ).allowMainThreadQueries().build()

    private fun registry() = ConfiguredProviderRegistry(
        db.providerDao(), db.modelDao(), manager, security, OkHttpClient(),
        NoOpErrorLogManager, DefaultExceptionSanitizer(), "test"
    )

    @Test fun providerRestoresAfterDatabaseReopenAndRemovalDeletesCredential() = runBlocking {
        val registry = registry()
        registry.addOpenAiCompatible(
            "test-provider", "Test provider", "https://api.example.test/v1",
            "model-test", "nonProductionTestKey"
        )
        assertNotNull(manager.get("test-provider"))
        assertTrue(security.hasSecret(ProviderSecrets.openAiCompatibleSecretId("test-provider")))

        db.close()
        db = openDatabase()
        manager = InMemoryProviderManager()
        val restoredRegistry = registry()
        restoredRegistry.restoreSavedProviders()

        assertNotNull(manager.get("test-provider"))
        assertEquals(listOf("model-test"), manager.getConfig("test-provider")?.supportedModelIds)

        restoredRegistry.removeProvider("test-provider")
        assertNull(manager.get("test-provider"))
        assertNull(db.providerDao().getById("test-provider"))
        assertTrue(db.modelDao().getForProvider("test-provider").isEmpty())
        assertTrue(!security.hasSecret(ProviderSecrets.openAiCompatibleSecretId("test-provider")))
    }

    @Test fun invalidExternalHttpEndpointIsRejectedBeforePersisting() = runBlocking {
        val error = runCatching {
            registry().addOpenAiCompatible("bad-provider", "Bad", "http://example.test", "model", "key")
        }.exceptionOrNull()
        assertNotNull(error)
        assertNull(db.providerDao().getById("bad-provider"))
    }
}

private class FakeSecurityManager : SecurityManager {
    private val values = mutableMapOf<String, String>()
    override suspend fun storeSecret(secretId: String, plainText: String) { values[secretId] = plainText }
    override suspend fun getSecret(secretId: String): String? = values[secretId]
    override suspend fun deleteSecret(secretId: String) { values.remove(secretId) }
    override suspend fun hasSecret(secretId: String): Boolean = values.containsKey(secretId)
    override suspend fun rotateKey(): KeyRotationResult = KeyRotationResult.Success(values.size)
}

private object NoOpErrorLogManager : ErrorLogManager {
    override fun log(entry: LogEntry) = Unit
    override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?) = emptyList<LogEntry>()
    override suspend fun components() = emptyList<String>()
    override suspend fun providers() = emptyList<String>()
    override suspend fun clear() = 0
    override suspend fun export(from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat, includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?) =
        ExportResult("empty", "1", "test", "1970-01-01T00:00:00Z", ByteArray(0))
}

class ProviderRegistryTestApplication : Application()
