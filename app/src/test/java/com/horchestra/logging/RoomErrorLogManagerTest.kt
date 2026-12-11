package com.horchestra.logging

import android.app.Application
import com.horchestra.BoundedTest
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.data.ErrorLogEntity
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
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
