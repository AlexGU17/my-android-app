package com.horchestra.security

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.RoomCentralLoggingManager
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.OperationId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AuditedSecurityManagerTest {
    private lateinit var database: AppDatabase
    private lateinit var central: CentralLoggingManager
    private lateinit var delegate: InMemorySecurityManager

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        delegate = InMemorySecurityManager()
    }

    @After fun tearDown() { database.close() }

    @Test fun credentialMutationIsDurablyAuditedWithoutSecretMaterial() = runTest {
        val manager = AuditedSecurityManager(delegate, SecurityAuditLogger(central))
        val rawSecret = "synthetic-api-key-never-store-in-logs"
        manager.storeSecret("provider_secret.openai.api_key", rawSecret)
        assertEquals(rawSecret, manager.getSecret("provider_secret.openai.api_key"))

        val events = database.logEventDao().search(
            from = 0L, to = Long.MAX_VALUE, operationId = null,
            component = "SecurityAuditLogger", category = "SECURITY",
            level = null, providerId = null, limit = 20
        )
        assertEquals(2, events.size)
        assertEquals(setOf("STARTED", "SUCCESS"), events.map { it.status }.toSet())
        assertEquals(1, events.map { it.operationId }.distinct().size)
        assertTrue(events.all { it.eventName == "security.credential.store" })
        assertTrue(events.all { it.attributesJson.contains("openai") })
        assertFalse(events.any { it.message.contains(rawSecret) || it.attributesJson.contains(rawSecret) })
    }

    @Test fun securityMutationFailsClosedWhenAuditStorageIsUnavailable() = runTest {
        val failingAudit = object : CentralLoggingManager by central {
            override suspend fun emitCritical(event: LogEvent) {
                throw IllegalStateException("audit unavailable")
            }
        }
        val manager = AuditedSecurityManager(delegate, SecurityAuditLogger(failingAudit))
        val failure = runCatching {
            manager.storeSecret("provider_secret.openai.api_key", "synthetic-secret")
        }.exceptionOrNull()
        assertEquals("audit unavailable", failure?.message)
        assertFalse(delegate.hasSecret("provider_secret.openai.api_key"))
    }

    @Test fun keyRotationRecordsAggregateResultOnly() = runTest {
        val manager = AuditedSecurityManager(delegate, SecurityAuditLogger(central))
        val result = manager.rotateKey()
        assertTrue(result is KeyRotationResult.Success)
        val events = database.logEventDao().search(
            from = 0L, to = Long.MAX_VALUE, operationId = null,
            component = "SecurityAuditLogger", category = "SECURITY",
            level = null, providerId = null, limit = 20
        )
        assertEquals(2, events.size)
        assertTrue(events.all { it.eventName == "security.keystore.rotate" })
        val successEvent = events.single { it.status == "SUCCESS" }
        val startedEvent = events.single { it.status == "STARTED" }
        assertTrue(successEvent.attributesJson.contains("migrated_credential_count"))
        assertFalse(startedEvent.attributesJson.contains("migrated_credential_count"))
    }

    private class InMemorySecurityManager : SecurityManager {
        private val values = mutableMapOf<String, String>()
        override suspend fun storeSecret(secretId: String, plainText: String) { values[secretId] = plainText }
        override suspend fun getSecret(secretId: String): String? = values[secretId]
        override suspend fun deleteSecret(secretId: String) { values.remove(secretId) }
        override suspend fun hasSecret(secretId: String): Boolean = values.containsKey(secretId)
        override suspend fun rotateKey(): KeyRotationResult = KeyRotationResult.Success(values.size)
    }
}
