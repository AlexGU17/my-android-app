package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.AgentAuditEntity
import kotlinx.coroutines.flow.Flow

/** §12.3, §17.2: журнал каждого действия агента, включая решения по авторизации. */
@Dao
interface AgentAuditDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: AgentAuditEntity)

    @Query("SELECT * FROM agent_audit WHERE task_id = :taskId ORDER BY timestamp ASC")
    suspend fun getForTask(taskId: String): List<AgentAuditEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM agent_audit WHERE instr(parameters_summary, 'approval_id=' || :approvalId) > 0 AND authorization_decision = 'CONFIRMED_BY_USER')")
    suspend fun hasConfirmedApprovalId(approvalId: String): Boolean

    @Query("SELECT * FROM agent_audit ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<AgentAuditEntity>>
}
