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

/**
 * Реализация [ErrorLogManager] на Room (§39). [log] не suspend (контракт
 * интерфейса — fire-and-forget), поэтому реальная запись выполняется в
 * [writerScope] (внедряется как долгоживущий scope уровня приложения/Hilt
 * @Singleton, НЕ привязанный к жизни конкретного экрана).
 *
 * §39.4: ошибка самой записи не должна ронять приложение и не должна порождать
 * рекурсивное логирование через этот же ErrorLogManager — поэтому при сбое
 * записи используется android.util.Log, а не повторный вызов [log].
 */
class RoomErrorLogManager(
    private val errorLogDao: ErrorLogDao,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String,
    private val writerScope: CoroutineScope
) : ErrorLogManager {

    override fun log(entry: LogEntry) {
        writerScope.launch {
            try {
                errorLogDao.insert(entry.toEntity())
            } catch (e: Exception) {
                android.util.Log.e("RoomErrorLogManager", "Не удалось записать запись журнала (§39.4)", e)
            }
        }
    }

    override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>): List<LogEntry> =
        errorLogDao.getInRange(from, to, levels.map { it.name }).map { it.toLogEntry() }

    override suspend fun export(
        from: Long,
        to: Long,
        levels: Set<LogLevel>,
        format: ExportFormat,
        includeDebugAndTechnicalContext: Boolean
    ): ExportResult {
        val entries = errorLogDao.getInRange(from, to, levels.map { it.name }).map { it.toLogEntry() }

        // §39.6: "перед сериализацией и сохранением выполняется та же санитизация,
        // что и при записи" — повторная, защитная санитизация прямо перед экспортом.
        val sanitized = entries.map { e ->
            e.copy(
                sanitizedExceptionMessage = e.sanitizedExceptionMessage
                    ?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                stackSummary = if (includeDebugAndTechnicalContext) {
                    e.stackSummary?.let { exceptionSanitizer.sanitizeStackSummary(it) }
                } else {
                    null // расширенный технический контекст — только по явному включению (§39.6)
                }
            )
        }

        val exportDateIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(System.currentTimeMillis()))
        val content = when (format) {
            ExportFormat.JSON -> buildJson(sanitized, exportDateIso, includeDebugAndTechnicalContext)
            ExportFormat.TXT -> buildTxt(sanitized, exportDateIso)
        }

        val datePart = exportDateIso.substringBefore("T")
        val fileName = "h-orchestra_errorlog_v${appVersion}_$datePart.${format.name.lowercase()}"

        return ExportResult(
            fileName = fileName,
            schemaVersion = SCHEMA_VERSION,
            appVersion = appVersion,
            exportDateIso8601 = exportDateIso,
            content = content.toByteArray(Charsets.UTF_8)
        )
    }

    /** §31: выгрузка пустого журнала за период без записей — корректный валидный
     * файл (пустой массив records), не ошибка. buildJsonArray на пустом списке
     * уже даёт валидный "[]" — отдельной веткой not-empty не нужна. */
    private fun buildJson(entries: List<LogEntry>, exportDateIso: String, includeTechnicalContext: Boolean): String {
        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put("appVersion", appVersion)
            put("exportDate", exportDateIso)
            putJsonArray("records") {
                entries.forEach { e ->
                    addJsonObject {
                        put("id", e.id)
                        put("timestamp", e.timestamp)
                        put("level", e.level.name)
                        put("errorCode", e.errorCode.name)
                        put("component", e.component)
                        put("providerId", JsonPrimitive(e.providerId))
                        put("modelId", JsonPrimitive(e.modelId))
                        put("requestId", JsonPrimitive(e.requestId))
                        put("message", e.message)
                        put("exceptionClass", JsonPrimitive(e.exceptionClass))
                        put("exceptionMessage", JsonPrimitive(e.sanitizedExceptionMessage))
                        if (includeTechnicalContext) put("stackSummary", JsonPrimitive(e.stackSummary))
                        put("appVersion", e.appVersion)
                        put("relatedToUserOperation", e.relatedToUserOperation)
                    }
                }
            }
        }
        return root.toString()
    }

    private fun buildTxt(entries: List<LogEntry>, exportDateIso: String): String = buildString {
        appendLine("H-Orchestra — экспорт журнала ошибок")
        appendLine("schemaVersion: $SCHEMA_VERSION, appVersion: $appVersion, exportDate: $exportDateIso")
        appendLine("Записей: ${entries.size}")
        appendLine("---")
        entries.forEach { e ->
            appendLine("[${Instant.ofEpochMilli(e.timestamp)}] ${e.level} ${e.errorCode} (${e.component})")
            appendLine("  ${e.message}")
            e.sanitizedExceptionMessage?.let { appendLine("  exception: $it") }
            e.requestId?.let { appendLine("  requestId: $it") }
            appendLine()
        }
    }

    private fun LogEntry.toEntity() = ErrorLogEntity(
        id = id,
        timestamp = timestamp,
        level = level.name,
        errorCode = errorCode.name,
        component = component,
        providerId = providerId,
        modelId = modelId,
        requestId = requestId,
        message = message,
        exceptionClass = exceptionClass,
        exceptionMessage = sanitizedExceptionMessage,
        stackSummary = stackSummary,
        appVersion = appVersion,
        relatedToUserOperation = relatedToUserOperation
    )

    private fun ErrorLogEntity.toLogEntry() = LogEntry(
        id = id,
        timestamp = timestamp,
        level = level.toEnumOrDefault(LogLevel.DEBUG),
        errorCode = errorCode.toEnumOrDefault(ErrorCode.UNKNOWN_ERROR),
        component = component,
        providerId = providerId,
        modelId = modelId,
        requestId = requestId,
        message = message,
        exceptionClass = exceptionClass,
        sanitizedExceptionMessage = exceptionMessage,
        stackSummary = stackSummary,
        appVersion = appVersion,
        relatedToUserOperation = relatedToUserOperation
    )

    private inline fun <reified T : Enum<T>> String.toEnumOrDefault(default: T): T =
        try {
            enumValueOf<T>(this)
        } catch (e: IllegalArgumentException) {
            default
        }

    companion object {
        const val SCHEMA_VERSION = "1.0"
    }
}
