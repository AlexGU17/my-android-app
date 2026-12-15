package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity

@Dao
interface LogEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: LogEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOperation(operation: LogOperationEntity)

    @Transaction
    suspend fun persist(event: LogEventEntity, operation: LogOperationEntity) {
        upsertOperation(operation)
        insertEvent(event)
    }

    @Query("SELECT * FROM log_events WHERE operation_id = :operationId ORDER BY timestamp ASC")
    suspend fun eventsForOperation(operationId: String): List<LogEventEntity>

    @Query("""
        SELECT * FROM log_events
        WHERE timestamp BETWEEN :from AND :to
          AND (:operationId IS NULL OR operation_id = :operationId)
          AND (:component IS NULL OR component = :component)
          AND (:category IS NULL OR category = :category)
          AND (:level IS NULL OR level = :level)
          AND (:providerId IS NULL OR provider_id = :providerId)
        ORDER BY timestamp DESC LIMIT :limit
    """)
    suspend fun search(
        from: Long, to: Long, operationId: String?, component: String?,
        category: String?, level: String?, providerId: String?, limit: Int
    ): List<LogEventEntity>

    @Query("SELECT DISTINCT component FROM log_events ORDER BY component")
    suspend fun distinctComponents(): List<String>

    @Query("SELECT DISTINCT provider_id FROM log_events WHERE provider_id IS NOT NULL ORDER BY provider_id")
    suspend fun distinctProviders(): List<String>

    @Query("SELECT * FROM log_operations WHERE operation_id = :operationId LIMIT 1")
    suspend fun operation(operationId: String): LogOperationEntity?

    @Query("SELECT * FROM log_operations ORDER BY updated_at DESC LIMIT :limit")
    suspend fun recentOperations(limit: Int): List<LogOperationEntity>

    @Query("DELETE FROM log_events WHERE timestamp < :cutoff AND level != 'CRITICAL' AND category NOT IN ('AUTHORIZATION', 'SECURITY')")
    suspend fun deleteEventsBefore(cutoff: Long): Int

    @Query("DELETE FROM log_operations WHERE updated_at < :cutoff AND operation_id NOT IN (SELECT DISTINCT operation_id FROM log_events)")
    suspend fun deleteOrphanOperationsBefore(cutoff: Long): Int

    @Query("SELECT COUNT(*) FROM log_events")
    suspend fun eventCount(): Long

    @Query("UPDATE log_operations SET event_count = (SELECT COUNT(*) FROM log_events WHERE log_events.operation_id = log_operations.operation_id)")
    suspend fun recalculateOperationEventCounts()

    @Query("SELECT COALESCE(SUM(LENGTH(message) + LENGTH(attributes_json) + LENGTH(component) + LENGTH(event_name)), 0) FROM log_events")
    suspend fun estimatedBytes(): Long

    @Query("SELECT event_id FROM log_events WHERE level IN (:levels) AND level != 'CRITICAL' AND category NOT IN ('AUTHORIZATION', 'SECURITY') ORDER BY timestamp ASC LIMIT :limit")
    suspend fun oldestEventIdsByLevels(levels: List<String>, limit: Int): List<String>

    @Query("SELECT event_id FROM log_events WHERE level != 'CRITICAL' AND category NOT IN ('AUTHORIZATION', 'SECURITY') ORDER BY timestamp ASC LIMIT :limit")
    suspend fun oldestEventIds(limit: Int): List<String>

    @Query("DELETE FROM log_events WHERE event_id IN (:ids)")
    suspend fun deleteEventsByIds(ids: List<String>): Int
}
