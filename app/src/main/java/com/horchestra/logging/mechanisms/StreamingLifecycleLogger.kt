package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

enum class StreamTerminalState { COMPLETED, INTERRUPTED, FAILED, CANCELLED }

class StreamingLifecycleLogger @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun started(context: OperationContext, providerId: String? = null) =
        logging.recordMechanismEvent(context, "Streaming", "STREAM_STARTED", "Response stream started", LogEventCategory.LIFECYCLE, LogEventStatus.STARTED, providerId = providerId)

    suspend fun terminal(context: OperationContext, state: StreamTerminalState, durationMs: Long? = null, reasonCode: String? = null, error: Throwable? = null, providerId: String? = null) {
        require(durationMs == null || durationMs >= 0)
        val failed = state == StreamTerminalState.FAILED || state == StreamTerminalState.INTERRUPTED
        logging.recordMechanismEvent(context, "Streaming", "STREAM_${state.name}", "Response stream terminated", LogEventCategory.LIFECYCLE, when (state) { StreamTerminalState.COMPLETED -> LogEventStatus.SUCCESS; StreamTerminalState.INTERRUPTED, StreamTerminalState.CANCELLED -> LogEventStatus.CANCELLED; StreamTerminalState.FAILED -> LogEventStatus.FAILED }, if (failed) LogLevel.ERROR else LogLevel.INFO, mapOf("reason_code" to (reasonCode ?: "")), durationMs, errorCode = if (failed) "STREAM_${state.name}" else null, exception = error, critical = failed, providerId = providerId)
    }
}
