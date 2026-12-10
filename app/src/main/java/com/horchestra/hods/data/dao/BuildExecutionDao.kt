package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.BuildExecutionEntity

@Dao
interface BuildExecutionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(execution: BuildExecutionEntity)

    @Query("SELECT * FROM build_executions WHERE id = :id")
    suspend fun getById(id: String): BuildExecutionEntity?

    @Query("SELECT * FROM build_executions WHERE task_id = :taskId ORDER BY started_at DESC")
    suspend fun getForTask(taskId: String): List<BuildExecutionEntity>

    /** §2.9 No false success: статус/exitCode/finishedAt обновляются ОДНИМ
     * вызовом по факту завершения — никогда не выставляются по отдельности
     * так, чтобы "status=SUCCESS" мог на миг оказаться без реального exitCode. */
    @Query("UPDATE build_executions SET status = :status, exit_code = :exitCode, finished_at = :finishedAt, log_reference = :logReference WHERE id = :id")
    suspend fun recordCompletion(id: String, status: String, exitCode: Int?, finishedAt: Long, logReference: String?)
}
