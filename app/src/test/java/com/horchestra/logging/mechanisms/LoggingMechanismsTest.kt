package com.horchestra.logging.mechanisms

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.OperationContext
import com.horchestra.logging.OperationId
import com.horchestra.logging.RoomCentralLoggingManager
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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
class LoggingMechanismsTest {
    private class RecordingManager : CentralLoggingManager {
        val ordinary = mutableListOf<LogEvent>()
        val critical = mutableListOf<LogEvent>()
        var searchRows: List<LogEventEntity> = emptyList()
        override suspend fun emit(event: LogEvent) { ordinary += event }
        override suspend fun emitCritical(event: LogEvent) { critical += event }
        override suspend fun eventsForOperation(operationId: OperationId): List<LogEventEntity> = emptyList()
        override suspend fun recentOperations(limit: Int): List<LogOperationEntity> = emptyList()
        override suspend fun distinctComponents(): List<String> = emptyList()
        override suspend fun distinctProviders(): List<String> = emptyList()
        override suspend fun search(from: Long, to: Long, operationId: OperationId?, component: String?, category: LogEventCategory?, level: LogLevel?, providerId: String?, limit: Int): List<LogEventEntity> = searchRows.take(limit)
    }

    private lateinit var database: AppDatabase
    private lateinit var auditLogger: HodsAuditLogger

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val sanitizer = DefaultExceptionSanitizer()
        auditLogger = HodsAuditLogger(
            database,
            RoomCentralLoggingManager(database.logEventDao(), sanitizer),
            sanitizer
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun securityAuditUsesDurableCriticalRouteAndRecordsDeniedDecision() = runTest {
        val context = OperationContext.newSystemOperation()
        SecurityAuditLogger(auditLogger).record(
            context = context,
            actorId = "user-7",
            action = "LOGIN",
            resourceType = "SESSION",
            resourceId = "session-2",
            outcome = SecurityOutcome.DENIED,
            reasonCode = "MFA_REQUIRED"
        )

        val audit = database.agentAuditDao().getForTask("session-2").single()
        val event = database.logEventDao().eventsForOperation(context.operationId.value).single()
        assertEquals(context.operationId.value, audit.operationId)
        assertEquals(event.eventId, audit.eventId)
        assertEquals("REJECTED", event.status)
        assertEquals("SECURITY", event.category)
        assertEquals("DENIED", JSONObject(event.attributesJson).getString("authorization_decision"))
    }

    @Test
    fun streamingInterruptedIsNotReportedAsSuccess() = runTest {
        val manager = RecordingManager()
        val context = OperationContext.newUserOperation()
        StreamingLifecycleLogger(manager).terminal(context, StreamTerminalState.INTERRUPTED, 1200, "CONNECTION_DROPPED")

        val event = manager.critical.single()
        assertEquals("CANCELLED", event.status.name)
        assertEquals("STREAM_INTERRUPTED", event.errorCode)
    }

    @Test
    fun coreHodsHandoffRetainsOperationAndTraceIdentifiers() = runTest {
        val manager = RecordingManager()
        val context = OperationContext.newUserOperation("conversation-1").copy(traceId = "trace-1")
        OperationCorrelationLogger(manager).handoff(context, "HODS", "handoff-1")

        val event = manager.critical.single()
        assertEquals(context.operationId, event.operationId)
        assertEquals(context.traceId, event.traceId)
        assertEquals(context.conversationId, event.conversationId)
    }

    @Test
    fun executionChangeNeverStoresPatchBody() = runTest {
        val manager = RecordingManager()
        val context = OperationContext.newSystemOperation()
        ExecutionChangeLogger(manager).record(context, "src/Main.kt", ChangeAction.PATCH_APPLIED, patchId = "patch-4")

        val event = manager.ordinary.single()
        assertFalse(event.message.contains("source code"))
        assertEquals("patch-4", event.attributes["patch_id"])
    }

    @Test
    fun performanceSnapshotRejectsInvalidMetrics() {
        try {
            PerformanceSnapshot(cpuPercent = 101.0)
            throw AssertionError("Expected invalid CPU percentage to be rejected")
        } catch (_: IllegalArgumentException) {
            assertTrue(true)
        }
    }

    @Test
    fun criticalFailureIsNotFilteredThroughOrdinaryRoute() = runTest {
        val manager = RecordingManager()
        CriticalEventEmitter(manager).failed(OperationContext.newSystemOperation(), "HODS.Build", "BUILD_FAILED", "BUILD_ERROR")
        assertTrue(manager.ordinary.isEmpty())
        assertEquals("CRITICAL", manager.critical.single().level.name)
    }
}
