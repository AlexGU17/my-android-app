package com.horchestra.logging.mechanisms

import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.OperationContext
import javax.inject.Inject

/**
 * Explicit Core -> HODS hand-off marker. The exact same OperationContext must be
 * passed to the HODS executor; creating a new operation here would break correlation.
 */
class OperationCorrelationLogger @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun handoff(context: OperationContext, targetSubsystem: String, handoffId: String) {
        require(targetSubsystem.isNotBlank() && handoffId.isNotBlank())
        logging.recordMechanismEvent(
            context, "Core.HodsBridge", "CORE_HODS_HANDOFF",
            "Operation context handed to subsystem",
            LogEventCategory.HODS_TASK,
            attributes = safeAttributes(mapOf("target_subsystem" to targetSubsystem, "handoff_id" to handoffId)),
            critical = true
        )
    }

    suspend fun returned(context: OperationContext, sourceSubsystem: String, succeeded: Boolean, handoffId: String? = null) {
        require(sourceSubsystem.isNotBlank())
        logging.recordMechanismEvent(
            context, "Core.HodsBridge", "HODS_RETURNED",
            "Subsystem returned control to Core",
            LogEventCategory.HODS_TASK,
            if (succeeded) com.horchestra.logging.LogEventStatus.SUCCESS else com.horchestra.logging.LogEventStatus.FAILED,
            if (succeeded) com.horchestra.domain.LogLevel.INFO else com.horchestra.domain.LogLevel.ERROR,
            safeAttributes(mapOf("source_subsystem" to sourceSubsystem, "handoff_id" to (handoffId ?: ""))),
            critical = true
        )
    }
}
