package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.CodeChangeEntity

@Dao
interface CodeChangeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(changes: List<CodeChangeEntity>)

    @Query("SELECT * FROM code_changes WHERE task_id = :taskId ORDER BY created_at ASC")
    suspend fun getForTask(taskId: String): List<CodeChangeEntity>

    @Query("UPDATE code_changes SET validation_status = :status WHERE id = :id")
    suspend fun updateValidationStatus(id: String, status: String)
}
