package com.horchestra.presentation.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ProviderSetupScreen(viewModel: ProviderSetupViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()
    var removeId by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("OpenAI-compatible") }
    var endpoint by remember { mutableStateOf("https://api.openai.com") }
    var model by remember { mutableStateOf("gpt-4o-mini") }
    var apiKey by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Модели и провайдеры", style = MaterialTheme.typography.headlineMedium)
        Text("Добавь API, совместимый с OpenAI Chat Completions. Можно указать OpenAI, DeepSeek, Qwen-совместимый шлюз или локальный сервер.")
        OutlinedTextField(name, { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Название подключения") }, singleLine = true)
        OutlinedTextField(endpoint, { endpoint = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Базовый URL API") }, singleLine = true)
        OutlinedTextField(model, { model = it }, modifier = Modifier.fillMaxWidth(), label = { Text("ID модели") }, singleLine = true)
        OutlinedTextField(
            apiKey, { apiKey = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("API-ключ / токен") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true
        )
        Button(
            onClick = {
                viewModel.addOpenAiCompatible(name, endpoint, model, apiKey)
                apiKey = ""
            },
            enabled = !saving && name.isNotBlank() && endpoint.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (saving) CircularProgressIndicator() else Text("Сохранить провайдера")
        }
        Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
        if (providers.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Сохранённые подключения", style = MaterialTheme.typography.titleMedium)
            providers.forEach { item ->
                val parts = item.split("|", limit = 2)
                val id = parts.first()
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(parts.getOrElse(1) { id }, style = MaterialTheme.typography.bodyMedium)
                    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.testConnection(id) }, enabled = testing == null) {
                            Text(if (testing == id) "Проверка…" else "Проверить")
                        }
                        OutlinedButton(onClick = { removeId = id }) { Text("Удалить") }
                    }
                }
            }
        }
        Text(
            "Безопасность: ключ хранится зашифрованным Android Keystore и не записывается в таблицы Room. Для внешних API используется HTTPS; HTTP допускается только для локального сервера.",
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            "Важно: этот экран пока добавляет OpenAI-совместимый протокол. Для GigaChat OAuth и YandexGPT нужны отдельные настройки и авторизация; они будут добавлены отдельными адаптерами.",
            style = MaterialTheme.typography.bodySmall
        )
    }
    removeId?.let { id ->
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text("Удалить провайдера?") },
            text = { Text("Будут удалены конфигурация, модели и сохранённый зашифрованный ключ.") },
            confirmButton = { TextButton(onClick = { viewModel.removeProvider(id); removeId = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { removeId = null }) { Text("Отмена") } }
        )
    }
}
