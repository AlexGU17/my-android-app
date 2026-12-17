package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

class SystemEventLogger @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun started(context: OperationContext, component: String = "Application") =
        logging.recordMechanismEvent(context, component, "SYSTEM_STARTED", "System component started", LogEventCategory.LIFECYCLE, LogEventStatus.STARTED)

    suspend fun stopped(context: OperationContext, component: String = "Application", reason: String = "normal") =
        logging.recordMechanismEvent(context, component, "SYSTEM_STOPPED", "System component stopped", LogEventCategory.LIFECYCLE, LogEventStatus.SUCCESS, attributes = mapOf("reason" to reason))

    suspend fun restored(context: OperationContext, component: String = "Application") =
        logging.recordMechanismEvent(context, component, "SYSTEM_RESTORED", "System state restored after process start", LogEventCategory.LIFECYCLE, LogEventStatus.SUCCESS)

    suspend fun failure(context: OperationContext, component: String, error: Throwable, errorCode: String? = null) =
        logging.recordMechanismEvent(context, component, "SYSTEM_FAILURE", "System component failed", LogEventCategory.LIFECYCLE, LogEventStatus.FAILED, LogLevel.ERROR, errorCode = errorCode, exception = error, critical = true)
}
