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
        context: OperationContext? = null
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
