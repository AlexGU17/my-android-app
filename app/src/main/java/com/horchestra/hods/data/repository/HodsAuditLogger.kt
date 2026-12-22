package com.horchestra.hods.data.repository

import androidx.room.withTransaction
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import java.util.UUID

/**
 * Durable bridge between the HODS business audit and the canonical event stream.
 * The critical event and the legacy-compatible agent_audit row share one Room transaction.
 * Callers must await this method before executing an authorization-protected action.
 */
class HodsAuditLogger(
    private val database: AppDatabase,
    private val centralLoggingManager: CentralLoggingManager,
    private val sanitizer: ExceptionSanitizer
) {
    suspend fun record(
        entry: AgentAuditEntity,
        operationId: OperationId,
        eventName: String,
        safeMessage: String,
        level: LogLevel = if (entry.authorizationDecision == "DENIED") LogLevel.WARNING else LogLevel.INFO,
        context: OperationContext? = null
    ): String {
        require(eventName.isNotBlank())
        require(safeMessage.isNotBlank())
        val eventId = entry.eventId?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
        val safeEntry = entry.copy(
            operationId = operationId.value,
            eventId = eventId,
            parametersSummary = entry.parametersSummary?.let {
                sanitizer.sanitizeMessage(it, emptySet()).take(512)
            },
            executionResult = entry.executionResult?.let {
                sanitizer.sanitizeMessage(it, emptySet()).take(512)
            }
        )
        val event = LogEvent(
            eventId = eventId,
            operationId = operationId,
            level = level,
            category = LogEventCategory.AUTHORIZATION,
            component = "HODS.AgentAudit",
            eventName = eventName,
            message = sanitizer.sanitizeMessage(safeMessage, emptySet()).take(512),
            status = when (entry.authorizationDecision) {
                "DENIED" -> LogEventStatus.REJECTED
                "REQUIRES_CONFIRMATION" -> LogEventStatus.STARTED
                else -> LogEventStatus.INFO
            },
            traceId = context?.traceId ?: operationId.value,
            parentOperationId = context?.parentOperationId,
            conversationId = context?.conversationId,
            projectId = context?.projectId,
            taskId = context?.taskId ?: entry.taskId,
            requestId = context?.requestId,
            agentId = entry.agentId,
            attributes = mapOf(
                "authorization_decision" to entry.authorizationDecision.take(64),
                "audit_operation" to sanitizer.sanitizeMessage(entry.operation, emptySet()).take(96)
            )
        )
        database.withTransaction {
            // A Git approval identifier is a one-time capability. Check and
            // persist it in the same Room transaction to prevent replay races.
            val approvalId = safeEntry.parametersSummary
                ?.substringAfter("approval_id=", "")
                ?.substringBefore(';')
                ?.takeIf { it.isNotBlank() }
            if (safeEntry.authorizationDecision == "CONFIRMED_BY_USER" && approvalId != null) {
                check(!database.agentAuditDao().hasConfirmedApprovalId(approvalId)) {
                    "HODS approval identifier has already been consumed"
                }
            }
            centralLoggingManager.emitCritical(event)
            database.agentAuditDao().insert(safeEntry)
        }
        return eventId
    }
}
