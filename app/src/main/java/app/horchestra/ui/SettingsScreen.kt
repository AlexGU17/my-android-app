@file:OptIn(ExperimentalMaterial3Api::class)

package app.horchestra.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.horchestra.core.ProviderId
import app.horchestra.data.ProviderForm
import app.horchestra.data.ProviderUi
import app.horchestra.data.SettingsSnapshot

@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val tests by vm.tests.collectAsStateWithLifecycle()
    val certInstalled by vm.certInstalled.collectAsStateWithLifecycle()
    val certMessage by vm.certMessage.collectAsStateWithLifecycle()

    val certPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importCert(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            item { GlobalCard(settings, vm) }
            items(ProviderId.entries.toList(), key = { it.name }) { id ->
                val ui = settings.providers.getValue(id)
                ProviderCard(
                    id = id,
                    ui = ui,
                    testText = tests[id],
                    certInstalled = certInstalled,
                    certMessage = certMessage,
                    onSave = { form -> vm.saveProvider(id, form) },
                    onClearKey = { vm.clearKey(id) },
                    onTest = { vm.testProvider(id) },
                    onImportCert = { certPicker.launch(arrayOf("*/*")) },
                    onRemoveCert = vm::removeCert,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun GlobalCard(settings: SettingsSnapshot, vm: MainViewModel) {
    var russianOnly by remember(settings) { mutableStateOf(settings.russianOnly) }
    var saveHistory by remember(settings) { mutableStateOf(settings.saveHistory) }
    var arbiter by remember(settings) { mutableStateOf(settings.arbiter) }
    var timeout by remember(settings) { mutableStateOf(settings.timeoutSec.toString()) }
    var maxTokens by remember(settings) { mutableStateOf(settings.maxTokens.toString()) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Общие", style = MaterialTheme.typography.titleMedium)
            SwitchRow(
                "Только российские провайдеры",
                "GigaChat и YandexGPT. DeepSeek и Qwen не получат ни запросы, ни ответы (включая арбитраж).",
                russianOnly,
            ) { russianOnly = it }
            SwitchRow("Сохранять историю", "Только на устройстве, не попадает в резервные копии", saveHistory) { saveHistory = it }

            Text("Арбитр", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProviderId.entries.forEach { id ->
                    FilterChip(selected = arbiter == id, onClick = { arbiter = id }, label = { Text(id.title) })
                }
            }
            Text(
                "Арбитр получает запрос и все ответы моделей. Если выбранный недоступен, берётся первый доступный.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = timeout,
                onValueChange = { timeout = it.filter(Char::isDigit).take(3) },
                label = { Text("Таймаут ответа, сек (5–120)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = maxTokens,
                onValueChange = { maxTokens = it.filter(Char::isDigit).take(4) },
                label = { Text("Максимум токенов ответа (128–8192)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    vm.saveGlobal(
                        timeout.toIntOrNull() ?: settings.timeoutSec,
                        maxTokens.toIntOrNull() ?: settings.maxTokens,
                        arbiter, russianOnly, saveHistory,
                    )
                }) { Text("Сохранить") }
                OutlinedButton(onClick = vm::clearHistory) { Text("Очистить историю") }
            }
        }
    }
}

@Composable
private fun ProviderCard(
    id: ProviderId,
    ui: ProviderUi,
    testText: String?,
    certInstalled: Boolean,
    certMessage: String?,
    onSave: (ProviderForm) -> Unit,
    onClearKey: () -> Unit,
    onTest: () -> Unit,
    onImportCert: () -> Unit,
    onRemoveCert: () -> Unit,
) {
    var enabled by remember(ui) { mutableStateOf(ui.enabled) }
    var key by remember { mutableStateOf("") }
    var baseUrl by remember(ui) { mutableStateOf(ui.baseUrl) }
    var model by remember(ui) { mutableStateOf(ui.model) }
    var scope by remember(ui) { mutableStateOf(ui.scope) }
    var folder by remember(ui) { mutableStateOf(ui.folderId) }
    var noLogging by remember(ui) { mutableStateOf(ui.noLogging) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SwitchRow(
                title = id.title,
                subtitle = if (id.russian) "Российский провайдер" else "Запросы уходят на серверы за пределами РФ",
                checked = enabled,
            ) { enabled = it }

            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = {
                    Text(
                        when {
                            id == ProviderId.GIGACHAT && ui.hasKey -> "Ключ авторизации (сохранён; введите новый для замены)"
                            id == ProviderId.GIGACHAT -> "Ключ авторизации (Base64 от client_id:secret)"
                            ui.hasKey -> "API-ключ (сохранён; введите новый для замены)"
                            else -> "API-ключ"
                        }
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = model, onValueChange = { model = it },
                label = { Text("Модель") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = baseUrl, onValueChange = { baseUrl = it },
                label = { Text("Базовый URL (только https)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )

            if (id == ProviderId.GIGACHAT) {
                OutlinedTextField(
                    value = scope, onValueChange = { scope = it },
                    label = { Text("Scope (GIGACHAT_API_PERS / _B2B / _CORP)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (certInstalled) "Сертификат НУЦ Минцифры импортирован"
                    else "Для GigaChat нужен корневой сертификат НУЦ Минцифры: без него TLS-проверка не пройдёт",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (certInstalled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onImportCert) { Text("Импорт сертификата") }
                    if (certInstalled) TextButton(onClick = onRemoveCert) { Text("Удалить") }
                }
                if (certMessage != null) Text(certMessage, style = MaterialTheme.typography.bodySmall)
            }

            if (id == ProviderId.YANDEX) {
                OutlinedTextField(
                    value = folder, onValueChange = { folder = it },
                    label = { Text("ID каталога Yandex Cloud") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow("Не логировать запросы у Yandex", "Заголовок x-data-logging-enabled: false", noLogging) { noLogging = it }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    onSave(ProviderForm(enabled, key, baseUrl, model, scope, folder, noLogging))
                    key = ""
                }) { Text("Сохранить") }
                OutlinedButton(onClick = onTest, enabled = ui.ready) { Text("Проверить") }
                if (ui.hasKey) TextButton(onClick = onClearKey) { Text("Удалить ключ") }
            }
            if (testText != null) Text(testText, style = MaterialTheme.typography.bodySmall)
        }
    }
}
