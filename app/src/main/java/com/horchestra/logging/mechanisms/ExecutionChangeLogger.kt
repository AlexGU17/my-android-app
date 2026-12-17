package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

enum class ChangeAction { CREATED, UPDATED, DELETED, PATCH_APPLIED, ROLLED_BACK }

class ExecutionChangeLogger @Inject constructor(private val logging: CentralLoggingManager) {
    /** Records metadata and hashes only; source code and patch bodies are intentionally excluded. */
    suspend fun record(context: OperationContext, relativePath: String, action: ChangeAction, beforeSha256: String? = null, afterSha256: String? = null, patchId: String? = null, patchSha256: String? = null) {
        require(relativePath.isNotBlank())
        logging.recordMechanismEvent(context, "HODS.Execution", "CODE_CHANGE_${action.name}", "Project file change recorded", LogEventCategory.CODE_CHANGE, if (action == ChangeAction.ROLLED_BACK) LogEventStatus.CANCELLED else LogEventStatus.SUCCESS, LogLevel.INFO, safeAttributes(mapOf("relative_path" to relativePath, "before_sha256" to (beforeSha256 ?: ""), "after_sha256" to (afterSha256 ?: ""), "patch_id" to (patchId ?: ""), "patch_sha256" to (patchSha256 ?: ""))))
    }
}
