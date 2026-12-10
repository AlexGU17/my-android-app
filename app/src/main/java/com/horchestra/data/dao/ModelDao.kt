package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ModelEntity

/** Persisted model metadata used by ConfiguredProviderRegistry. */
@Dao
interface ModelDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(models: List<ModelEntity>)

    @Query("SELECT * FROM models WHERE provider_id = :providerId")
    suspend fun getForProvider(providerId: String): List<ModelEntity>

    @Query("DELETE FROM models WHERE provider_id = :providerId")
    suspend fun deleteForProvider(providerId: String)
}
