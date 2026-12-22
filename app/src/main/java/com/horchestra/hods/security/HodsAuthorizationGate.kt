package com.horchestra.hods.security

import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import java.util.UUID

interface HodsWriteAuthorizer {
    suspend fun authorizeGitWrite(
        operationId: OperationId,
        taskId: String?,
        action: String,
        confirmedByUser: Boolean,
        approvalId: String?,
        context: OperationContext?
    ): Boolean
}

/**
 * Единственная точка фиксации решения HODS authorization.
 * Аудит записывается до возврата результата вызывающему коду: при ошибке БД
 * решение не считается зафиксированным и вызывающая операция должна остановиться.
 */
class HodsAuthorizationGate(
    private val auditLogger: HodsAuditLogger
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
        val audit = AgentAuditEntity(
            id = UUID.randomUUID().toString(),
            taskId = taskId,
            agentId = agentId,
            operation = action.take(128),
            parametersSummary = safeParametersSummary?.take(512),
            authorizationDecision = decision.name,
            executionResult = safeReason.take(512),
            timestamp = System.currentTimeMillis()
        )
        return auditLogger.record(
            entry = audit,
            operationId = operationId,
            eventName = "hods.authorization.${decision.name.lowercase()}",
            safeMessage = "Решение авторизации HODS: ${decision.name}",
            context = context,
            level = when (decision) {
                Decision.DENIED -> LogLevel.WARNING
                Decision.REQUIRES_CONFIRMATION -> LogLevel.WARNING
                else -> LogLevel.INFO
            }
        )
    }

    override suspend fun authorizeGitWrite(
        operationId: OperationId,
        taskId: String?,
        action: String,
        confirmedByUser: Boolean,
        approvalId: String?,
        context: OperationContext?
    ): Boolean {
        val validApproval = approvalId?.let { runCatching { UUID.fromString(it) }.isSuccess } == true
        val contextMatches = context == null || (
            context.operationId == operationId &&
                (taskId == null || context.taskId == null || context.taskId == taskId)
        )
        val approved = confirmedByUser && validApproval && contextMatches
        recordDecision(
            operationId = operationId,
            taskId = taskId,
            agentId = null,
            action = action,
            safeParametersSummary = approvalId?.let { "approval_id=$it" },
            decision = when {
                approved -> Decision.CONFIRMED_BY_USER
                confirmedByUser || !contextMatches -> Decision.DENIED
                else -> Decision.REQUIRES_CONFIRMATION
            },
            safeReason = when {
                !contextMatches -> "OperationContext не соответствует operation_id/task_id; запись Git запрещена"
                approved -> "Пользователь подтвердил конкретную операцию записи Git"
                confirmedByUser -> "Идентификатор подтверждения отсутствует или некорректен"
                else -> "Операция записи Git заблокирована до подтверждения пользователя"
            },
            context = context.takeIf { contextMatches }
        )
        return approved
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
