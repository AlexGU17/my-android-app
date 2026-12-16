package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.AuditLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AuditLogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: AuditLogEntity)

    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE timestamp BETWEEN :from AND :to ORDER BY timestamp DESC")
    suspend fun getInRange(from: Long, to: Long): List<AuditLogEntity>

    /** §24: журналы (здесь — audit_logs) хранятся 30 дней; ротация — RetentionManager (§39.5 — та же периодическая задача, что и error_logs). */
    @Query("DELETE FROM audit_logs WHERE timestamp < :olderThanEpochMs")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int
}
