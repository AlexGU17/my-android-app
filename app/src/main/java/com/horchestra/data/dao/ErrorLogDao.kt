package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ErrorLogEntity

@Dao
interface ErrorLogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: ErrorLogEntity)

    @Query("""
        SELECT * FROM error_logs
        WHERE timestamp BETWEEN :from AND :to
          AND level IN (:levels)
          AND (:component IS NULL OR component = :component)
          AND (:providerId IS NULL OR provider_id = :providerId)
        ORDER BY timestamp DESC
    """)
    suspend fun getFiltered(
        from: Long, to: Long, levels: List<String>,
        component: String?, providerId: String?
    ): List<ErrorLogEntity>

    @Query("SELECT DISTINCT component FROM error_logs ORDER BY component")
    suspend fun getComponents(): List<String>

    @Query("SELECT DISTINCT provider_id FROM error_logs WHERE provider_id IS NOT NULL ORDER BY provider_id")
    suspend fun getProviders(): List<String>

    @Query("SELECT COUNT(*) FROM error_logs")
    suspend fun countTotal(): Int

    @Query("""
        SELECT COALESCE(SUM(
            LENGTH(id) + LENGTH(level) + LENGTH(error_code) + LENGTH(component) +
            LENGTH(COALESCE(provider_id,'')) + LENGTH(COALESCE(model_id,'')) +
            LENGTH(COALESCE(request_id,'')) + LENGTH(message) +
            LENGTH(COALESCE(exception_class,'')) + LENGTH(COALESCE(exception_message,'')) +
            LENGTH(COALESCE(stack_summary,'')) + LENGTH(COALESCE(operation_stage,'')) + LENGTH(COALESCE(server_code,'')) + LENGTH(COALESCE(safe_server_description,'')) + LENGTH(COALESCE(cause_category,'')) + LENGTH(COALESCE(diagnosis_confidence,'')) + LENGTH(COALESCE(attempt_sequence,'')) + LENGTH(COALESCE(recommendation,'')) + LENGTH(app_version) + 96
        ), 0) FROM error_logs
    """)
    suspend fun estimatedTotalBytes(): Long

    @Query("SELECT id FROM error_logs WHERE level IN (:levels) AND level != 'CRITICAL' ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getOldestIdsByLevels(levels: List<String>, limit: Int): List<String>

    @Query("DELETE FROM error_logs WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM error_logs WHERE timestamp < :olderThanEpochMs AND level != 'CRITICAL'")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int

    @Query("DELETE FROM error_logs")
    suspend fun deleteAll(): Int
}
