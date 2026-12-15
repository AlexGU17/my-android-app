package com.horchestra.presentation.diagnostics

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.logging.OperationId
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.LogEntry
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

data class DiagnosticsExport(val fileName: String, val mimeType: String, val bytes: ByteArray)

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    application: Application,
    private val logs: ErrorLogManager,
    private val centralLogs: CentralLoggingManager,
    private val database: AppDatabase
) : AndroidViewModel(application) {
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries = _entries.asStateFlow()
    private val _events = MutableStateFlow<List<LogEventEntity>>(emptyList())
    val events = _events.asStateFlow()
    private val _operations = MutableStateFlow<List<LogOperationEntity>>(emptyList())
    val operations = _operations.asStateFlow()
    private val _components = MutableStateFlow<List<String>>(emptyList())
    val components = _components.asStateFlow()
    private val _providers = MutableStateFlow<List<String>>(emptyList())
    val providers = _providers.asStateFlow()
    private val _status = MutableStateFlow("")
    val status = _status.asStateFlow()
    private val _retentionDays = MutableStateFlow(30)
    val retentionDays = _retentionDays.asStateFlow()
    private val _maxMb = MutableStateFlow(10)
    val maxMb = _maxMb.asStateFlow()

    private var from = System.currentTimeMillis() - 30L * 86_400_000L
    private var to = System.currentTimeMillis()
    private var selectedLevels: Set<LogLevel> = LogLevel.values().toSet()
    private var component: String? = null
    private var provider: String? = null
    private var operationIdFilter: OperationId? = null

    init {
        val prefs = application.getSharedPreferences("diagnostics", 0)
        _retentionDays.value = prefs.getInt("retention_days", 30)
        _maxMb.value = (prefs.getLong("retention_max_bytes", 10L * 1024L * 1024L) / (1024L * 1024L)).toInt()
        refresh()
    }

    fun setPeriod(days: Int) {
        from = System.currentTimeMillis() - days.coerceIn(1, 365).toLong() * 86_400_000L
        refresh()
    }
    fun setLevels(levels: Set<LogLevel>) { selectedLevels = levels.ifEmpty { setOf(LogLevel.ERROR, LogLevel.CRITICAL) }; refresh() }
    fun setComponent(value: String?) { component = value?.takeIf { it.isNotBlank() && it != "Все компоненты" }; refresh() }
    fun setProvider(value: String?) { provider = value?.takeIf { it.isNotBlank() && it != "Все провайдеры" }; refresh() }
    fun setOperationId(value: String?) {
        val raw = value?.trim().orEmpty()
        operationIdFilter = if (raw.isBlank()) null else runCatching { OperationId.parse(raw) }.getOrNull()
        if (raw.isNotBlank() && operationIdFilter == null) {
            _status.value = "Некорректный operation_id: ожидается UUID"
            _events.value = emptyList()
            return
        }
        refresh()
    }

    fun refresh() {
        // Advance the upper bound on every refresh. A screen kept open while new
        // events are logged must not permanently exclude those later timestamps.
        to = System.currentTimeMillis()
        viewModelScope.launch {
            runCatching {
                _components.value = (logs.components() + centralLogs.distinctComponents()).distinct().sorted()
                _providers.value = (logs.providers() + centralLogs.distinctProviders()).distinct().sorted()
                _entries.value = logs.query(from, to, selectedLevels, component, provider)
                _events.value = centralLogs.search(from, to, operationId = operationIdFilter, component = component, providerId = provider, limit = 1000).filter { it.level in selectedLevels.map { it.name }.toSet() }
                _operations.value = centralLogs.recentOperations(200)
                _status.value = "Ошибок: ${_entries.value.size}; событий Core/HODS: ${_events.value.size}"
            }.onFailure { _status.value = "Не удалось прочитать журнал: ${it.javaClass.simpleName}" }
        }
    }

    fun clearLogs() { viewModelScope.launch {
        runCatching { val count = logs.clear(); _status.value = "Удалено записей: $count"; refresh() }
            .onFailure { _status.value = "Не удалось очистить журнал" }
    } }

    fun saveRetention(days: Int, mb: Int) {
        val d = days.coerceIn(1, 365); val m = mb.coerceIn(1, 100)
        getApplication<Application>().getSharedPreferences("diagnostics", 0).edit()
            .putInt("retention_days", d).putLong("retention_max_bytes", m.toLong() * 1024L * 1024L).apply()
        _retentionDays.value = d; _maxMb.value = m
        _status.value = "Параметры хранения сохранены."
    }

    fun reportExportSaved(fileName: String) { _status.value = "Файл сохранён: $fileName" }

    fun reportExportFailure(reason: String) { _status.value = "Не удалось сохранить файл. Проверьте доступ к выбранному месту и свободное место. $reason" }

    suspend fun export(format: ExportFormat): DiagnosticsExport {
        val result = logs.export(from, to, selectedLevels, format, true, component, provider)
        val unifiedEvents = centralLogs.search(from, to, operationId = operationIdFilter, component = component, providerId = provider, limit = 5000).filter { it.level in selectedLevels.map { it.name }.toSet() }
        val bytes = if (format == ExportFormat.JSON) {
            val root = JSONObject(result.content.toString(Charsets.UTF_8))
            val array = org.json.JSONArray()
            unifiedEvents.forEach { array.put(it.toSafeJson()) }
            root.put("events", array).put("eventCount", unifiedEvents.size)
            root.toString(2).toByteArray(Charsets.UTF_8)
        } else {
            buildString {
                append(result.content.toString(Charsets.UTF_8))
                appendLine()
                appendLine("=== Unified Core/HODS events ===")
                unifiedEvents.forEach { event ->
                    appendLine("[${event.timestamp}] ${event.level} ${event.category} ${event.component} ${event.eventName}")
                    appendLine("operation_id=${event.operationId} status=${event.status}")
                    appendLine(event.message)
                }
            }.toByteArray(Charsets.UTF_8)
        }
        return DiagnosticsExport(
            result.fileName.replace("errorlog", "unified-diagnostics"),
            if (format == ExportFormat.JSON) "application/json" else "text/plain",
            bytes
        )
    }

    private fun LogEventEntity.toSafeJson() = JSONObject().apply {
        put("eventId", eventId); put("operationId", operationId); put("timestamp", timestamp)
        put("level", level); put("category", category); put("component", component)
        put("eventName", eventName); put("message", message); put("status", status)
        put("traceId", traceId); put("requestId", requestId); put("conversationId", conversationId)
        put("projectId", projectId); put("taskId", taskId); put("agentId", agentId)
        put("providerId", providerId); put("modelId", modelId); put("buildId", buildId)
        put("testExecutionId", testExecutionId); put("gitOperationId", gitOperationId)
        put("durationMs", durationMs); put("errorCode", errorCode); put("operationStage", operationStage)
        put("attributes", org.json.JSONObject(attributesJson))
    }

    suspend fun diagnosticZip(): DiagnosticsExport {
        val log = logs.export(from, to, selectedLevels, ExportFormat.JSON, true, component, provider)
        val app = getApplication<Application>()
        val packageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        val metadata = JSONObject().apply {
            put("appId", app.packageName); put("appVersion", packageInfo.versionName ?: "unknown")
            put("versionCode", packageInfo.longVersionCode); put("androidSdk", android.os.Build.VERSION.SDK_INT)
            put("deviceManufacturer", android.os.Build.MANUFACTURER); put("deviceModel", android.os.Build.MODEL)
            val sqlite = database.openHelper.readableDatabase
            val subsystemState = JSONObject()
            listOf("conversations", "providers", "models", "error_logs", "requests").forEach { table ->
                val exists = sqlite.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }
                if (exists) {
                    val count = sqlite.query("SELECT COUNT(*) FROM ${table}").use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
                    subsystemState.put(table, JSONObject().put("status", "available").put("records", count))
                } else subsystemState.put(table, JSONObject().put("status", "not_installed"))
            }
            put("database", "Room / h-orchestra.db")
            put("subsystems", subsystemState)
            put("diagnosticScope", "No chat content, API keys, OAuth secrets, request prompts or response bodies")
        }.toString(2)
        val unifiedEvents = centralLogs.search(from, to, operationId = operationIdFilter, component = component, providerId = provider, limit = 5000).filter { it.level in selectedLevels.map { level -> level.name }.toSet() }
        val operations = centralLogs.recentOperations(1000)
        val eventsJson = org.json.JSONArray().apply { unifiedEvents.forEach { put(it.toSafeJson()) } }.toString()
        val operationsJson = org.json.JSONArray().apply {
            operations.forEach { operation -> put(JSONObject().apply {
                put("operationId", operation.operationId); put("traceId", operation.traceId)
                put("parentOperationId", operation.parentOperationId); put("conversationId", operation.conversationId)
                put("projectId", operation.projectId); put("taskId", operation.taskId)
                put("startedAt", operation.startedAt); put("updatedAt", operation.updatedAt)
                put("finishedAt", operation.finishedAt); put("status", operation.status)
                put("eventCount", operation.eventCount)
            }) }
        }.toString()
        val bytes = DiagnosticArchiveBuilder.build(
            log.content, metadata.toByteArray(Charsets.UTF_8),
            eventsJson.toByteArray(Charsets.UTF_8),
            operationsJson.toByteArray(Charsets.UTF_8)
        )
        return DiagnosticsExport("h-orchestra_diagnostics_${System.currentTimeMillis()}.zip", "application/zip", bytes)
    }
}
