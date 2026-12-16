package com.horchestra.logging

import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.data.dao.LogEventDao
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CentralLoggingManagerTest {
    private class InMemoryLogEventDao : LogEventDao {
        val events = mutableListOf<LogEventEntity>()
        val operations = mutableMapOf<String, LogOperationEntity>()
        var failWrites: Boolean = false

        override suspend fun insertEvent(event: LogEventEntity) { events += event }
        override suspend fun upsertOperation(operation: LogOperationEntity) {
            operations[operation.operationId] = operation
        }
        override suspend fun persist(event: LogEventEntity, operation: LogOperationEntity) {
            if (failWrites) throw IllegalStateException("disk unavailable")
            upsertOperation(operation)
            insertEvent(event)
        }
        override suspend fun eventsForOperation(operationId: String) =
            events.filter { it.operationId == operationId }.sortedBy { it.timestamp }
        override suspend fun operation(operationId: String) = operations[operationId]
        override suspend fun search(
            from: Long, to: Long, operationId: String?, component: String?,
            category: String?, level: String?, providerId: String?, limit: Int
        ) = events.filter {
            it.timestamp in from..to &&
                (operationId == null || it.operationId == operationId) &&
                (component == null || it.component == component) &&
                (category == null || it.category == category) &&
                (level == null || it.level == level) &&
                (providerId == null || it.providerId == providerId)
        }.take(limit)
        override suspend fun recentOperations(limit: Int) =
            operations.values.sortedByDescending { it.updatedAt }.take(limit)
        override suspend fun distinctComponents() = events.map { it.component }.distinct().sorted()
        override suspend fun distinctProviders() = events.mapNotNull { it.providerId }.distinct().sorted()
        override suspend fun deleteEventsBefore(cutoff: Long) = 0
        override suspend fun deleteOrphanOperationsBefore(cutoff: Long) = 0
        override suspend fun eventCount() = events.size.toLong()
        override suspend fun recalculateOperationEventCounts() {
            operations.toMap().forEach { (operationId, operation) ->
                operations[operationId] = operation.copy(
                    eventCount = events.count { it.operationId == operationId }.toLong()
                )
            }
        }
        override suspend fun estimatedBytes() = events.sumOf { it.message.length.toLong() + it.attributesJson.length }
        override suspend fun oldestEventIdsByLevels(levels: List<String>, limit: Int) =
            events.filter { it.level in levels }.sortedBy { it.timestamp }.take(limit).map { it.eventId }
        override suspend fun oldestEventIds(limit: Int) = events.sortedBy { it.timestamp }.take(limit).map { it.eventId }
        override suspend fun deleteEventsByIds(ids: List<String>): Int {
            val before = events.size
            events.removeAll { it.eventId in ids }
            return before - events.size
        }
    }

    private fun event(
        operationId: OperationId,
        status: LogEventStatus = LogEventStatus.INFO,
        message: String = "Bearer abcdefghijklmnopqrstuvwxyz0123456789",
        category: LogEventCategory = LogEventCategory.PROVIDER,
        parentOperationId: OperationId? = null,
        timestamp: Long = 1_700_000_000_000
    ) = LogEvent(
        operationId = operationId,
        timestamp = timestamp,
        level = LogLevel.INFO,
        category = category,
        component = " ProviderAdapter ",
        eventName = " provider.response ",
        message = message,
        status = status,
        parentOperationId = parentOperationId,
        attributes = mapOf("endpoint" to "https://host.test/path?api_key=secret")
    )

    @Test
    fun emitNormalizesSanitizesAndPersistsCorrelatedOperation() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        val operationId = OperationId.create()

        manager.emit(event(operationId))
        manager.emit(event(operationId, status = LogEventStatus.SUCCESS, message = "completed", category = LogEventCategory.LIFECYCLE))

        assertEquals(2, dao.events.size)
        assertEquals("ProviderAdapter", dao.events.first().component)
        assertFalse(dao.events.first().message.contains("abcdefghijklmnopqrstuvwxyz"))
        assertFalse(dao.events.first().attributesJson.contains("secret"))
        val operation = dao.operations.getValue(operationId.value)
        assertEquals(2L, operation.eventCount)
        assertEquals(LogEventStatus.SUCCESS.name, operation.status)
        assertTrue(operation.finishedAt != null)
    }

    @Test
    fun filterPreventsExcludedEventsFromBeingRouted() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        manager.filter = LogEventFilter(excludedComponents = setOf("ProviderAdapter"))

        manager.emit(event(OperationId.create()))

        assertTrue(dao.events.isEmpty())
        assertTrue(dao.operations.isEmpty())
    }

    @Test
    fun operationSearchUsesOperationIdentifierNotRequestIdentifier() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        val operationId = OperationId.create()
        manager.emit(event(operationId))

        val found = manager.eventsForOperation(operationId)
        assertEquals(1, found.size)
        assertEquals(operationId.value, found.single().operationId)
    }
    @Test
    fun criticalEventsBypassDiagnosticFilters() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        manager.filter = LogEventFilter(
            minimumLevel = LogLevel.CRITICAL,
            enabledCategories = emptySet(),
            excludedComponents = setOf("ProviderAdapter")
        )

        manager.emitCritical(event(OperationId.create()))

        assertEquals(1, dao.events.size)
        assertEquals(LogEventCategory.PROVIDER.name, dao.events.single().category)
    }

    @Test
    fun criticalAuditPropagatesStorageFailureInsteadOfPretendingSuccess() = runTest {
        val dao = InMemoryLogEventDao().apply { failWrites = true }
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        try {
            manager.emitCritical(event(OperationId.create()))
            throw AssertionError("Expected durable audit failure")
        } catch (expected: IllegalStateException) {
            assertEquals("disk unavailable", expected.message)
        }
    }

    @Test
    fun parentOperationCorrelationIsPersistedOnEventAndOperationSummary() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        val parent = OperationId.create()
        val child = OperationId.create()

        manager.emit(event(child, parentOperationId = parent))

        assertEquals(parent.value, dao.events.single().parentOperationId)
        assertEquals(parent.value, dao.operations.getValue(child.value).parentOperationId)
    }

    @Test
    fun concurrentEventsForOneOperationAreSerializedWithoutLostCounts() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        val operationId = OperationId.create()

        coroutineScope {
            repeat(40) { index ->
                launch { manager.emit(event(operationId, message = "event-$index")) }
            }
        }

        assertEquals(40, dao.events.size)
        assertEquals(40L, dao.operations.getValue(operationId.value).eventCount)
    }

    @Test
    fun outOfOrderEventsDoNotMoveOperationSummaryClockBackwards() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        val operationId = OperationId.create()

        manager.emit(event(operationId, message = "latest", timestamp = 2_000L))
        manager.emit(event(operationId, message = "late arrival", timestamp = 1_000L))

        val operation = dao.operations.getValue(operationId.value)
        assertEquals(1_000L, operation.startedAt)
        assertEquals(2_000L, operation.updatedAt)
        assertEquals("provider.response", operation.lastEventName)
        assertEquals(2L, operation.eventCount)
    }

    @Test
    fun lifecycleEventsBypassDiagnosticFiltersToPreserveOperationState() = runTest {
        val dao = InMemoryLogEventDao()
        val manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
        manager.filter = LogEventFilter(
            minimumLevel = LogLevel.CRITICAL,
            enabledCategories = emptySet(),
            excludedComponents = setOf("Orchestrator")
        )

        manager.emit(
            event(
                OperationId.create(),
                category = LogEventCategory.LIFECYCLE,
                message = "operation started"
            )
        )

        assertEquals(1, dao.events.size)
        assertEquals(LogEventCategory.LIFECYCLE.name, dao.events.single().category)
    }

}
