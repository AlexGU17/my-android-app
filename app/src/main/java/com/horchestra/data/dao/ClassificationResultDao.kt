package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ClassificationResultEntity

@Dao
interface ClassificationResultDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(result: ClassificationResultEntity)

    @Query("SELECT * FROM classification_results WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): ClassificationResultEntity?
}
