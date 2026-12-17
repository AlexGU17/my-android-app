package com.horchestra.logging.mechanisms

import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

class OrchestratorDecisionLogger @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun providerSelected(context: OperationContext, providerId: String, modelId: String?, reasonCode: String, fallback: Boolean = false) {
        require(providerId.isNotBlank() && reasonCode.isNotBlank())
        logging.recordMechanismEvent(context, "Orchestrator", if (fallback) "PROVIDER_FALLBACK_SELECTED" else "PROVIDER_SELECTED", "Provider routing decision recorded", LogEventCategory.ROUTING, LogEventStatus.SUCCESS, attributes = safeAttributes(mapOf("reason_code" to reasonCode, "fallback" to fallback.toString(), "model_id" to (modelId ?: ""))), providerId = providerId)
    }

    suspend fun providerUnavailable(context: OperationContext, providerId: String, reasonCode: String) {
        logging.recordMechanismEvent(context, "Orchestrator", "PROVIDER_UNAVAILABLE", "Selected provider is unavailable", LogEventCategory.PROVIDER, LogEventStatus.FAILED, com.horchestra.domain.LogLevel.WARNING, mapOf("reason_code" to reasonCode), errorCode = "PROVIDER_UNAVAILABLE", critical = true, providerId = providerId)
    }
}
