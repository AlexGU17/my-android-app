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

class LoggingMechanismCoverageTest {
    private class Sink : CentralLoggingManager {
        val events = mutableListOf<LogEvent>()
        val critical = mutableListOf<LogEvent>()
        override suspend fun emit(event: LogEvent) { events += event }
        override suspend fun emitCritical(event: LogEvent) { critical += event }
        override suspend fun eventsForOperation(operationId: OperationId): List<LogEventEntity> = emptyList()
        override suspend fun recentOperations(limit: Int): List<LogOperationEntity> = emptyList()
        override suspend fun distinctComponents(): List<String> = emptyList()
        override suspend fun distinctProviders(): List<String> = emptyList()
        override suspend fun search(from: Long, to: Long, operationId: OperationId?, component: String?, category: LogEventCategory?, level: LogLevel?, providerId: String?, limit: Int): List<LogEventEntity> = emptyList()
    }

    @Test
    fun systemLifecycleRecordsStartStopAndRestore() = runTest {
        val sink = Sink()
        val logger = SystemEventLogger(sink)
        val context = OperationContext.newSystemOperation()
        logger.started(context)
        logger.stopped(context)
        logger.restored(context)
        assertEquals(listOf("SYSTEM_STARTED", "SYSTEM_STOPPED", "SYSTEM_RESTORED"), sink.events.map { it.eventName })
    }

    @Test
    fun databaseOpenRecordsDatabaseNameAndSchemaVersion() = runTest {
        val sink = Sink()
        val context = OperationContext.newSystemOperation()
        DatabaseEventLogger(sink).opened(context, "h-orchestra.db", 5)

        val event = sink.events.single()
        assertEquals(context.operationId, event.operationId)
        assertEquals("DB_OPENED", event.eventName)
        assertEquals("STORAGE", event.category.name)
        assertEquals("SUCCESS", event.status.name)
        assertEquals("h-orchestra.db", event.attributes["database"])
        assertEquals("5", event.attributes["schema_version"])
    }

    @Test
    fun databaseFailureUsesCriticalRouteAndCarriesOnlySafeMetadata() = runTest {
        val sink = Sink()
        DatabaseEventLogger(sink).operation(OperationContext.newSystemOperation(), "log_events", "insert", false, error = IllegalStateException("raw exception"))
        val event = sink.critical.single()
        assertEquals("STORAGE", event.category.name)
        assertEquals("FAILED", event.status.name)
        assertEquals("log_events", event.attributes["table"])
        assertEquals(IllegalStateException::class.java.name, event.exceptionClass)
        assertTrue(event.message == "Database operation failed")
    }

    @Test
    fun hodsAgentFailureIsAuditable() = runTest {
        val sink = Sink()
        HodsLifecycleLogger(sink).executionFinished(OperationContext.newSystemOperation(), "agent-1", false, 250, IllegalStateException())
        val event = sink.critical.single()
        assertEquals("agent-1", event.agentId)
        assertEquals("FAILED", event.status.name)
        assertEquals(250L, event.durationMs)
    }

    @Test
    fun orchestratorDecisionRecordsProviderAndFallbackReason() = runTest {
        val sink = Sink()
        OrchestratorDecisionLogger(sink).providerSelected(OperationContext.newUserOperation(), "provider-a", "model-b", "TIMEOUT_FALLBACK", true)
        val event = sink.events.single()
        assertEquals("provider-a", event.providerId)
        assertEquals("true", event.attributes["fallback"])
        assertEquals("TIMEOUT_FALLBACK", event.attributes["reason_code"])
    }

    @Test
    fun completedStreamIsRecordedAsSuccess() = runTest {
        val sink = Sink()
        StreamingLifecycleLogger(sink).terminal(OperationContext.newSystemOperation(), StreamTerminalState.COMPLETED, 450)
        val event = sink.events.single()
        assertEquals("SUCCESS", event.status.name)
        assertEquals(450L, event.durationMs)
    }

    @Test
    fun coreHodsReturnFailureUsesCriticalRoute() = runTest {
        val sink = Sink()
        OperationCorrelationLogger(sink).returned(OperationContext.newSystemOperation(), "HODS", false)
        assertEquals("FAILED", sink.critical.single().status.name)
    }
}
