package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.JudgeResultEntity

@Dao
interface JudgeResultDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(result: JudgeResultEntity)

    @Query("SELECT * FROM judge_results WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): JudgeResultEntity?
}
