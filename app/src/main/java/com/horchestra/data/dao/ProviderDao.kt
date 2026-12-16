package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ProviderEntity
import kotlinx.coroutines.flow.Flow

/**
 * Персистентность конфигурации провайдеров (§3, §4). Пока НЕ подключена к
 * [com.horchestra.providers.ProviderManager] (сейчас `InMemoryProviderManager`
 * хранит конфиги только в памяти процесса) — это DAO на будущее подключение,
 * чтобы список провайдеров/моделей переживал перезапуск приложения. API-ключи
 * сюда никогда не попадают (§25) — только метаданные подключения.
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
}
