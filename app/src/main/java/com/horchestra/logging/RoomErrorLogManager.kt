package com.horchestra.logging

import com.horchestra.data.ErrorLogEntity
import com.horchestra.data.dao.ErrorLogDao
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.format.DateTimeFormatter

class RoomErrorLogManager(
    private val errorLogDao: ErrorLogDao,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String,
    private val writerScope: CoroutineScope
) : ErrorLogManager {
    override fun log(entry: LogEntry) {
        writerScope.launch {
            try {
                val safe = entry.copy(
                    message = exceptionSanitizer.sanitizeMessage(entry.message, emptySet()),
                    sanitizedExceptionMessage = entry.sanitizedExceptionMessage?.let {
                        exceptionSanitizer.sanitizeMessage(it, emptySet())
                    },
                    stackSummary = entry.stackSummary?.let { exceptionSanitizer.sanitizeStackSummary(it) }
                )
                errorLogDao.insert(safe.toEntity())
            } catch (e: Exception) {
                android.util.Log.e("RoomErrorLogManager", "Не удалось записать запись журнала (${e::class.simpleName})")
            }
        }
    }

    override suspend fun query(
        from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?
    ): List<LogEntry> = errorLogDao.getFiltered(
        from, to, levels.map { it.name }, component, providerId
    ).map { it.toLogEntry() }

    override suspend fun components(): List<String> = errorLogDao.getComponents()
    override suspend fun providers(): List<String> = errorLogDao.getProviders()
    override suspend fun clear(): Int = errorLogDao.deleteAll()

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
                stackSummary = if (includeDebugAndTechnicalContext) {
                    e.stackSummary?.let { exceptionSanitizer.sanitizeStackSummary(it) }
                } else null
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
                        if (includeDebugAndTechnicalContext) put("stackSummary", e.stackSummary)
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
        message, exceptionClass, sanitizedExceptionMessage, stackSummary, appVersion, relatedToUserOperation
    )
    private fun ErrorLogEntity.toLogEntry() = LogEntry(
        id, timestamp, level.toEnum(LogLevel.DEBUG), errorCode.toEnum(ErrorCode.UNKNOWN_ERROR),
        component, providerId, modelId, requestId, message, exceptionClass, exceptionMessage,
        stackSummary, appVersion, relatedToUserOperation
    )
    private inline fun <reified T : Enum<T>> String.toEnum(default: T): T =
        try { enumValueOf<T>(this) } catch (_: IllegalArgumentException) { default }

    companion object { const val SCHEMA_VERSION = "1.1" }
}
