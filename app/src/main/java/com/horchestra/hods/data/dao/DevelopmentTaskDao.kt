package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.DevelopmentTaskEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DevelopmentTaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: DevelopmentTaskEntity)

    @Query("SELECT * FROM development_tasks WHERE id = :id")
    suspend fun getById(id: String): DevelopmentTaskEntity?

    @Query("SELECT * FROM development_tasks WHERE project_id = :projectId ORDER BY created_at DESC")
    fun observeForProject(projectId: String): Flow<List<DevelopmentTaskEntity>>

    @Query("SELECT * FROM development_tasks WHERE parent_task_id = :parentTaskId ORDER BY created_at ASC")
    suspend fun getSubtasks(parentTaskId: String): List<DevelopmentTaskEntity>

    @Query("UPDATE development_tasks SET operation_id = :operationId WHERE id = :id")
    suspend fun updateOperationId(id: String, operationId: String)

    @Query("UPDATE development_tasks SET status = :status, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, updatedAt: Long)

    @Query("UPDATE development_tasks SET assigned_agent_id = :agentId, updated_at = :updatedAt WHERE id = :id")
    suspend fun assignAgent(id: String, agentId: String?, updatedAt: Long)
}
