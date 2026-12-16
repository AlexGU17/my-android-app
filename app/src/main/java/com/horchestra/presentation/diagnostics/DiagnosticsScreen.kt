package com.horchestra.presentation.diagnostics

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ExportFormat
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(viewModel: DiagnosticsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val components by viewModel.components.collectAsStateWithLifecycle()
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val days by viewModel.retentionDays.collectAsStateWithLifecycle()
    val maxMb by viewModel.maxMb.collectAsStateWithLifecycle()
    var period by remember { mutableStateOf("30 дней") }
    var component by remember { mutableStateOf("Все компоненты") }
    var provider by remember { mutableStateOf("Все провайдеры") }
    var operationIdQuery by remember { mutableStateOf("") }
    var levels by remember { mutableStateOf(LogLevel.values().toSet()) }
    var pending by remember { mutableStateOf<DiagnosticsExport?>(null) }
    var clearConfirm by remember { mutableStateOf(false) }
    var retentionDaysInput by remember { mutableStateOf(days.toString()) }
    var maxMbInput by remember { mutableStateOf(maxMb.toString()) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pending
        if (uri == null) {
            viewModel.reportExportFailure("Операция отменена пользователем.")
            pending = null
        } else if (file != null) {
            runCatching {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw java.io.IOException("Системный диалог не предоставил поток записи.")
                stream.use { it.write(file.bytes); it.flush() }
            }.onSuccess {
                viewModel.reportExportSaved(file.fileName)
            }.onFailure {
                viewModel.reportExportFailure(it::class.simpleName ?: "ошибка записи")
            }
            pending = null
        }
    }

    fun saveFile(file: DiagnosticsExport) { pending = file; saveLauncher.launch(file.fileName) }
    fun prepareExport(format: ExportFormat) {
        scope.launch {
            runCatching { viewModel.export(format) }
                .onSuccess { saveFile(it) }
                .onFailure { viewModel.reportExportFailure(it::class.simpleName ?: "ошибка формирования") }
        }
    }
    fun prepareDiagnosticZip() {
        scope.launch {
            runCatching { viewModel.diagnosticZip() }
                .onSuccess { saveFile(it) }
                .onFailure { viewModel.reportExportFailure(it::class.simpleName ?: "ошибка формирования ZIP") }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Диагностика и журналы", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("7 дней", "30 дней", "90 дней").forEach { label ->
                FilterChip(selected = period == label, onClick = {
                    period = label; viewModel.setPeriod(label.substringBefore(' ').toInt())
                }, label = { Text(label) })
            }
        }
        Text("Уровни")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LogLevel.values().forEach { level ->
                FilterChip(selected = level in levels, onClick = {
                    levels = if (level in levels) levels - level else levels + level
                    viewModel.setLevels(levels)
                }, label = { Text(level.name) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = operationIdQuery,
                onValueChange = { operationIdQuery = it },
                modifier = Modifier.weight(1f),
                label = { Text("operation_id") },
                placeholder = { Text("UUID операции") },
                singleLine = true
            )
            Button(onClick = { viewModel.setOperationId(operationIdQuery) }) { Text("Найти") }
        }
        var componentExpanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = componentExpanded, onExpandedChange = { componentExpanded = it }) {
            OutlinedTextField(component, { component = it; viewModel.setComponent(it) }, Modifier.menuAnchor().fillMaxWidth(), label = { Text("Компонент") }, singleLine = true)
            ExposedDropdownMenu(expanded = componentExpanded, onDismissRequest = { componentExpanded = false }) {
                (listOf("Все компоненты") + components).forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { component = item; viewModel.setComponent(item); componentExpanded = false }) }
            }
        }
        var providerExpanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = providerExpanded, onExpandedChange = { providerExpanded = it }) {
            OutlinedTextField(provider, { provider = it; viewModel.setProvider(it) }, Modifier.menuAnchor().fillMaxWidth(), label = { Text("Провайдер") }, singleLine = true)
            ExposedDropdownMenu(expanded = providerExpanded, onDismissRequest = { providerExpanded = false }) {
                (listOf("Все провайдеры") + providers).forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { provider = item; viewModel.setProvider(item); providerExpanded = false }) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { prepareExport(ExportFormat.JSON) }) { Text("JSON") }
            OutlinedButton(onClick = { prepareExport(ExportFormat.TXT) }) { Text("TXT") }
            Button(onClick = { prepareDiagnosticZip() }) { Text("Диагностический ZIP") }
        }
        Text("Хранение журнала", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(retentionDaysInput, { retentionDaysInput = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Дней") }, singleLine = true)
            OutlinedTextField(maxMbInput, { maxMbInput = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Лимит МБ") }, singleLine = true)
            Button(onClick = { viewModel.saveRetention(retentionDaysInput.toIntOrNull() ?: days, maxMbInput.toIntOrNull() ?: maxMb) }) { Text("Сохранить") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.refresh() }) { Text("Обновить") }
            OutlinedButton(onClick = { clearConfirm = true }) { Text("Очистить журнал") }
        }
        Text(status, style = MaterialTheme.typography.bodySmall)
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 320.dp).testTag("diagnostics-entries-list"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(entries, key = { it.id }) { entry ->
                Card(
                    Modifier.fillMaxWidth().testTag("diagnostics-entry-${entry.id}")
                ) { Column(Modifier.padding(10.dp)) {
                    Text("${entry.level} · ${entry.errorCode} · ${entry.component}", style = MaterialTheme.typography.labelLarge)
                    Text(entry.message)
                    Text("${entry.providerId ?: "—"} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.timestamp))}", style = MaterialTheme.typography.labelSmall)
                } }
            }
        }
        Text("Единый журнал Core / HODS", style = MaterialTheme.typography.titleMedium)
        Text("Событий: ${events.size}", style = MaterialTheme.typography.bodySmall)
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("diagnostics-unified-events-list"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(events, key = { it.eventId }) { event ->
                Card(Modifier.fillMaxWidth().testTag("diagnostics-unified-event-${event.eventId}")) {
                    Column(Modifier.padding(10.dp)) {
                        Text("${event.level} · ${event.category} · ${event.component}", style = MaterialTheme.typography.labelLarge)
                        Text(event.eventName, style = MaterialTheme.typography.bodyMedium)
                        Text(event.message)
                        Text("operation_id: ${event.operationId}", style = MaterialTheme.typography.labelSmall)
                        Text("${event.status} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(event.timestamp))}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    if (clearConfirm) AlertDialog(
        onDismissRequest = { clearConfirm = false },
        title = { Text("Очистить журнал?") },
        text = { Text("Все записи журнала ошибок будут удалены. Это действие нельзя отменить.") },
        confirmButton = { TextButton(onClick = { clearConfirm = false; viewModel.clearLogs() }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { clearConfirm = false }) { Text("Отмена") } }
    )
}
