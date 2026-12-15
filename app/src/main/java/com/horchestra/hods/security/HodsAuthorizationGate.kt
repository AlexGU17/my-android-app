package com.horchestra.hods.security

import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.OperationId
import java.util.UUID

/**
 * Единственная точка фиксации решения HODS authorization.
 * Аудит записывается до возврата результата вызывающему коду: при ошибке БД
 * решение не считается зафиксированным и вызывающая операция должна остановиться.
 */
class HodsAuthorizationGate(
    private val auditLogger: HodsAuditLogger
) {
    enum class Decision { ALLOWED, DENIED, REQUIRES_CONFIRMATION, CONFIRMED_BY_USER }

    suspend fun recordDecision(
        operationId: OperationId,
        taskId: String?,
        agentId: String?,
        action: String,
        safeParametersSummary: String?,
        decision: Decision,
        safeReason: String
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
            level = when (decision) {
                Decision.DENIED -> LogLevel.WARNING
                Decision.REQUIRES_CONFIRMATION -> LogLevel.WARNING
                else -> LogLevel.INFO
            }
        )
    }

    suspend fun requireAllowed(
        operationId: OperationId,
        taskId: String?,
        agentId: String?,
        action: String,
        allowed: Boolean,
        safeReason: String
    ) {
        recordDecision(
            operationId, taskId, agentId, action, null,
            if (allowed) Decision.ALLOWED else Decision.DENIED,
            safeReason
        )
        check(allowed) { "HODS authorization denied for action: ${action.take(96)}" }
    }
}
