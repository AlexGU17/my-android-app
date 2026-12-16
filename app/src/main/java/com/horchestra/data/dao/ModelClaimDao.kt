package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ModelClaimEntity

@Dao
interface ModelClaimDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(claims: List<ModelClaimEntity>)

    @Query("SELECT * FROM model_claims WHERE request_id = :requestId ORDER BY provider_id, model_id, position")
    suspend fun getForRequest(requestId: String): List<ModelClaimEntity>
}
