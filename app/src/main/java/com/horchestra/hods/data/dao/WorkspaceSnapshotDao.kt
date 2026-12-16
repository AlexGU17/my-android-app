package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.WorkspaceSnapshotEntity

/** §2.8 Rollback: снимки нужны именно для отката к предыдущему состоянию проекта. */
@Dao
interface WorkspaceSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(snapshot: WorkspaceSnapshotEntity)

    @Query("SELECT * FROM workspace_snapshots WHERE project_id = :projectId ORDER BY created_at DESC")
    suspend fun getForProject(projectId: String): List<WorkspaceSnapshotEntity>

    @Query("SELECT * FROM workspace_snapshots WHERE task_id = :taskId ORDER BY created_at DESC LIMIT 1")
    suspend fun getLatestForTask(taskId: String): WorkspaceSnapshotEntity?

    @Query("DELETE FROM workspace_snapshots WHERE id = :id")
    suspend fun delete(id: String)
}
