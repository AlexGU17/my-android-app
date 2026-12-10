package com.horchestra.presentation.diagnostics

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.LogEntry
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

data class DiagnosticsExport(val fileName: String, val mimeType: String, val bytes: ByteArray)

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    application: Application,
    private val logs: ErrorLogManager,
    private val database: AppDatabase
) : AndroidViewModel(application) {
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries = _entries.asStateFlow()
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

    init {
        val prefs = application.getSharedPreferences("diagnostics", 0)
        _retentionDays.value = prefs.getInt("retention_days", 30)
        _maxMb.value = (prefs.getLong("retention_max_bytes", 10L * 1024L * 1024L) / (1024L * 1024L)).toInt()
        refresh()
    }

    fun setPeriod(days: Int) { from = System.currentTimeMillis() - days.coerceIn(1, 365).toLong() * 86_400_000L; to = System.currentTimeMillis(); refresh() }
    fun setLevels(levels: Set<LogLevel>) { selectedLevels = levels.ifEmpty { setOf(LogLevel.ERROR, LogLevel.CRITICAL) }; refresh() }
    fun setComponent(value: String?) { component = value?.takeIf { it.isNotBlank() && it != "Все компоненты" }; refresh() }
    fun setProvider(value: String?) { provider = value?.takeIf { it.isNotBlank() && it != "Все провайдеры" }; refresh() }

    fun refresh() { viewModelScope.launch {
        runCatching {
            _components.value = logs.components(); _providers.value = logs.providers()
            _entries.value = logs.query(from, to, selectedLevels, component, provider)
            _status.value = "Записей: ${_entries.value.size}"
        }.onFailure { _status.value = "Не удалось прочитать журнал: ${it.javaClass.simpleName}" }
    } }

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

    suspend fun export(format: ExportFormat): DiagnosticsExport {
        val result = logs.export(from, to, selectedLevels, format, true, component, provider)
        return DiagnosticsExport(result.fileName, if (format == ExportFormat.JSON) "application/json" else "text/plain", result.content)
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
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("error-log.json")); zip.write(log.content); zip.closeEntry()
            zip.putNextEntry(ZipEntry("environment.json")); zip.write(metadata.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write("H-Orchestra diagnostic package. Contains sanitised error log and non-secret environment metadata only.".toByteArray())
            zip.closeEntry()
        }
        return DiagnosticsExport("h-orchestra_diagnostics_${System.currentTimeMillis()}.zip", "application/zip", bytes.toByteArray())
    }
}
