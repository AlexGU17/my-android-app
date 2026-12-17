package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.horchestra.data.ModelEntity
import com.horchestra.data.ProviderEntity
import kotlinx.coroutines.flow.Flow

/**
 * Persisted provider metadata. ConfiguredProviderRegistry reads and writes this
 * DAO so connection metadata survives process restarts. Credentials are never
 * stored here; secret material is delegated to SecurityManager/Android Keystore.
 */
@Dao
interface ProviderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(provider: ProviderEntity)

    @Query("SELECT * FROM providers WHERE provider_id = :providerId")
    suspend fun getById(providerId: String): ProviderEntity?

    @Query("SELECT * FROM providers")
    fun observeAll(): Flow<List<ProviderEntity>>

    @Query("SELECT * FROM providers")
    suspend fun getAllForRegistry(): List<ProviderEntity>

    @Query("UPDATE providers SET connection_state = :state WHERE provider_id = :providerId")
    suspend fun updateConnectionState(providerId: String, state: String)

    @Query("DELETE FROM providers WHERE provider_id = :providerId")
    suspend fun delete(providerId: String)

    @Query("DELETE FROM models WHERE provider_id = :providerId")
    suspend fun deleteModelsForProvider(providerId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModels(models: List<ModelEntity>)

    /**
     * Provider metadata and its model list are one Room transaction. A process
     * death between the two writes can no longer leave a provider row without
     * its model rows (or a partially replaced model list).
     */
    @Transaction
    suspend fun replaceConfiguration(provider: ProviderEntity, models: List<ModelEntity>) {
        upsert(provider)
        deleteModelsForProvider(provider.providerId)
        if (models.isNotEmpty()) upsertModels(models)
    }

    @Transaction
    suspend fun deleteConfiguration(providerId: String) {
        deleteModelsForProvider(providerId)
        delete(providerId)
    }
}
