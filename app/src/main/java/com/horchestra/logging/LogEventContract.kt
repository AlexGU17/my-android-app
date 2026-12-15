package com.horchestra.logging

import com.horchestra.domain.LogLevel
import java.util.UUID

/**
 * Stable identifier for one logical end-to-end operation across Core and HODS.
 *
 * requestId, taskId and eventId are not substitutes for this identifier.
 * A child operation that belongs to the same user/system operation must reuse
 * the same OperationId.
 */
@JvmInline
value class OperationId private constructor(val value: String) {
    companion object {
        fun create(): OperationId = OperationId(UUID.randomUUID().toString())

        fun parse(value: String): OperationId {
            val normalized = value.trim()
            require(normalized.isNotEmpty()) { "operation_id must not be blank" }
            // Canonical UUIDs prevent accidental use of request/task identifiers.
            return OperationId(UUID.fromString(normalized).toString())
        }
    }

    override fun toString(): String = value
}

/**
 * Immutable correlation context passed explicitly across Core and HODS boundaries.
 * Background operations must create their own context instead of emitting events
 * without an operation identifier.
 */
data class OperationContext(
    val operationId: OperationId,
    val traceId: String = operationId.value,
    val parentOperationId: OperationId? = null,
    val conversationId: String? = null,
    val projectId: String? = null,
    val taskId: String? = null,
    val requestId: String? = null
) {
    init {
        require(traceId.isNotBlank()) { "trace_id must not be blank" }
    }

    fun forRequest(requestId: String): OperationContext {
        require(requestId.isNotBlank()) { "request_id must not be blank" }
        return copy(requestId = requestId)
    }

    fun forTask(taskId: String, projectId: String? = this.projectId): OperationContext {
        require(taskId.isNotBlank()) { "task_id must not be blank" }
        return copy(taskId = taskId, projectId = projectId)
    }

    companion object {
        fun newUserOperation(conversationId: String? = null): OperationContext =
            OperationContext(
                operationId = OperationId.create(),
                conversationId = conversationId
            )

        fun newSystemOperation(component: String): OperationContext {
            require(component.isNotBlank()) { "component must not be blank" }
            return OperationContext(operationId = OperationId.create())
        }
    }
}

enum class LogEventCategory {
    LIFECYCLE, PROVIDER, NETWORK, ROUTING, EMBEDDING, ANALYSIS, CHAT,
    HODS_TASK, AGENT, BUILD, TEST, GIT, CODE_CHANGE, AUTHORIZATION,
    STORAGE, SECURITY, DIAGNOSTICS, OTHER
}

enum class LogEventStatus {
    STARTED, SUCCESS, FAILED, CANCELLED, REJECTED, INFO
}

/**
 * Canonical, subsystem-neutral event contract.
 *
 * Keep attributes structured and allowlisted. Never put prompts, model responses,
 * raw HTTP bodies, source code, credentials or other secrets in this object.
 */
data class LogEvent(
    val eventId: String = UUID.randomUUID().toString(),
    val operationId: OperationId,
    val timestamp: Long = System.currentTimeMillis(),
    val level: LogLevel,
    val category: LogEventCategory,
    val component: String,
    val eventName: String,
    val message: String,
    val status: LogEventStatus = LogEventStatus.INFO,
    val parentEventId: String? = null,
    val traceId: String = operationId.value,
    val spanId: String? = null,
    val requestId: String? = null,
    val conversationId: String? = null,
    val projectId: String? = null,
    val taskId: String? = null,
    val agentId: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val buildId: String? = null,
    val testExecutionId: String? = null,
    val gitOperationId: String? = null,
    val durationMs: Long? = null,
    val errorCode: String? = null,
    val exceptionClass: String? = null,
    val operationStage: String? = null,
    val attributes: Map<String, String> = emptyMap(),
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    init {
        require(eventId.isNotBlank()) { "event_id must not be blank" }
        require(timestamp > 0) { "timestamp must be positive" }
        require(component.isNotBlank()) { "component must not be blank" }
        require(eventName.isNotBlank()) { "event_name must not be blank" }
        require(message.isNotBlank()) { "message must not be blank" }
        require(traceId.isNotBlank()) { "trace_id must not be blank" }
        require(durationMs == null || durationMs >= 0) { "duration_ms must not be negative" }
        require(schemaVersion == CURRENT_SCHEMA_VERSION) { "Unsupported log event schema version: $schemaVersion" }
        require(attributes.size <= MAX_ATTRIBUTES) { "Too many event attributes" }
        require(attributes.all { (key, value) ->
            key.isNotBlank() && key.length <= MAX_ATTRIBUTE_KEY_LENGTH &&
                value.length <= MAX_ATTRIBUTE_VALUE_LENGTH
        }) { "Event attributes exceed safe size limits" }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_ATTRIBUTES = 32
        const val MAX_ATTRIBUTE_KEY_LENGTH = 64
        const val MAX_ATTRIBUTE_VALUE_LENGTH = 512
    }
}
