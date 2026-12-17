package com.horchestra.providers

import android.app.Application
import com.horchestra.BoundedTest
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
class ConfiguredProviderRegistryTest : BoundedTest() {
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
        NoOpErrorLogManager, DefaultExceptionSanitizer(), "test", com.horchestra.providers.gigachat.GigaChatCertificateStore(context)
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


    @Test fun allFourNativeProvidersPersistRestoreAndRemoveSecrets() = runBlocking {
        var registry = registry()
        registry.addDeepSeek("deepseekKey", listOf("deepseek-flash"))
        registry.addQwen("qwenKey", listOf("qwen-plus"), "https://workspace.example.test")
        registry.addGigaChat("base64GigaAuthorization", listOf("GigaChat"), "GIGACHAT_API_PERS")
        registry.addYandexGpt("yandexKey", "folder123", listOf("yandexgpt/latest"))

        assertNotNull(manager.get("deepseek"))
        assertNotNull(manager.get("qwen"))
        assertNotNull(manager.get("gigachat"))
        assertNotNull(manager.get("yandexgpt"))
        assertEquals("https://api.deepseek.com", db.providerDao().getById("deepseek")?.endpoint)
        assertTrue(!db.providerDao().getById("deepseek")!!.endpoint.contains("deepseekKey"))

        db.close()
        db = openDatabase()
        manager = InMemoryProviderManager()
        registry = registry()
        val restored = registry.restoreSavedProviders()
        assertEquals(4, restored.restored)
        assertEquals(4, restored.storedProviders)
        assertEquals(4, restored.storedModels)
        assertEquals(4, restored.credentialsPresent)
        assertEquals(0, restored.credentialsUnreadable)
        assertEquals(0, restored.providersWithoutModels)
        assertEquals(0, restored.missingCredentials)
        assertEquals(0, restored.invalidEntries)
        assertNotNull(manager.get("deepseek"))
        assertNotNull(manager.get("qwen"))
        assertNotNull(manager.get("gigachat"))
        assertNotNull(manager.get("yandexgpt"))

        listOf("deepseek", "qwen", "gigachat", "yandexgpt").forEach { registry.removeProvider(it) }
        assertTrue(manager.listConfigs().isEmpty())
        assertNull(db.providerDao().getById("deepseek"))
        assertNull(db.providerDao().getById("qwen"))
        assertNull(db.providerDao().getById("gigachat"))
        assertNull(db.providerDao().getById("yandexgpt"))
        assertTrue(!security.hasSecret(ProviderSecrets.DEEPSEEK_API_KEY))
        assertTrue(!security.hasSecret(ProviderSecrets.QWEN_API_KEY))
        assertTrue(!security.hasSecret(ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY))
        assertTrue(!security.hasSecret(ProviderSecrets.GIGACHAT_SCOPE))
        assertTrue(!security.hasSecret(ProviderSecrets.YANDEXGPT_API_KEY))
        assertTrue(!security.hasSecret(ProviderSecrets.YANDEXGPT_FOLDER_ID))
    }

