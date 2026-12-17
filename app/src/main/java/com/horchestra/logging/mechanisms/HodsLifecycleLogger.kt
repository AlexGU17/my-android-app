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

    suspend fun executionPhase(
        context: OperationContext,
        agentId: String,
        executionId: String,
        action: String,
        phase: String,
        status: LogEventStatus,
        durationMs: Long? = null,
        failureType: String? = null
    ) {
        require(agentId.isNotBlank() && executionId.isNotBlank() && action.isNotBlank() && phase.isNotBlank())
        require(durationMs == null || durationMs >= 0)
        val failed = status == LogEventStatus.FAILED || status == LogEventStatus.REJECTED
        logging.recordMechanismEvent(
            context, "HODS.AgentLifecycle", "AGENT_EXECUTION_${phase.uppercase()}",
            "HODS agent execution phase recorded", LogEventCategory.LIFECYCLE, status,
            if (failed) LogLevel.ERROR else LogLevel.INFO,
            safeAttributes(mapOf("execution_id" to executionId, "action" to action, "phase" to phase, "failure_type" to (failureType ?: ""))),
            durationMs = durationMs, critical = failed, agentId = agentId
        )
    }
}
