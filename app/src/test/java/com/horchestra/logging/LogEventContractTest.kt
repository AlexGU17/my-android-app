package com.horchestra.logging

import com.horchestra.domain.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LogEventContractTest {

    @Test
    fun newUserOperationCreatesCanonicalUuidAndContextCanBeExtended() {
        val context = OperationContext.newUserOperation("conversation-1")
        val requestContext = context.forRequest("request-1")
        val taskContext = requestContext.forTask("task-1", "project-1")

        assertEquals(context.operationId, requestContext.operationId)
        assertEquals(context.operationId, taskContext.operationId)
        assertEquals("conversation-1", taskContext.conversationId)
        assertEquals("request-1", taskContext.requestId)
        assertEquals("task-1", taskContext.taskId)
        assertEquals("project-1", taskContext.projectId)
        assertEquals(context.operationId.value, context.traceId)
    }

    @Test
    fun independentlyCreatedOperationsHaveDifferentIds() {
        val first = OperationContext.newSystemOperation("Worker")
        val second = OperationContext.newSystemOperation("Worker")

        assertNotEquals(first.operationId, second.operationId)
    }

    @Test
    fun operationIdParserRejectsBlankAndNonUuidValues() {
        assertThrows(IllegalArgumentException::class.java) { OperationId.parse(" ") }
        assertThrows(IllegalArgumentException::class.java) { OperationId.parse("request-123") }
    }

    @Test
    fun eventRequiresOperationIdAndStableSourceFields() {
        val operation = OperationContext.newUserOperation()
        val event = LogEvent(
            operationId = operation.operationId,
            level = LogLevel.INFO,
            category = LogEventCategory.CHAT,
            component = "ChatWorkspace",
            eventName = "chat.message.accepted",
            message = "User operation accepted"
        )

        assertEquals(operation.operationId, event.operationId)
        assertEquals(LogEvent.CURRENT_SCHEMA_VERSION, event.schemaVersion)
        assertTrue(event.eventId.isNotBlank())
    }

    @Test
    fun eventRejectsBlankComponentAndUnboundedAttributes() {
        val operationId = OperationId.create()

        assertThrows(IllegalArgumentException::class.java) {
            LogEvent(
                operationId = operationId,
                level = LogLevel.INFO,
                category = LogEventCategory.OTHER,
                component = " ",
                eventName = "event",
                message = "message"
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            LogEvent(
                operationId = operationId,
                level = LogLevel.INFO,
                category = LogEventCategory.OTHER,
                component = "Core",
                eventName = "event",
                message = "message",
                attributes = mapOf("oversized" to "x".repeat(LogEvent.MAX_ATTRIBUTE_VALUE_LENGTH + 1))
            )
        }
    }

    @Test
    fun taskAndRequestIdsDoNotReplaceOperationId() {
        val context = OperationContext.newUserOperation()
            .forRequest("request-1")
            .forTask("task-1")

        assertNotEquals(context.requestId, context.operationId.value)
        assertNotEquals(context.taskId, context.operationId.value)
    }
}
