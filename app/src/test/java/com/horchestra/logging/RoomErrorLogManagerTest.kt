package com.horchestra.logging

import android.app.Application
import com.horchestra.BoundedTest
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.data.ErrorLogEntity
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ErrorLogTestApplication::class)
class RoomErrorLogManagerTest : BoundedTest() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var manager: RoomErrorLogManager

    @Before fun setUp() {
        context.deleteDatabase("error-log-test.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "error-log-test.db")
            .allowMainThreadQueries().build()
        manager = RoomErrorLogManager(
            db.errorLogDao(), DefaultExceptionSanitizer(), "test-version",
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
    }

    @After fun tearDown() {
        if (::db.isInitialized && db.isOpen) db.close()
        context.deleteDatabase("error-log-test.db")
    }


    @Test fun logIsVisibleToAnImmediateQuery() = runBlocking {
        val writerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val asyncManager = RoomErrorLogManager(
                db.errorLogDao(), DefaultExceptionSanitizer(), "test-version", writerScope
            )
            val now = System.currentTimeMillis()
            asyncManager.log(
                LogEntry(
                    id = "chat-selected", timestamp = now, level = LogLevel.INFO,
                    errorCode = ErrorCode.UNKNOWN_ERROR, component = "ChatWorkspace",
                    requestId = "conversation-1", message = "Выбран чат",
                    appVersion = "test-version", relatedToUserOperation = true,
                    operationStage = "chat_selected"
                )
            )

            val result = asyncManager.query(
                now - 1_000L, now + 1_000L, setOf(LogLevel.INFO), "ChatWorkspace", null
            )

            assertTrue(result.any { it.id == "chat-selected" && it.message == "Выбран чат" })
        } finally {
            writerScope.cancel()
        }
    }

    @Test fun logAndAwaitPersistsChatSelectionAndDaoReturnsDiagnosticsFilters() = runBlocking {
        val timestamp = System.currentTimeMillis()
        val entry = LogEntry(
            id = "chat-selected-await",
            timestamp = timestamp,
            level = LogLevel.INFO,
            errorCode = ErrorCode.UNKNOWN_ERROR,
            component = "ChatWorkspace",
            requestId = "conversation-await",
            message = "Выбран чат",
            appVersion = "test-version",
            relatedToUserOperation = true,
            operationStage = "chat_selected"
        )
        val beforeCount = db.errorLogDao().countTotal()

        // Stage 1: the awaited Room write must commit a row before returning.
        manager.logAndAwait(entry)
        assertEquals(beforeCount + 1, db.errorLogDao().countTotal())

        // Stage 2: the exact level/component filters used by Diagnostics must return it.
        val filtered = db.errorLogDao().getFiltered(
            timestamp - 1_000L,
            timestamp + 1_000L,
            listOf(LogLevel.INFO.name),
            "ChatWorkspace",
            null
        )
        val persisted = filtered.singleOrNull { it.id == entry.id }
        assertNotNull("Room row exists, but Diagnostics DAO filters excluded it", persisted)
        assertEquals("chat_selected", persisted!!.operationStage)
        assertEquals("Выбран чат", persisted.message)
        assertEquals("conversation-await", persisted.requestId)
    }

    @Test fun jsonAndTxtExportsContainFilteredSanitisedRecords() = runBlocking {
        db.errorLogDao().insert(entry("1", 100L, "api_key=sampleSecretCredentialValue0123456789", "network"))
        db.errorLogDao().insert(entry("2", 200L, "ordinary failure", "storage"))

        val json = manager.export(0L, 150L, setOf(LogLevel.ERROR), ExportFormat.JSON, true)
            .content.toString(Charsets.UTF_8)
        val txt = manager.export(0L, 150L, setOf(LogLevel.ERROR), ExportFormat.TXT, true)
            .content.toString(Charsets.UTF_8)

        assertTrue(json.contains("\"records\""))
        assertTrue(json.contains("network"))
        assertFalse(json.contains("storage"))
        assertFalse(json.contains("sampleSecretCredentialValue0123456789"))
        assertTrue(json.contains("***"))
        assertTrue(txt.contains("network"))
        assertTrue(txt.contains("exceptionClass:"))
        assertFalse(txt.contains("storage"))
        assertFalse(txt.contains("sampleSecretCredentialValue0123456789"))
    }

    @Test fun queryAppliesComponentAndProviderFilters() = runBlocking {
        db.errorLogDao().insert(entry("1", 100L, "failure one", "network", "provider-a"))
        db.errorLogDao().insert(entry("2", 110L, "failure two", "storage", "provider-b"))

        val filtered = manager.query(0L, 200L, setOf(LogLevel.ERROR), "network", "provider-a")

        assertTrue(filtered.size == 1)
        assertTrue(filtered.single().id == "1")
    }

    private fun entry(id: String, timestamp: Long, message: String, component: String, provider: String? = null) =
        ErrorLogEntity(
            id = id, timestamp = timestamp, level = LogLevel.ERROR.name,
            errorCode = "UNKNOWN_ERROR", component = component, providerId = provider,
            modelId = null, requestId = null, message = message, exceptionClass = "java.io.IOException",
            exceptionMessage = null, stackSummary = null, appVersion = "test", relatedToUserOperation = true
        )
}

class ErrorLogTestApplication : Application()
