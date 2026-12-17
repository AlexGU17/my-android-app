package com.horchestra.hods.security

import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.mechanisms.SecurityAuditLogger
import com.horchestra.logging.mechanisms.SecurityOutcome
import java.util.UUID

interface HodsWriteAuthorizer {
    suspend fun authorizeGitWrite(
        operationId: OperationId,
        taskId: String?,
        action: String,
        confirmedByUser: Boolean,
        context: OperationContext? = null
    ): Boolean

    /**
     * Durable post-action audit. Implementations that cannot persist the result
     * must fail closed; silently accepting a no-op would make remote writes unauditable.
     */
    suspend fun recordGitWriteResult(
        operationId: OperationId, taskId: String?, action: String, gitOperationId: String,
        success: Boolean, safeSummary: String, context: OperationContext? = null
    ) {
        throw IllegalStateException("Durable HODS Git result audit is not implemented")
    }
}

/**
 * Единственная точка фиксации решения HODS authorization.
 * Аудит записывается до возврата результата вызывающему коду: при ошибке БД
 * решение не считается зафиксированным и вызывающая операция должна остановиться.
 */
class HodsAuthorizationGate(
    private val auditLogger: HodsAuditLogger,
    private val securityAuditLogger: SecurityAuditLogger
) : HodsWriteAuthorizer {
    enum class Decision { ALLOWED, DENIED, REQUIRES_CONFIRMATION, CONFIRMED_BY_USER }

    suspend fun recordDecision(
        operationId: OperationId,
        taskId: String?,
        agentId: String?,
        action: String,
        safeParametersSummary: String?,
        decision: Decision,
        safeReason: String,
        context: OperationContext? = null
    ): String {
        require(action.isNotBlank())
        val auditContext = context ?: OperationContext(operationId = operationId, taskId = taskId)
        val outcome = when (decision) {
            Decision.ALLOWED -> SecurityOutcome.ALLOWED
            Decision.DENIED -> SecurityOutcome.DENIED
            Decision.REQUIRES_CONFIRMATION -> SecurityOutcome.REQUIRES_CONFIRMATION
            Decision.CONFIRMED_BY_USER -> SecurityOutcome.CONFIRMED_BY_USER
        }
        // SecurityAuditLogger delegates to HodsAuditLogger so the canonical SECURITY
        // event and the compatibility agent_audit row commit in the same Room transaction.
        return securityAuditLogger.record(
            context = auditContext,
            actorId = agentId ?: "system",
            action = action,
            resourceType = "HODS_TASK",
            resourceId = taskId,
            outcome = outcome,
            reasonCode = decision.name,
            safeReason = safeReason + (safeParametersSummary?.let { "; $it" } ?: "")
        )
    }

    override suspend fun authorizeGitWrite(
        operationId: OperationId,
        taskId: String?,
        action: String,
        confirmedByUser: Boolean,
        context: OperationContext?
    ): Boolean {
        recordDecision(
            operationId = operationId,
            taskId = taskId,
            agentId = null,
            action = action,
            safeParametersSummary = null,
            context = context,
            decision = if (confirmedByUser) Decision.CONFIRMED_BY_USER else Decision.REQUIRES_CONFIRMATION,
            safeReason = if (confirmedByUser) {
                "Пользователь подтвердил конкретную операцию записи Git"
            } else {
                "Операция записи Git заблокирована до подтверждения пользователя"
            }
        )
        return confirmedByUser
    }

    override suspend fun recordGitWriteResult(
        operationId: OperationId, taskId: String?, action: String, gitOperationId: String,
        success: Boolean, safeSummary: String, context: OperationContext?
    ) {
        auditLogger.record(
            entry = AgentAuditEntity(
                id = UUID.randomUUID().toString(), taskId = taskId, agentId = null,
                operation = "git.result.$action".take(128),
                parametersSummary = "git_operation_id=$gitOperationId".take(512),
                authorizationDecision = "CONFIRMED_BY_USER",
                executionResult = (if (success) "SUCCESS: " else "FAILED: ") + safeSummary.take(400),
                timestamp = System.currentTimeMillis()
            ),
            operationId = operationId,
            eventName = "hods.git.$action.result",
            safeMessage = "Результат Git-операции $action: $safeSummary",
            context = context,
            level = if (success) LogLevel.INFO else LogLevel.ERROR,
            category = com.horchestra.logging.LogEventCategory.GIT,
            statusOverride = if (success) LogEventStatus.SUCCESS else LogEventStatus.FAILED
        )
    }

    suspend fun recordAgentExecutionResult(
        operationId: OperationId, taskId: String, agentId: String, action: String,
        executionId: String, finalState: String, safeSummary: String,
        context: OperationContext
    ) {
        val status = when (finalState) {
            "SUCCEEDED" -> LogEventStatus.SUCCESS
            "CANCELLED" -> LogEventStatus.CANCELLED
            "REJECTED" -> LogEventStatus.REJECTED
            else -> LogEventStatus.FAILED
        }
        auditLogger.record(
            entry = AgentAuditEntity(
                id = UUID.randomUUID().toString(), taskId = taskId, agentId = agentId,
                operation = "agent.execute.$action.result".take(128),
                parametersSummary = "execution_id=$executionId".take(512),
                authorizationDecision = "ALLOWED",
                executionResult = "state=$finalState; " + safeSummary.take(400),
                timestamp = System.currentTimeMillis()
            ),
            operationId = operationId,
            eventName = "hods.agent.execution.$action.result",
            safeMessage = "Результат выполнения HODS-агента: $action / $finalState",
            context = context,
            level = if (status == LogEventStatus.FAILED) LogLevel.ERROR else LogLevel.INFO,
            category = com.horchestra.logging.LogEventCategory.HODS_TASK,
            statusOverride = status
        )
    }

    suspend fun requireAllowed(
        operationId: OperationId,
        taskId: String?,
        agentId: String?,
        action: String,
        allowed: Boolean,
        safeReason: String,
        context: OperationContext? = null
    ) {
        recordDecision(
            operationId, taskId, agentId, action, null,
            if (allowed) Decision.ALLOWED else Decision.DENIED,
            safeReason,
            context
        )
        check(allowed) { "HODS authorization denied for action: ${action.take(96)}" }
    }
}
