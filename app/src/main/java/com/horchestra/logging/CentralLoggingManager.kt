package com.horchestra.logging

import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.data.dao.LogEventDao
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class LogEventFilter(
    val minimumLevel: com.horchestra.domain.LogLevel = com.horchestra.domain.LogLevel.DEBUG,
    val enabledCategories: Set<LogEventCategory> = LogEventCategory.entries.toSet(),
    val excludedComponents: Set<String> = emptySet()
)

interface CentralLoggingManager {
    suspend fun emit(event: LogEvent)
    /** Durable audit/security route; bypasses diagnostic filters and propagates persistence failures. */
    suspend fun emitCritical(event: LogEvent)
    suspend fun eventsForOperation(operationId: OperationId): List<LogEventEntity>
    suspend fun recentOperations(limit: Int = 100): List<LogOperationEntity>
    suspend fun distinctComponents(): List<String>
    suspend fun distinctProviders(): List<String>
    suspend fun search(
        from: Long, to: Long, operationId: OperationId? = null,
        component: String? = null, category: LogEventCategory? = null,
        level: com.horchestra.domain.LogLevel? = null, providerId: String? = null, limit: Int = 500
    ): List<LogEventEntity>
}

/**
 * Shared Core/HODS event pipeline: normalize -> correlate -> filter -> sanitize -> route to Room.
 * Existing error_logs and its ErrorLogManager remain untouched and continue serving legacy diagnostics.
 */
@Singleton
class RoomCentralLoggingManager @Inject constructor(
    private val dao: LogEventDao,
    private val sanitizer: ExceptionSanitizer
) : CentralLoggingManager {
    @Volatile var filter: LogEventFilter = LogEventFilter()
    private class OperationLock {
        val semaphore = Semaphore(1)
        var references: Int = 0
    }
    private val operationLocks = ConcurrentHashMap<String, OperationLock>()
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    override suspend fun emit(event: LogEvent) = persist(event, force = false)

    override suspend fun emitCritical(event: LogEvent) = persist(event, force = true)

    private suspend fun persist(event: LogEvent, force: Boolean) {
        val normalized = normalize(event)
        val activeFilter = filter
        val lifecycle = normalized.category == LogEventCategory.LIFECYCLE
        if (!force && !lifecycle && normalized.level.ordinal < activeFilter.minimumLevel.ordinal) return
        if (!force && !lifecycle && normalized.category !in activeFilter.enabledCategories) return
        if (!force && !lifecycle && normalized.component in activeFilter.excludedComponents) return

        val safe = sanitize(normalized)
        val key = safe.operationId.value
        withOperationLock(key) {
            val previous = dao.operation(key)
            val finished = safe.category == LogEventCategory.LIFECYCLE &&
                safe.status in setOf(LogEventStatus.SUCCESS, LogEventStatus.FAILED, LogEventStatus.CANCELLED, LogEventStatus.REJECTED)
            val isLatestEvent = previous == null || safe.timestamp >= previous.updatedAt
            val operation = LogOperationEntity(
                operationId = key,
                traceId = previous?.traceId ?: safe.traceId,
                parentOperationId = safe.parentOperationId?.value ?: previous?.parentOperationId,
                conversationId = safe.conversationId ?: previous?.conversationId,
                projectId = safe.projectId ?: previous?.projectId,
                taskId = safe.taskId ?: previous?.taskId,
                requestId = safe.requestId ?: previous?.requestId,
                startedAt = minOf(previous?.startedAt ?: safe.timestamp, safe.timestamp),
                updatedAt = maxOf(previous?.updatedAt ?: safe.timestamp, safe.timestamp),
                finishedAt = if (finished && isLatestEvent) maxOf(previous?.finishedAt ?: safe.timestamp, safe.timestamp) else previous?.finishedAt,
                status = if (finished && isLatestEvent) safe.status.name else previous?.status ?: LogEventStatus.STARTED.name,
                lastComponent = if (isLatestEvent) safe.component else previous?.lastComponent,
                lastEventName = if (isLatestEvent) safe.eventName else previous?.lastEventName,
                eventCount = (previous?.eventCount ?: 0L) + 1L
            )
            dao.persist(safe.toEntity(), operation)
        }
    }


    private suspend fun withOperationLock(key: String, block: suspend () -> Unit) {
        val lock = operationLocks.compute(key) { _, current ->
            (current ?: OperationLock()).also { it.references += 1 }
        }!!
        try {
            lock.semaphore.withPermit { block() }
        } finally {
            operationLocks.computeIfPresent(key) { _, current ->
                current.references -= 1
                if (current.references == 0) null else current
            }
        }
    }

    private fun normalize(event: LogEvent): LogEvent = event.copy(
        eventId = event.eventId.trim(),
        component = event.component.trim().take(96),
        eventName = event.eventName.trim().take(128),
        message = event.message.trim().take(2048),
        traceId = event.traceId.trim().ifBlank { event.operationId.value },
        timestamp = event.timestamp.coerceAtLeast(1L),
        attributes = event.attributes.entries
            .sortedBy { it.key }
            .take(LogEvent.MAX_ATTRIBUTES)
            .associate { it.key.trim().take(LogEvent.MAX_ATTRIBUTE_KEY_LENGTH) to it.value.take(LogEvent.MAX_ATTRIBUTE_VALUE_LENGTH) }
    )

    private fun sanitize(event: LogEvent): LogEvent = event.copy(
        message = sanitizer.sanitizeMessage(event.message, emptySet()),
        exceptionClass = event.exceptionClass?.take(160),
        errorCode = event.errorCode?.let { sanitizer.sanitizeMessage(it, emptySet()).take(96) },
        operationStage = event.operationStage?.let { sanitizer.sanitizeMessage(it, emptySet()).take(128) },
        attributes = event.attributes.mapValues { (key, value) ->
            if (key.equals("authorization_decision", ignoreCase = true)) sanitizer.sanitizeMessage(value, emptySet()).take(LogEvent.MAX_ATTRIBUTE_VALUE_LENGTH)
            else if (key.contains(Regex("(?i)(token|secret|password|passwd|api[_-]?key|authorization|cookie)"))) "***"
            else sanitizer.sanitizeMessage(value, emptySet()).take(LogEvent.MAX_ATTRIBUTE_VALUE_LENGTH)
        }
    )

    private fun LogEvent.toEntity() = LogEventEntity(
        eventId, operationId.value, timestamp, level.name, category.name, component,
        eventName, message, status.name, parentEventId, parentOperationId?.value, traceId, spanId, requestId,
        conversationId, projectId, taskId, agentId, providerId, modelId, buildId,
        testExecutionId, gitOperationId, durationMs, errorCode, exceptionClass,
        operationStage, json.encodeToString(attributes), schemaVersion
    )

    override suspend fun eventsForOperation(operationId: OperationId) =
        dao.eventsForOperation(operationId.value)

    override suspend fun recentOperations(limit: Int) = dao.recentOperations(limit.coerceIn(1, 1000))
    override suspend fun distinctComponents() = dao.distinctComponents()
    override suspend fun distinctProviders() = dao.distinctProviders()

    override suspend fun search(
        from: Long, to: Long, operationId: OperationId?, component: String?,
        category: LogEventCategory?, level: com.horchestra.domain.LogLevel?, providerId: String?, limit: Int
    ) = dao.search(from, to, operationId?.value, component, category?.name, level?.name, providerId, limit.coerceIn(1, 5000))
}
