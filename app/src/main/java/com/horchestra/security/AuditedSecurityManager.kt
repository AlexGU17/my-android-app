package com.horchestra.security

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import kotlinx.coroutines.CancellationException

/**
 * Durable, payload-free security audit writer. Critical events bypass diagnostic
 * filters and propagate persistence failures to the security operation.
 */
class SecurityAuditLogger(private val central: CentralLoggingManager) {
    suspend fun record(
        operation: String,
        status: LogEventStatus,
        secretKind: String,
        context: OperationContext,
        errorCode: String? = null,
        migratedCount: Int? = null
    ) {
        val safeOperation = operation.lowercase().filter { it.isLetterOrDigit() || it == '.' || it == '_' }.take(64)
        val safeKind = secretKind.lowercase().filter { it.isLetterOrDigit() || it == '_' }.take(32)
        central.emitCritical(LogEvent(
            operationId = context.operationId,
            parentOperationId = context.parentOperationId,
            traceId = context.traceId,
            requestId = context.requestId,
            conversationId = context.conversationId,
            projectId = context.projectId,
            taskId = context.taskId,
            level = when (status) {
                LogEventStatus.FAILED, LogEventStatus.REJECTED -> LogLevel.ERROR
                LogEventStatus.CANCELLED -> LogLevel.WARNING
                else -> LogLevel.INFO
            },
            category = LogEventCategory.SECURITY,
            component = "SecurityAuditLogger",
            eventName = "security.$safeOperation",
            message = "Security operation $safeOperation: ${status.name.lowercase()}",
            status = status,
            errorCode = errorCode,
            attributes = buildMap {
                put("security_operation", safeOperation)
                put("credential_provider", safeKind)
                migratedCount?.let { put("migrated_credential_count", it.coerceAtLeast(0).toString()) }
            }
        ))
    }
}

/**
 * Decorates the Keystore-backed manager. Every credential mutation and key
 * rotation is preceded by a durable audit STARTED event. No credential, secret
 * identifier, ciphertext, key alias, or exception message is ever logged.
 */
class AuditedSecurityManager(
    private val delegate: SecurityManager,
    private val auditLogger: SecurityAuditLogger
) : SecurityManager {
    override suspend fun storeSecret(secretId: String, plainText: String) {
        val context = OperationContext.newSystemOperation()
        val kind = secretKind(secretId)
        auditLogger.record("credential.store", LogEventStatus.STARTED, kind, context)
        try {
            delegate.storeSecret(secretId, plainText)
            auditLogger.record("credential.store", LogEventStatus.SUCCESS, kind, context)
        } catch (cancelled: CancellationException) {
            auditLogger.record("credential.store", LogEventStatus.CANCELLED, kind, context, "CANCELLED")
            throw cancelled
        } catch (error: Exception) {
            auditLogger.record("credential.store", LogEventStatus.FAILED, kind, context, error::class.java.simpleName)
            throw error
        }
    }

    override suspend fun getSecret(secretId: String): String? = delegate.getSecret(secretId)

    override suspend fun deleteSecret(secretId: String) {
        val context = OperationContext.newSystemOperation()
        val kind = secretKind(secretId)
        auditLogger.record("credential.delete", LogEventStatus.STARTED, kind, context)
        try {
            delegate.deleteSecret(secretId)
            auditLogger.record("credential.delete", LogEventStatus.SUCCESS, kind, context)
        } catch (cancelled: CancellationException) {
            auditLogger.record("credential.delete", LogEventStatus.CANCELLED, kind, context, "CANCELLED")
            throw cancelled
        } catch (error: Exception) {
            auditLogger.record("credential.delete", LogEventStatus.FAILED, kind, context, error::class.java.simpleName)
            throw error
        }
    }

    override suspend fun hasSecret(secretId: String): Boolean = delegate.hasSecret(secretId)

    override suspend fun rotateKey(): KeyRotationResult {
        val context = OperationContext.newSystemOperation()
        auditLogger.record("keystore.rotate", LogEventStatus.STARTED, "keystore", context)
        return try {
            when (val result = delegate.rotateKey()) {
                is KeyRotationResult.Success -> {
                    auditLogger.record(
                        "keystore.rotate", LogEventStatus.SUCCESS, "keystore", context,
                        migratedCount = result.migratedSecretCount
                    )
                    result
                }
                is KeyRotationResult.Failure -> {
                    auditLogger.record("keystore.rotate", LogEventStatus.FAILED, "keystore", context, "KEY_ROTATION_FAILED")
                    result
                }
            }
        } catch (cancelled: CancellationException) {
            auditLogger.record("keystore.rotate", LogEventStatus.CANCELLED, "keystore", context, "CANCELLED")
            throw cancelled
        } catch (error: Exception) {
            auditLogger.record("keystore.rotate", LogEventStatus.FAILED, "keystore", context, error::class.java.simpleName)
            throw error
        }
    }

    private fun secretKind(secretId: String): String = when {
        secretId.startsWith("provider_secret.openai") -> "openai"
        secretId.startsWith("provider_secret.deepseek") -> "deepseek"
        secretId.startsWith("provider_secret.qwen") -> "qwen"
        secretId.startsWith("provider_secret.gigachat") -> "gigachat"
        secretId.startsWith("provider_secret.yandexgpt") -> "yandexgpt"
        else -> "provider_credential"
    }
}
