package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext

internal suspend fun CentralLoggingManager.recordMechanismEvent(
    context: OperationContext,
    component: String,
    eventName: String,
    message: String,
    category: LogEventCategory,
    status: LogEventStatus = LogEventStatus.INFO,
    level: LogLevel = LogLevel.INFO,
    attributes: Map<String, String> = emptyMap(),
    durationMs: Long? = null,
    errorCode: String? = null,
    exception: Throwable? = null,
    critical: Boolean = false,
    agentId: String? = null,
    providerId: String? = null
) {
    val event = LogEvent(
        operationId = context.operationId,
        traceId = context.traceId,
        parentOperationId = context.parentOperationId,
        conversationId = context.conversationId,
        projectId = context.projectId,
        taskId = context.taskId,
        requestId = context.requestId,
        component = component,
        eventName = eventName,
        message = message,
        category = category,
        status = status,
        level = level,
        attributes = attributes,
        durationMs = durationMs,
        errorCode = errorCode,
        exceptionClass = exception?.javaClass?.name,
        agentId = agentId,
        providerId = providerId
    )
    if (critical) emitCritical(event) else emit(event)
}

internal fun safeAttributes(values: Map<String, String>): Map<String, String> =
    values.entries.asSequence()
        .filter { (key, _) -> key.isNotBlank() && !key.contains(Regex("(?i)(token|secret|password|api[_-]?key|authorization|cookie)")) }
        .take(LogEvent.MAX_ATTRIBUTES)
        .associate { (key, value) -> key.take(LogEvent.MAX_ATTRIBUTE_KEY_LENGTH) to value.take(LogEvent.MAX_ATTRIBUTE_VALUE_LENGTH) }
