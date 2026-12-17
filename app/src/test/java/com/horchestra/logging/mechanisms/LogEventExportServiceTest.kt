package com.horchestra.logging.mechanisms

import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.OperationId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogEventExportServiceTest {
    private class FakeLogging(private val rows: List<LogEventEntity>) : CentralLoggingManager {
        override suspend fun emit(event: LogEvent) = Unit
        override suspend fun emitCritical(event: LogEvent) = Unit
        override suspend fun eventsForOperation(operationId: OperationId): List<LogEventEntity> = emptyList()
        override suspend fun recentOperations(limit: Int): List<LogOperationEntity> = emptyList()
        override suspend fun distinctComponents(): List<String> = emptyList()
        override suspend fun distinctProviders(): List<String> = emptyList()
        override suspend fun search(from: Long, to: Long, operationId: OperationId?, component: String?, category: LogEventCategory?, level: LogLevel?, providerId: String?, limit: Int): List<LogEventEntity> = rows.take(limit)
    }

    @Test
    fun jsonExportEscapesTextAndPreservesStructuredAttributes() = runTest {
        val row = LogEventEntity(
            eventId = "e1", operationId = OperationId.create().value, timestamp = 10,
            level = "INFO", category = "OTHER", component = "Test", eventName = "EXPORTED",
            message = "line 1\\n\\"line 2\\"", status = "SUCCESS",
            parentEventId = null, parentOperationId = null, traceId = "trace",
            spanId = null, requestId = null, conversationId = null, projectId = null,
            taskId = null, agentId = null, providerId = null, modelId = null, buildId = null,
            testExecutionId = null, gitOperationId = null, durationMs = null, errorCode = null,
            exceptionClass = null, operationStage = null,
            attributesJson = "{\\"safe\\":\\"yes\\"}", schemaVersion = 1
        )
        val result = LogEventExportService(FakeLogging(listOf(row)))
            .export(1, 100, LogExportFormat.JSON)
        val json = result.content.toString(Charsets.UTF_8)
        assertEquals(1, result.recordCount)
        assertTrue(json.startsWith("[{"))
        assertTrue(json.contains("\\\\n"))
        assertTrue(json.contains("line 2"))
        assertTrue(json.contains("\\"attributes\\":{\\"safe\\":\\"yes\\"}"))
    }
}