    @Test fun allFiveProvidersRegisterAndRestoreAfterDatabaseReopen() = runBlocking {
        val registry = registry()
        registry.addOpenAi("openAiTestKey", listOf("gpt-test"))
        registry.addDeepSeek("deepseekTestKey", listOf("deepseek-flash", "deepseek-v4-pro"))
        registry.addQwen("qwenTestKey", listOf("qwen-plus"), "https://workspace.ap-southeast-1.maas.aliyuncs.com")
        registry.addGigaChat("base64AuthorizationKey", listOf("GigaChat-2-Max"), "GIGACHAT_API_PERS")
        registry.addYandexGpt("yandexTestKey", "b1folderid12345", listOf("yandexgpt/latest"))

        assertTrue(manager.get("openai") is com.horchestra.providers.openai.OpenAIProvider)
        assertTrue(manager.get("deepseek") is com.horchestra.providers.deepseek.DeepSeekProvider)
        assertTrue(manager.get("qwen") is com.horchestra.providers.qwen.QwenProvider)
        assertTrue(manager.get("gigachat") is com.horchestra.providers.gigachat.GigaChatProvider)
        assertTrue(manager.get("yandexgpt") is com.horchestra.providers.yandexgpt.YandexGptProvider)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), manager.getConfig("deepseek")?.supportedModelIds)
        assertEquals("https://ai.api.cloud.yandex.net", db.providerDao().getById("yandexgpt")?.endpoint)
        assertTrue(db.providerDao().getById("yandexgpt")?.metadataJson?.contains("b1folderid12345") == true)

        db.close()
        db = openDatabase()
        manager = InMemoryProviderManager()
        val restored = registry().restoreSavedProviders()
        assertEquals(5, restored.restored)
        assertEquals(5, restored.storedProviders)
        assertTrue(manager.get("openai") is com.horchestra.providers.openai.OpenAIProvider)
        assertTrue(manager.get("deepseek") is com.horchestra.providers.deepseek.DeepSeekProvider)
        assertTrue(manager.get("qwen") is com.horchestra.providers.qwen.QwenProvider)
        assertTrue(manager.get("gigachat") is com.horchestra.providers.gigachat.GigaChatProvider)
        assertTrue(manager.get("yandexgpt") is com.horchestra.providers.yandexgpt.YandexGptProvider)
        assertEquals(listOf("yandexgpt/latest"), manager.getConfig("yandexgpt")?.supportedModelIds)

        registry().removeProvider("gigachat")
        assertNull(manager.get("gigachat"))
        assertTrue(!security.hasSecret(ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY))
    }

    @Test fun nativeOpenAiUsesUnifiedRegistryAndRestoresAfterDatabaseReopen() = runBlocking {
        var registry = registry()
        registry.addOpenAi("openAiTestKey", listOf("gpt-test"))

        assertTrue(manager.get("openai") is com.horchestra.providers.openai.OpenAIProvider)
        assertEquals(listOf("gpt-test"), manager.getConfig("openai")?.supportedModelIds)
        assertTrue(security.hasSecret(ProviderSecrets.OPENAI_API_KEY))

        db.close()
        db = openDatabase()
        manager = InMemoryProviderManager()
        registry = registry()
        val restored = registry.restoreSavedProviders()

        assertEquals(1, restored.restored)
        assertTrue(manager.get("openai") is com.horchestra.providers.openai.OpenAIProvider)
        assertEquals(listOf("gpt-test"), manager.getConfig("openai")?.supportedModelIds)

        registry.removeProvider("openai")
        assertNull(manager.get("openai"))
        assertTrue(!security.hasSecret(ProviderSecrets.OPENAI_API_KEY))
    }

    @Test fun providerCanBeReSavedAndRestoredAfterDatabaseReopen() = runBlocking {
        var registry = registry()
        registry.addOpenAiCompatible(
            "repeat-provider", "Repeat provider", "https://api.example.test/v1",
            "model-v1", "firstTestKey"
        )
        registry.addOpenAiCompatible(
            "repeat-provider", "Updated provider", "https://api.example.test/v2",
            "model-v2", "secondTestKey"
        )

        assertEquals("Updated provider", db.providerDao().getById("repeat-provider")?.displayName)
        assertEquals(listOf("model-v2"), db.modelDao().getForProvider("repeat-provider").map { it.modelId })
        assertEquals("secondTestKey", security.getSecret(ProviderSecrets.openAiCompatibleSecretId("repeat-provider")))

        db.close()
        db = openDatabase()
        manager = InMemoryProviderManager()
        registry = registry()
        val restored = registry.restoreSavedProviders()

        assertEquals(1, restored.restored)
        assertEquals(1, restored.storedProviders)
        assertEquals(1, restored.storedModels)
        assertEquals(listOf("model-v2"), manager.getConfig("repeat-provider")?.supportedModelIds)
        assertNotNull(manager.get("repeat-provider"))
    }

    @Test fun emptyRoomRegistryIsReportedExplicitlyWithoutChangingStoredData() = runBlocking {
        val registry = registry()

        val result = registry.restoreSavedProviders()

        assertEquals(0, result.storedProviders)
        assertEquals(0, result.storedModels)
        assertEquals(0, result.restored)
        assertEquals(0, result.missingCredentials)
        assertEquals(0, result.invalidEntries)
        assertTrue(db.providerDao().getAllForRegistry().isEmpty())
        assertTrue(manager.listConfigs().isEmpty())
    }

    @Test fun unreadableCredentialKeepsProviderVisibleAndCanBeReplaced() = runBlocking {
        val registry = registry()
        registry.addOpenAiCompatible("recover-provider", "Recover provider", "https://api.example.test/v1", "model-v1", "oldTestKey")
        val secretId = ProviderSecrets.openAiCompatibleSecretId("recover-provider")
        security.markUnreadable(secretId)

        manager.unregister("recover-provider")
        val restore = registry.restoreSavedProviders()
        assertEquals(1, restore.storedProviders)
        assertEquals(0, restore.restored)
        assertEquals(1, restore.credentialsUnreadable)
        assertNotNull(db.providerDao().getById("recover-provider"))
        assertEquals("Ключ недоступен — повторно введите", registry.getSavedProviderSummaries().single().status)

        registry.replaceCredential("recover-provider", "replacementTestKey")
        assertEquals("replacementTestKey", security.getSecret(secretId))
        assertNotNull(manager.get("recover-provider"))
        assertEquals("Recover provider", db.providerDao().getById("recover-provider")?.displayName)
        assertEquals("https://api.example.test/v1", db.providerDao().getById("recover-provider")?.endpoint)
        assertEquals(listOf("model-v1"), db.modelDao().getForProvider("recover-provider").map { it.modelId })
        assertEquals("Восстановлен", registry.getSavedProviderSummaries().single().status)
    }
    @Test fun credentialReplacementWithoutModelsDoesNotDestroyStoredConfiguration() = runBlocking {
        val registry = registry()
        registry.addOpenAiCompatible(
            "empty-model-provider", "Empty model provider",
            "https://api.example.test/v1", "model-before-loss", "oldSyntheticKey"
        )
        db.modelDao().deleteForProvider("empty-model-provider")
        security.markUnreadable(ProviderSecrets.openAiCompatibleSecretId("empty-model-provider"))

        val error = runCatching {
            registry.replaceCredential("empty-model-provider", "replacementSyntheticKey")
        }.exceptionOrNull()

        assertNotNull("Recovery must fail explicitly when model metadata is missing", error)
        assertTrue(error!!.message.orEmpty().contains("отсутствует список моделей"))
        assertNotNull("Provider metadata must remain in Room", db.providerDao().getById("empty-model-provider"))
        assertEquals(
            "Empty model provider",
            db.providerDao().getById("empty-model-provider")?.displayName
        )
        assertEquals(
            "https://api.example.test/v1",
            db.providerDao().getById("empty-model-provider")?.endpoint
        )
        assertTrue(
            "No replacement credential may be committed without valid provider configuration",
            security.getSecret(ProviderSecrets.openAiCompatibleSecretId("empty-model-provider")) == null
        )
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
    private val unreadable = mutableSetOf<String>()
    fun markUnreadable(secretId: String) { unreadable += secretId }
    override suspend fun storeSecret(secretId: String, plainText: String) {
        values[secretId] = plainText
        unreadable -= secretId
    }
    override suspend fun getSecret(secretId: String): String? = if (secretId in unreadable) null else values[secretId]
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
