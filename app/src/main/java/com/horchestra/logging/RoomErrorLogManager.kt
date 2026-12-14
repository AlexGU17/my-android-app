package com.horchestra.logging

import com.horchestra.data.ErrorLogEntity
import com.horchestra.data.dao.ErrorLogDao
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentLinkedQueue

class RoomErrorLogManager(
    private val errorLogDao: ErrorLogDao,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String,
    private val writerScope: CoroutineScope
) : ErrorLogManager {
    // log() remains non-blocking for UI callers, but reads must not race writes
    // that were already accepted by log(). Keep the jobs until a read flushes them.
    private val pendingWrites = ConcurrentLinkedQueue<Job>()

    override fun log(entry: LogEntry) {
        val write = writerScope.launch {
            try {
                errorLogDao.insert(entry.sanitized().toEntity())
            } catch (e: Exception) {
                android.util.Log.e("RoomErrorLogManager", "Не удалось записать запись журнала (${e::class.simpleName})")
            }
        }
        // Adding the Job synchronously makes it visible to a query started
        // immediately after log() returns, even if the IO coroutine has not run yet.
        pendingWrites.add(write)
    }

    /**
     * Durable ordering point for events that must exist before a UI transition.
     * Unlike log(), this method returns only after Room has committed the row.
     */
    override suspend fun logAndAwait(entry: LogEntry) {
        awaitPendingWrites()
        errorLogDao.insert(entry.sanitized().toEntity())
    }

    private fun LogEntry.sanitized() = copy(
        message = exceptionSanitizer.sanitizeMessage(message, emptySet()),
        sanitizedExceptionMessage = sanitizedExceptionMessage?.let {
            exceptionSanitizer.sanitizeMessage(it, emptySet())
        },
        stackSummary = stackSummary?.let { exceptionSanitizer.sanitizeStackSummary(it) },
        safeServerDescription = safeServerDescription?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
        attemptSequence = attemptSequence?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
        recommendation = recommendation?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) }
    )

    private suspend fun awaitPendingWrites() {
        while (true) {
            val writes = pendingWrites.toList()
            if (writes.isEmpty()) return
            writes.joinAll()
            writes.forEach { pendingWrites.remove(it) }
        }
    }

    override suspend fun query(
        from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?
    ): List<LogEntry> {
        awaitPendingWrites()
        return errorLogDao.getFiltered(
            from, to, levels.map { it.name }, component, providerId
        ).map { it.toLogEntry() }
    }

    override suspend fun components(): List<String> {
        awaitPendingWrites()
        return errorLogDao.getComponents()
    }

    override suspend fun providers(): List<String> {
        awaitPendingWrites()
        return errorLogDao.getProviders()
    }

    override suspend fun clear(): Int {
        awaitPendingWrites()
        return errorLogDao.deleteAll()
    }

    override suspend fun export(
        from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat,
        includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?
    ): ExportResult {
        val entries = query(from, to, levels, component, providerId).map { e ->
            e.copy(
                message = exceptionSanitizer.sanitizeMessage(e.message, emptySet()),
                sanitizedExceptionMessage = e.sanitizedExceptionMessage?.let {
                    exceptionSanitizer.sanitizeMessage(it, emptySet())
                },
                stackSummary = if (includeDebugAndTechnicalContext) e.stackSummary?.let { exceptionSanitizer.sanitizeStackSummary(it) } else null,
                attemptSequence = if (includeDebugAndTechnicalContext) e.attemptSequence else null
            )
        }
        val exportDate = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
        val content = when (format) {
            ExportFormat.JSON -> buildJsonObject {
                put("schemaVersion", SCHEMA_VERSION); put("appVersion", appVersion); put("exportDate", exportDate)
                putJsonArray("records") {
                    entries.forEach { e -> addJsonObject {
                        put("id", e.id); put("timestamp", e.timestamp); put("level", e.level.name)
                        put("errorCode", e.errorCode.name); put("component", e.component)
                        put("providerId", e.providerId); put("modelId", e.modelId); put("requestId", e.requestId)
                        put("message", e.message); put("exceptionClass", e.exceptionClass)
                        put("exceptionMessage", e.sanitizedExceptionMessage)
                        put("operationStage", e.operationStage); put("httpStatus", e.httpStatus)
                        put("serverCode", e.serverCode); put("safeServerDescription", e.safeServerDescription)
                        put("causeCategory", e.causeCategory); put("diagnosisConfidence", e.diagnosisConfidence)
                        put("attemptCount", e.attemptCount); put("durationMs", e.durationMs)
                        put("recommendation", e.recommendation)
                        if (includeDebugAndTechnicalContext) { put("stackSummary", e.stackSummary); put("attemptSequence", e.attemptSequence) }
                        put("appVersion", e.appVersion); put("relatedToUserOperation", e.relatedToUserOperation)
                    } }
                }
            }.toString()
            ExportFormat.TXT -> buildString {
                appendLine("H-Orchestra — экспорт журнала ошибок")
                appendLine("Версия: $appVersion · Дата: $exportDate · Записей: ${entries.size}")
                entries.forEach { e ->
                    appendLine("[${Instant.ofEpochMilli(e.timestamp)}] ${e.level} ${e.errorCode} (${e.component})")
                    appendLine(e.message)
                    e.sanitizedExceptionMessage?.let { appendLine("exception: $it") }
                    e.requestId?.let { appendLine("requestId: $it") }
                    e.operationStage?.let { appendLine("stage: $it") }
                    e.httpStatus?.let { appendLine("httpStatus: $it") }
                    e.serverCode?.let { appendLine("serverCode: $it") }
                    e.safeServerDescription?.let { appendLine("serverDiagnostic: $it") }
                    e.causeCategory?.let { appendLine("causeCategory: $it (${e.diagnosisConfidence ?: "UNKNOWN"})") }
                    e.attemptCount?.let { appendLine("attemptCount: $it") }
                    e.durationMs?.let { appendLine("durationMs: $it") }
                    e.recommendation?.let { appendLine("recommendation: $it") }
                    if (includeDebugAndTechnicalContext) {
                        e.exceptionClass?.let { appendLine("exceptionClass: $it") }
                        e.stackSummary?.let { appendLine("stack: $it") }
                        e.attemptSequence?.let { appendLine("attemptSequence: $it") }
                    }
                    appendLine()
                }
            }
        }
        val ext = format.name.lowercase()
        return ExportResult("h-orchestra_errorlog_${exportDate.substringBefore("T")}.$ext",
            SCHEMA_VERSION, appVersion, exportDate, content.toByteArray(Charsets.UTF_8))
    }

    private fun LogEntry.toEntity() = ErrorLogEntity(
        id, timestamp, level.name, errorCode.name, component, providerId, modelId, requestId,
        message, exceptionClass, sanitizedExceptionMessage, stackSummary, appVersion, relatedToUserOperation,
        operationStage, httpStatus, serverCode, safeServerDescription, causeCategory, diagnosisConfidence,
        attemptCount, durationMs, attemptSequence, recommendation
    )
    private fun ErrorLogEntity.toLogEntry() = LogEntry(
        id, timestamp, level.toEnum(LogLevel.DEBUG), errorCode.toEnum(ErrorCode.UNKNOWN_ERROR),
        component, providerId, modelId, requestId, message, exceptionClass, exceptionMessage,
        stackSummary, appVersion, relatedToUserOperation, operationStage, httpStatus, serverCode,
        safeServerDescription, causeCategory, diagnosisConfidence, attemptCount, durationMs, attemptSequence, recommendation
    )
    private inline fun <reified T : Enum<T>> String.toEnum(default: T): T =
        try { enumValueOf<T>(this) } catch (_: IllegalArgumentException) { default }

    companion object { const val SCHEMA_VERSION = "1.2" }
}
