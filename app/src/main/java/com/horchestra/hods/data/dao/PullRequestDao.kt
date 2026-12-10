package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.PullRequestEntity

@Dao
interface PullRequestDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(pullRequest: PullRequestEntity)

    @Query("SELECT * FROM pull_requests WHERE task_id = :taskId ORDER BY created_at DESC")
    suspend fun getForTask(taskId: String): List<PullRequestEntity>

    @Query("UPDATE pull_requests SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)
}
