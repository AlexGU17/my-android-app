package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import java.util.UUID
import javax.inject.Inject

enum class SecurityOutcome {
    ALLOWED, CONFIRMED_BY_USER, REQUIRES_CONFIRMATION, DENIED, REVOKED, EXPIRED, FAILED
}

/** Security audit adapter over the transactional HODS audit store. */
class SecurityAuditLogger @Inject constructor(private val auditLogger: HodsAuditLogger) {
    suspend fun record(
        context: OperationContext,
        actorId: String,
        action: String,
        resourceType: String,
        resourceId: String?,
        outcome: SecurityOutcome,
        reasonCode: String? = null,
        safeReason: String? = null
    ): String {
        require(actorId.isNotBlank() && action.isNotBlank() && resourceType.isNotBlank())
        val decision = outcome.name
        val status = when (outcome) {
            SecurityOutcome.ALLOWED, SecurityOutcome.CONFIRMED_BY_USER -> LogEventStatus.SUCCESS
            SecurityOutcome.REQUIRES_CONFIRMATION -> LogEventStatus.STARTED
            SecurityOutcome.DENIED -> LogEventStatus.REJECTED
            SecurityOutcome.REVOKED, SecurityOutcome.EXPIRED -> LogEventStatus.CANCELLED
            SecurityOutcome.FAILED -> LogEventStatus.FAILED
        }
        val level = when (outcome) {
            SecurityOutcome.FAILED -> LogLevel.ERROR
            SecurityOutcome.ALLOWED, SecurityOutcome.CONFIRMED_BY_USER -> LogLevel.INFO
            else -> LogLevel.WARNING
        }
        return auditLogger.record(
            entry = AgentAuditEntity(
                id = UUID.randomUUID().toString(),
                taskId = resourceId,
                agentId = actorId,
                operation = action.take(128),
                parametersSummary = "actor_id=${actorId};resource_type=${resourceType};resource_id=${resourceId.orEmpty()};reason_code=${reasonCode.orEmpty()}".take(512),
                authorizationDecision = decision,
                executionResult = safeReason?.take(512),
                timestamp = System.currentTimeMillis()
            ),
            operationId = context.operationId,
            eventName = "security.${action.lowercase().take(48)}.${outcome.name.lowercase()}",
            safeMessage = "Security action recorded: ${action.take(48)} / $decision",
            level = level,
            context = context,
            category = LogEventCategory.SECURITY,
            statusOverride = status
        )
    }
}
