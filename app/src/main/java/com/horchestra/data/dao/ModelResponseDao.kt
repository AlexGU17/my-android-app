package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ModelResponseEntity

@Dao
interface ModelResponseDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(response: ModelResponseEntity)

    @Query("SELECT * FROM model_responses WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): List<ModelResponseEntity>

    /** §24: исходные ответы хранятся 90 дней — используется RetentionManager'ом. */
    @Query("DELETE FROM model_responses WHERE request_id IN (SELECT id FROM requests WHERE created_at < :olderThanEpochMs)")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int
}
