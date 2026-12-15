package com.horchestra.presentation.diagnostics

import com.horchestra.data.LogEventEntity
import com.horchestra.logging.ExportFormat
import org.json.JSONArray
import org.json.JSONObject

/** Pure formatter so unified JSON/TXT exports can be validated without Android UI state. */
object UnifiedDiagnosticsExportFormatter {
    fun format(legacyContent: ByteArray, events: List<LogEventEntity>, format: ExportFormat): ByteArray =
        when (format) {
            ExportFormat.JSON -> {
                val root = JSONObject(legacyContent.toString(Charsets.UTF_8))
                val array = JSONArray()
                events.forEach { array.put(it.toSafeJson()) }
                root.put("events", array).put("eventCount", events.size)
                root.toString(2).toByteArray(Charsets.UTF_8)
            }
            ExportFormat.TXT -> buildString {
                append(legacyContent.toString(Charsets.UTF_8))
                appendLine()
                appendLine("=== Unified Core/HODS events ===")
                events.forEach { event ->
                    appendLine("[${event.timestamp}] ${event.level} ${event.category} ${event.component} ${event.eventName}")
                    appendLine("operation_id=${event.operationId} status=${event.status}")
                    appendLine(event.message)
                }
            }.toByteArray(Charsets.UTF_8)
        }

    fun eventsJson(events: List<LogEventEntity>): String = JSONArray().apply { events.forEach { put(it.toSafeJson()) } }.toString()

    fun eventJson(event: LogEventEntity): JSONObject = event.toSafeJson()

    private fun LogEventEntity.toSafeJson() = JSONObject().apply {
        put("eventId", eventId); put("operationId", operationId); put("timestamp", timestamp)
        put("level", level); put("category", category); put("component", component)
        put("eventName", eventName); put("message", message); put("status", status)
        put("parentEventId", parentEventId); put("parentOperationId", parentOperationId)
        put("traceId", traceId); put("requestId", requestId); put("conversationId", conversationId)
        put("projectId", projectId); put("taskId", taskId); put("agentId", agentId)
        put("providerId", providerId); put("modelId", modelId); put("buildId", buildId)
        put("testExecutionId", testExecutionId); put("gitOperationId", gitOperationId)
        put("durationMs", durationMs); put("errorCode", errorCode); put("operationStage", operationStage)
        put("attributes", JSONObject(attributesJson))
    }
}
