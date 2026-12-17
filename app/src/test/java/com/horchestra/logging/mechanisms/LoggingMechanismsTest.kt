package com.horchestra.logging.mechanisms

import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.OperationContext
import com.horchestra.logging.OperationId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test
    fun securityAuditUsesDurableCriticalRouteAndRecordsDeniedDecision() = runTest {
        val manager = RecordingManager()
        val context = OperationContext.newSystemOperation()
        SecurityAuditLogger(manager).record(context, "user-7", "LOGIN", "SESSION", "session-2", SecurityOutcome.DENIED, "MFA_REQUIRED")

        assertTrue(manager.ordinary.isEmpty())
        val event = manager.critical.single()
        assertEquals(context.operationId, event.operationId)
        assertEquals("REJECTED", event.status.name)
        assertEquals("SECURITY", event.category.name)
        assertEquals("DENIED", event.attributes["outcome"])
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

        val event = manager.ordinary.single()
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
