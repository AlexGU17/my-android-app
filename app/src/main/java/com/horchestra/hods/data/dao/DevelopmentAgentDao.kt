package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.DevelopmentAgentEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DevelopmentAgentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(agent: DevelopmentAgentEntity)

    @Query("SELECT * FROM development_agents WHERE id = :id")
    suspend fun getById(id: String): DevelopmentAgentEntity?

    @Query("SELECT * FROM development_agents")
    fun observeAll(): Flow<List<DevelopmentAgentEntity>>

    @Query("SELECT * FROM development_agents WHERE status = 'ONLINE'")
    suspend fun getOnlineAgents(): List<DevelopmentAgentEntity>

    @Query("UPDATE development_agents SET status = :status, last_heartbeat = :heartbeat WHERE id = :id")
    suspend fun updateHeartbeat(id: String, status: String, heartbeat: Long)

    /** §17.2: безопасное восстановление после перезапуска агента — агенты, не
     * присылавшие heartbeat дольше порога, помечаются OFFLINE, а не остаются
     * молча "ONLINE" в БД бесконечно. */
    @Query("UPDATE development_agents SET status = 'OFFLINE' WHERE last_heartbeat < :staleBeforeEpochMs AND status != 'OFFLINE'")
    suspend fun markStaleAgentsOffline(staleBeforeEpochMs: Long): Int
}
