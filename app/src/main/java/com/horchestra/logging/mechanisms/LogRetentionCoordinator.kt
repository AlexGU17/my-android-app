package com.horchestra.logging.mechanisms

import com.horchestra.data.dao.LogEventDao
import javax.inject.Inject

data class RetentionResult(val deletedByAge: Int, val deletedByCapacity: Int, val deletedOperations: Int, val remainingEvents: Long)

class LogRetentionCoordinator @Inject constructor(private val dao: LogEventDao) {
    /**
     * Retains CRITICAL, AUTHORIZATION and SECURITY events. Capacity pruning uses DAO
     * selectors that explicitly exclude those records; operation rows are removed only
     * after all associated events have gone.
     */
    suspend fun prune(nowMillis: Long, maxAgeMillis: Long, maxEvents: Long): RetentionResult {
        require(nowMillis > 0 && maxAgeMillis > 0 && maxEvents > 0)
        val cutoff = (nowMillis - maxAgeMillis).coerceAtLeast(1L)
        val byAge = dao.deleteEventsBefore(cutoff)
        var byCapacity = 0
        var count = dao.eventCount()
        while (count > maxEvents) {
            val excess = (count - maxEvents).coerceAtMost(500L).toInt()
            val ids = dao.oldestEventIds(excess)
            if (ids.isEmpty()) break // all remaining records are protected
            val removed = dao.deleteEventsByIds(ids)
            byCapacity += removed
            count = dao.eventCount()
            if (removed == 0) break
        }
        dao.recalculateOperationEventCounts()
        val deletedOperations = dao.deleteOrphanOperationsBefore(cutoff)
        return RetentionResult(byAge, byCapacity, deletedOperations, dao.eventCount())
    }
}
