package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

enum class SecurityOutcome { ALLOWED, DENIED, REVOKED, EXPIRED, FAILED }

class SecurityAuditLogger @Inject constructor(private val logging: CentralLoggingManager) {
    /** Durable audit route. Deliberately accepts identifiers/decisions, never credentials or payloads. */
    suspend fun record(
        context: OperationContext,
        actorId: String,
        action: String,
        resourceType: String,
        resourceId: String?,
        outcome: SecurityOutcome,
        reasonCode: String? = null
    ) {
        require(actorId.isNotBlank() && action.isNotBlank() && resourceType.isNotBlank())
        logging.recordMechanismEvent(
            context, "SecurityAudit", "SECURITY_${action.uppercase()}",
            "Security action recorded", LogEventCategory.SECURITY,
            when (outcome) {
                SecurityOutcome.ALLOWED -> LogEventStatus.SUCCESS
                SecurityOutcome.DENIED -> LogEventStatus.REJECTED
                SecurityOutcome.REVOKED, SecurityOutcome.EXPIRED -> LogEventStatus.CANCELLED
                SecurityOutcome.FAILED -> LogEventStatus.FAILED
            },
            if (outcome == SecurityOutcome.ALLOWED) LogLevel.INFO else LogLevel.WARNING,
            safeAttributes(mapOf("actor_id" to actorId, "action" to action, "resource_type" to resourceType, "resource_id" to (resourceId ?: ""), "outcome" to outcome.name, "reason_code" to (reasonCode ?: ""))),
            critical = true
        )
    }
}
