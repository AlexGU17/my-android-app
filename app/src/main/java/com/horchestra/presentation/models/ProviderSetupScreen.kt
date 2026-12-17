package com.horchestra.presentation.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val providerChoices = listOf("OpenAI", "DeepSeek", "Qwen", "GigaChat", "YandexGPT", "OpenAI-compatible")

@Composable
fun ProviderSetupScreen(viewModel: ProviderSetupViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()
    val connectionChecks by viewModel.connectionChecks.collectAsStateWithLifecycle()
    val certificateStatus by viewModel.certificateStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val certificatePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
                .onSuccess { bytes -> if (bytes != null) viewModel.importGigaChatCertificate(bytes) }
        }
    }
    var removeId by remember { mutableStateOf<String?>(null) }
    var recoveryId by remember { mutableStateOf<String?>(null) }
    var recoveryKey by remember { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("DeepSeek") }

    var endpoint by rememberSaveable { mutableStateOf("https://api.deepseek.com") }
    var models by rememberSaveable { mutableStateOf("deepseek-flash") }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var folderId by rememberSaveable { mutableStateOf("") }
    var scope by rememberSaveable { mutableStateOf("GIGACHAT_API_PERS") }
    var customName by rememberSaveable { mutableStateOf("OpenAI-compatible") }

    LaunchedEffect(selected) {
        endpoint = when (selected) {
            "OpenAI" -> "https://api.openai.com"
            "DeepSeek" -> "https://api.deepseek.com"
            "Qwen" -> "https://{WorkspaceId}.ap-southeast-1.maas.aliyuncs.com"
            "GigaChat" -> "https://api.giga.chat"
            "YandexGPT" -> "https://ai.api.cloud.yandex.net"
            else -> "https://api.openai.com"
        }
        models = when (selected) {
            "OpenAI" -> "gpt-4o-mini"
            "DeepSeek" -> "deepseek-flash"
            "Qwen" -> "qwen-plus"
            "GigaChat" -> "GigaChat-2-Max"
            "YandexGPT" -> "yandexgpt/latest"
            else -> "gpt-4o-mini"
        }
        apiKey = ""
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Модели и провайдеры", style = MaterialTheme.typography.headlineMedium)
        Text("Подключения сохраняются в Room, секреты — отдельно в Android Keystore. После перезапуска приложения провайдеры восстанавливаются автоматически.")

        Text("Выбери провайдера", style = MaterialTheme.typography.titleMedium)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            providerChoices.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { choice ->
                        OutlinedButton(
                            onClick = { selected = choice },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (selected == choice) "✓ $choice" else choice)
                        }
                    }
                    if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        when (selected) {
            "OpenAI" -> {
                Text("OpenAI API: официальный Chat Completions endpoint.")
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("Базовый URL") }, singleLine = true)
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("Модели (через запятую)") })
                secretField(apiKey, { apiKey = it }, "OpenAI API Key")
                saveButton(saving, apiKey.isNotBlank() && models.isNotBlank()) {
                    viewModel.addOpenAi(apiKey, models, endpoint); apiKey = ""
                }
            }
            "DeepSeek" -> {
                Text("DeepSeek API: OpenAI-совместимый Chat Completions endpoint.")
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("Базовый URL") }, singleLine = true)
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("Модели (через запятую)") })
                secretField(apiKey, { apiKey = it }, "DeepSeek API Key")
                saveButton(saving, apiKey.isNotBlank() && models.isNotBlank()) { viewModel.addDeepSeek(apiKey, models, endpoint); apiKey = "" }
            }
            "Qwen" -> {
                Text("Qwen через Alibaba Cloud Model Studio / DashScope OpenAI-compatible API. Укажи региональный Workspace URL.")
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("Базовый URL Workspace") }, singleLine = true)
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("Модели (через запятую)") })
                secretField(apiKey, { apiKey = it }, "DashScope API Key")
                saveButton(saving, apiKey.isNotBlank() && models.isNotBlank() && !endpoint.contains("{WorkspaceId}")) {
                    viewModel.addQwen(apiKey, models, endpoint); apiKey = ""
                }
            }
            "GigaChat" -> {
                Text("OAuth2 client_credentials: введи Authorization Key из проекта GigaChat API. Приложение само получает и обновляет access token.")
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("API Base URL") }, singleLine = true)
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("Модели (через запятую)") })
                secretField(apiKey, { apiKey = it }, "Authorization Key (Base64)")
                OutlinedTextField(scope, { scope = it }, Modifier.fillMaxWidth(), label = { Text("OAuth scope: PERS / B2B / CORP") }, singleLine = true)
                Text("Допустимые значения: GIGACHAT_API_PERS, GIGACHAT_API_B2B, GIGACHAT_API_CORP. Выбери scope, соответствующий типу доступа, для которого выпущен Authorization Key.")
                Text("Вставляй именно Authorization Key из кабинета GigaChat (Base64), без Client Secret отдельно. Можно вставить значение с префиксом Basic — приложение удалит его автоматически. При HTTP 400 проверь соответствие scope и ключа.")
                saveButton(saving, apiKey.isNotBlank() && models.isNotBlank()) {
                    viewModel.addGigaChat(apiKey, models, scope, endpoint); apiKey = ""
                }
                Text("TLS: проверка сертификатов не отключается. Если системное хранилище Android не доверяет сертификату GigaChat, импортируй официальный корневой сертификат НУЦ Минцифры (.cer/.pem).")
                Text(certificateStatus, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { certificatePicker.launch(arrayOf("application/x-x509-ca-cert", "application/pkix-cert", "application/octet-stream", "application/x-pem-file", "*/*")) }) {
                        Text("Импортировать CA-сертификат")
                    }
                    OutlinedButton(onClick = { viewModel.removeGigaChatCertificate() }) { Text("Удалить CA") }
                }
            }
            "YandexGPT" -> {
                Text("Yandex Cloud Foundation Models API. Нужны API Key сервисного аккаунта и Folder ID каталога.")
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("API Base URL") }, singleLine = true)
                OutlinedTextField(folderId, { folderId = it }, Modifier.fillMaxWidth(), label = { Text("Yandex Cloud Folder ID") }, singleLine = true)
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("Модели (например yandexgpt/latest)") })
                secretField(apiKey, { apiKey = it }, "Yandex Cloud API Key")
                saveButton(saving, apiKey.isNotBlank() && folderId.isNotBlank() && models.isNotBlank()) {
                    viewModel.addYandexGpt(apiKey, folderId, models, endpoint); apiKey = ""
                }
            }
            else -> {
                Text("Для API, совместимого с OpenAI Chat Completions.")
                OutlinedTextField(customName, { customName = it }, Modifier.fillMaxWidth(), label = { Text("Название подключения") }, singleLine = true)
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("Базовый URL API") }, singleLine = true)
                OutlinedTextField(models, { models = it }, Modifier.fillMaxWidth(), label = { Text("ID модели") }, singleLine = true)
                secretField(apiKey, { apiKey = it }, "API Key / Token")
                saveButton(saving, customName.isNotBlank() && endpoint.isNotBlank() && models.isNotBlank() && apiKey.isNotBlank()) {
                    viewModel.addOpenAiCompatible(customName, endpoint, models, apiKey); apiKey = ""
                }
            }
        }

        Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
        if (providers.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Сохранённые подключения", style = MaterialTheme.typography.titleMedium)
            Text(
                "Подключения с пометкой «Требуется API-ключ» или «Ключ недоступен» не удалены. Выберите соответствующий тип провайдера выше, введите новый ключ и сохраните подключение — конфигурация и список моделей будут сохранены.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
            providers.forEach { item ->
                val parts = item.split("|", limit = 2)
                val id = parts.first()
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(parts.getOrElse(1) { id }, style = MaterialTheme.typography.bodyMedium)
                    if (parts.getOrElse(1) { "" }.contains("ключ", ignoreCase = true)) {
                        OutlinedButton(
                            onClick = { recoveryId = id; recoveryKey = "" },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Повторно ввести ключ") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val checkResult = connectionChecks[id]
                        val checkContainer = when (checkResult) {
                            true -> Color(0xFF2E7D32)
                            false -> Color(0xFFC62828)
                            null -> MaterialTheme.colorScheme.primary
                        }
                        Button(
                            onClick = { viewModel.testConnection(id) },
                            enabled = testing == null && !saving,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = checkContainer,
                                contentColor = Color.White,
                                disabledContainerColor = checkContainer.copy(alpha = 0.45f),
                                disabledContentColor = Color.White.copy(alpha = 0.8f)
                            )
                        ) {
                            Text(if (testing == id) "Проверка…" else "Проверить API")
                        }
                        OutlinedButton(onClick = { removeId = id }) { Text("Удалить") }
                    }
                }
            }
        }
        Text(
            "Проверка API отправляет короткий тестовый запрос выбранной модели. Провайдер может тарифицировать его как обычный запрос.",
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            "Ключи и OAuth Authorization Key не сохраняются в Room и не включаются в диагностические экспорты. Для внешних API используется HTTPS.",
            style = MaterialTheme.typography.bodySmall
        )
    }

    recoveryId?.let { id ->
        AlertDialog(
            onDismissRequest = { recoveryId = null; recoveryKey = "" },
            title = { Text("Восстановить подключение") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Конфигурация и модели провайдера останутся без изменений. Введите новый API-ключ или Authorization Key.")
                    OutlinedTextField(
                        value = recoveryKey,
                        onValueChange = { recoveryKey = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Новый ключ") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = recoveryKey.isNotBlank() && !saving,
                    onClick = {
                        viewModel.recoverProvider(id, recoveryKey) { success ->
                            if (success) { recoveryId = null; recoveryKey = "" }
                        }
                    }
                ) { Text("Сохранить ключ") }
            },
            dismissButton = { TextButton(onClick = { recoveryId = null; recoveryKey = "" }) { Text("Отмена") } }
        )
    }

    removeId?.let { id ->
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text("Удалить провайдера?") },
            text = { Text("Будут удалены конфигурация, модели и связанные зашифрованные секреты.") },
            confirmButton = {
                TextButton(onClick = { viewModel.removeProvider(id); removeId = null }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { removeId = null }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun secretField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value, onValueChange, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, visualTransformation = PasswordVisualTransformation(), singleLine = true
    )
}

@Composable
private fun saveButton(saving: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !saving && enabled, modifier = Modifier.fillMaxWidth()) {
        if (saving) CircularProgressIndicator() else Text("Сохранить и подключить")
    }
}
