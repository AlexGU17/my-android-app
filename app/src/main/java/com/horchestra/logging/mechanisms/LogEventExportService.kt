package com.horchestra.logging.mechanisms

import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.domain.LogLevel
import com.horchestra.logging.OperationId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject

enum class LogExportFormat { JSON, TXT }

data class LogExportResult(
    val fileName: String,
    val mimeType: String,
    val recordCount: Int,
    val content: ByteArray
)

class LogEventExportService @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun export(
        from: Long,
        to: Long,
        format: LogExportFormat,
        operationId: OperationId? = null,
        component: String? = null,
        category: LogEventCategory? = null,
        level: LogLevel? = null,
        providerId: String? = null,
        limit: Int = 5000
    ): LogExportResult {
        require(from > 0 && to >= from)
        val rows = logging.search(from, to, operationId, component, category, level, providerId, limit.coerceIn(1, 5000))
        val text = when (format) {
            LogExportFormat.JSON -> rows.joinToString(prefix = "[", postfix = "]", separator = ",") { row ->
                """{"event_id":${quote(row.eventId)},"operation_id":${quote(row.operationId)},"timestamp":${row.timestamp},"level":${quote(row.level)},"category":${quote(row.category)},"component":${quote(row.component)},"event_name":${quote(row.eventName)},"message":${quote(row.message)},"status":${quote(row.status)},"trace_id":${quote(row.traceId)},"provider_id":${nullable(row.providerId)},"error_code":${nullable(row.errorCode)},"attributes":${validJsonObject(row.attributesJson)}}"""
            }
            LogExportFormat.TXT -> rows.joinToString(separator = "\n") { row ->
                "${row.timestamp} [${row.level}] ${row.category}/${row.component} ${row.eventName} status=${row.status} operation=${row.operationId} message=${row.message}"
            }
        }
        val extension = if (format == LogExportFormat.JSON) "json" else "txt"
        val mime = if (format == LogExportFormat.JSON) "application/json" else "text/plain"
        return LogExportResult("h-orchestra-logs-${from}-${to}.$extension", mime, rows.size, text.toByteArray(Charsets.UTF_8))
    }

    private fun quote(value: String): String = "\"" + value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t") + "\""

    private fun nullable(value: String?): String = value?.let(::quote) ?: "null"

    /** DAO stores attributes as JSON; malformed content is exported as a quoted safe string. */
    private fun validJsonObject(value: String): String =
        runCatching { Json.parseToJsonElement(value) }
            .getOrNull()
            ?.takeIf { it is JsonObject }
            ?.toString()
            ?: quote(value)
}
