package com.horchestra.hods.data.repository

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Единственная фасадная точка событий HODS: изменения кода, сборки, тесты и Git.
 * В payload допускаются только идентификаторы и короткие безопасные сводки —
 * команды, diff, исходный код, токены и полные логи сюда передавать запрещено.
 */
@Singleton
class HodsActivityLogger @Inject constructor(
    private val central: CentralLoggingManager
) {
    suspend fun codeChange(
        operationId: OperationId, taskId: String, changeId: String,
        changeType: String, safePathSummary: String, validationStatus: String,
        context: OperationContext? = null
    ) = emit(
        operationId, LogEventCategory.CODE_CHANGE, "HODS.CodeChange",
        "hods.code_change.${validationStatus.lowercase().take(24)}",
        "Изменение кода ${changeType.take(24)}: ${safePathSummary.take(96)}",
        when (validationStatus.uppercase()) {
            "VALIDATED" -> LogEventStatus.SUCCESS
            "REJECTED" -> LogEventStatus.REJECTED
            else -> LogEventStatus.INFO
        },
        LogLevel.INFO, taskId = taskId, attributes = mapOf("change_id" to changeId.take(64)),
        context = context
    )

    suspend fun build(
        operationId: OperationId, taskId: String, buildId: String,
        status: String, exitCode: Int?, durationMs: Long?, context: OperationContext? = null
    ) = emit(
        operationId, LogEventCategory.BUILD, "HODS.Build",
        "hods.build.${status.lowercase().take(32)}",
        "Состояние сборки HODS: ${status.take(32)}, exitCode=${exitCode ?: "—"}",
        statusFor(status), levelFor(status), taskId = taskId, buildId = buildId,
        durationMs = durationMs, context = context
    )

    suspend fun test(
        operationId: OperationId, taskId: String, buildId: String, testExecutionId: String,
        total: Int, passed: Int, failed: Int, skipped: Int, context: OperationContext? = null
    ) = emit(
        operationId, LogEventCategory.TEST, "HODS.Tests", "hods.tests.completed",
        "Тесты завершены: всего=$total, успешно=$passed, ошибок=$failed, пропущено=$skipped",
        when {
            failed > 0 -> LogEventStatus.FAILED
            total == 0 -> LogEventStatus.REJECTED
            else -> LogEventStatus.SUCCESS
        },
        when {
            failed > 0 -> LogLevel.ERROR
            total == 0 -> LogLevel.WARNING
            else -> LogLevel.INFO
        },
        taskId = taskId, buildId = buildId, testExecutionId = testExecutionId,
        context = context
    )

    suspend fun git(
        operationId: OperationId, taskId: String?, gitOperationId: String,
        operation: String, success: Boolean, safeSummary: String,
        context: OperationContext? = null
    ) = emit(
        operationId, LogEventCategory.GIT, "HODS.Git",
        "hods.git.${operation.lowercase().take(32)}",
        "Git-операция ${operation.take(32)}: ${safeSummary.take(128)}",
        when {
            success -> LogEventStatus.SUCCESS
            safeSummary.contains("заблокирована", ignoreCase = true) -> LogEventStatus.REJECTED
            else -> LogEventStatus.FAILED
        },
        when {
            success -> LogLevel.INFO
            safeSummary.contains("заблокирована", ignoreCase = true) -> LogLevel.WARNING
            else -> LogLevel.ERROR
        },
        taskId = taskId, gitOperationId = gitOperationId, context = context
    )

    suspend fun gitIntent(
        operationId: OperationId, taskId: String?, gitOperationId: String,
        operation: String, context: OperationContext? = null
    ) {
        central.emitCritical(
            LogEvent(
                operationId = operationId, level = LogLevel.WARNING,
                category = LogEventCategory.GIT, component = "HODS.Git",
                eventName = "hods.git.${operation.lowercase().take(32)}.started",
                message = "Начата Git-операция ${operation.take(32)}; результат ожидает подтверждения",
                status = LogEventStatus.STARTED,
                traceId = context?.traceId ?: operationId.value,
                parentOperationId = context?.parentOperationId,
                conversationId = context?.conversationId,
                projectId = context?.projectId,
                taskId = context?.taskId ?: taskId,
                requestId = context?.requestId,
                gitOperationId = gitOperationId,
                attributes = mapOf("audit_phase" to "INTENT")
            )
        )
    }

    suspend fun gitResult(
        operationId: OperationId, taskId: String?, gitOperationId: String,
        operation: String, success: Boolean, safeSummary: String,
        context: OperationContext? = null
    ) {
        central.emitCritical(
            LogEvent(
                operationId = operationId,
                level = if (success) LogLevel.INFO else LogLevel.ERROR,
                category = LogEventCategory.GIT, component = "HODS.Git",
                eventName = "hods.git.${operation.lowercase().take(32)}",
                message = "Git-операция ${operation.take(32)}: ${safeSummary.take(128)}",
                status = if (success) LogEventStatus.SUCCESS else LogEventStatus.FAILED,
                traceId = context?.traceId ?: operationId.value,
                parentOperationId = context?.parentOperationId,
                conversationId = context?.conversationId,
                projectId = context?.projectId,
                taskId = context?.taskId ?: taskId,
                requestId = context?.requestId,
                gitOperationId = gitOperationId,
                attributes = mapOf("audit_phase" to "RESULT")
            )
        )
    }


    /** Records the real remote-agent execution lifecycle without request payloads or source content. */
    suspend fun agentExecution(
        operationId: OperationId,
        taskId: String,
        agentId: String,
        executionId: String,
        action: String,
        phase: String,
        status: LogEventStatus,
        durationMs: Long? = null,
        failureType: String? = null,
        context: OperationContext? = null
    ) {
        val safeAction = action.lowercase().take(32)
        val safePhase = phase.lowercase().take(16)
        val attributes = buildMap {
            put("execution_id", executionId.take(64))
            put("action", action.take(32))
            put("phase", safePhase)
            failureType?.takeIf { it.isNotBlank() }?.let { put("failure_type", it.take(96)) }
        }
        central.emit(
            LogEvent(
                operationId = operationId,
                level = when (status) {
                    LogEventStatus.FAILED, LogEventStatus.REJECTED -> LogLevel.ERROR
                    LogEventStatus.CANCELLED -> LogLevel.WARNING
                    else -> LogLevel.INFO
                },
                category = LogEventCategory.AGENT,
                component = "HODS.Agent",
                eventName = "hods.agent.execution.$safeAction.$safePhase",
                message = "Выполнение HODS-агента: $action / $safePhase",
                status = status,
                traceId = context?.traceId ?: operationId.value,
                parentOperationId = context?.parentOperationId,
                conversationId = context?.conversationId,
                projectId = context?.projectId,
                taskId = context?.taskId ?: taskId,
                requestId = context?.requestId,
                agentId = agentId,
                durationMs = durationMs,
                attributes = attributes
            )
        )
    }

    private suspend fun emit(
        operationId: OperationId, category: LogEventCategory, component: String,
        eventName: String, message: String, status: LogEventStatus, level: LogLevel,
        taskId: String? = null, buildId: String? = null,
        testExecutionId: String? = null, gitOperationId: String? = null,
        durationMs: Long? = null, attributes: Map<String, String> = emptyMap(),
        context: OperationContext? = null
    ) {
        central.emit(
            LogEvent(
                operationId = operationId, level = level, category = category,
                component = component, eventName = eventName, message = message,
                status = status, traceId = context?.traceId ?: operationId.value,
                parentOperationId = context?.parentOperationId,
                conversationId = context?.conversationId,
                projectId = context?.projectId,
                taskId = context?.taskId ?: taskId,
                requestId = context?.requestId,
                buildId = buildId, testExecutionId = testExecutionId,
                gitOperationId = gitOperationId, durationMs = durationMs,
                attributes = attributes
            )
        )
    }

    private fun statusFor(status: String) = when (status.uppercase()) {
        "SUCCESS", "COMPLETED" -> LogEventStatus.SUCCESS
        "FAILED", "ERROR", "TIMEOUT" -> LogEventStatus.FAILED
        "CANCELLED" -> LogEventStatus.CANCELLED
        else -> LogEventStatus.INFO
    }

    private fun levelFor(status: String) =
        if (statusFor(status) == LogEventStatus.FAILED) LogLevel.ERROR else LogLevel.INFO
}
