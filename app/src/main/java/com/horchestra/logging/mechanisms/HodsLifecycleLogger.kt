package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

class HodsLifecycleLogger @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun transition(context: OperationContext, agentId: String, from: String?, to: String, reasonCode: String? = null, succeeded: Boolean = true, error: Throwable? = null) {
        require(agentId.isNotBlank() && to.isNotBlank())
        logging.recordMechanismEvent(context, "HODS.AgentLifecycle", "AGENT_STATE_CHANGED", "HODS agent state changed", LogEventCategory.LIFECYCLE, if (succeeded) LogEventStatus.SUCCESS else LogEventStatus.FAILED, if (succeeded) LogLevel.INFO else LogLevel.ERROR, safeAttributes(mapOf("from_state" to (from ?: "NONE"), "to_state" to to, "reason_code" to (reasonCode ?: ""))), exception = error, critical = !succeeded, agentId = agentId)
    }

    suspend fun executionStarted(context: OperationContext, agentId: String) =
        logging.recordMechanismEvent(context, "HODS.AgentLifecycle", "AGENT_EXECUTION_STARTED", "HODS agent execution started", LogEventCategory.LIFECYCLE, LogEventStatus.STARTED, agentId = agentId)

    suspend fun executionFinished(context: OperationContext, agentId: String, succeeded: Boolean, durationMs: Long, error: Throwable? = null) {
        require(durationMs >= 0)
        logging.recordMechanismEvent(context, "HODS.AgentLifecycle", "AGENT_EXECUTION_FINISHED", if (succeeded) "HODS agent execution completed" else "HODS agent execution failed", LogEventCategory.LIFECYCLE, if (succeeded) LogEventStatus.SUCCESS else LogEventStatus.FAILED, if (succeeded) LogLevel.INFO else LogLevel.ERROR, durationMs = durationMs, exception = error, critical = !succeeded, agentId = agentId)
    }
}
