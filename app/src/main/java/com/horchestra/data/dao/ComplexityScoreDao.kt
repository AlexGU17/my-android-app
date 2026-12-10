package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ComplexityScoreEntity

@Dao
interface ComplexityScoreDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(score: ComplexityScoreEntity)

    @Query("SELECT * FROM complexity_scores WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): ComplexityScoreEntity?
}
