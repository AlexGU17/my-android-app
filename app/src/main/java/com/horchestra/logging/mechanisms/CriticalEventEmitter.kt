package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

class CriticalEventEmitter @Inject constructor(private val logging: CentralLoggingManager) {
    /** emitCritical bypasses ordinary filters and propagates persistence failures to the caller. */
    suspend fun failed(context: OperationContext, component: String, eventName: String, errorCode: String, error: Throwable? = null, attributes: Map<String, String> = emptyMap()) {
        require(component.isNotBlank() && eventName.isNotBlank() && errorCode.isNotBlank())
        logging.recordMechanismEvent(context, component, eventName, "Critical operation failed", LogEventCategory.DIAGNOSTICS, LogEventStatus.FAILED, LogLevel.CRITICAL, safeAttributes(attributes), errorCode = errorCode, exception = error, critical = true)
    }
}
