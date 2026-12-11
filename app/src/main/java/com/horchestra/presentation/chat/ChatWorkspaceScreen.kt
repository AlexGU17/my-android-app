package com.horchestra.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.domain.RouteMode

@Composable
fun ChatWorkspaceScreen(viewModel: ChatWorkspaceViewModel = hiltViewModel()) {
    val conversations by viewModel.conversationList.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val selectedId by viewModel.selectedId.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val models by viewModel.availableModels.collectAsStateWithLifecycle()
    val providerId by viewModel.selectedProviderId.collectAsStateWithLifecycle()
    val modelId by viewModel.selectedModelId.collectAsStateWithLifecycle()
    val mode by viewModel.selectedMode.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf("") }
    var settingsOpen by remember { mutableStateOf(false) }
    var providerMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }

    val providers = models.map { it.providerId }.distinct()
    val providerModels = models.filter { it.providerId == providerId }

    var sidebarVisible by rememberSaveable { mutableStateOf(true) }

    if (settingsOpen) {
        AlertDialog(
            onDismissRequest = { settingsOpen = false },
            title = { Text("Параметры запроса") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column {
                        Text("Провайдер", style = MaterialTheme.typography.labelSmall)
                        OutlinedButton(onClick = { providerMenu = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(providerId ?: "Не выбран")
                        }
                        DropdownMenu(expanded = providerMenu, onDismissRequest = { providerMenu = false }) {
                            providers.forEach { id ->
                                DropdownMenuItem(text = { Text(id) }, onClick = {
                                    viewModel.selectProvider(id); providerMenu = false
                                })
                            }
                        }
                    }
                    Column {
                        Text("Модель", style = MaterialTheme.typography.labelSmall)
                        OutlinedButton(
                            onClick = { modelMenu = true }, modifier = Modifier.fillMaxWidth(),
                            enabled = providerModels.isNotEmpty()
                        ) { Text(modelId ?: "Не выбрана") }
                        DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                            providerModels.forEach { model ->
                                DropdownMenuItem(text = { Text(model.displayName) }, onClick = {
                                    viewModel.selectModel(model.modelId); modelMenu = false
                                })
                            }
                        }
                    }
                    Column {
                        Text("Режим обработки", style = MaterialTheme.typography.labelSmall)
                        OutlinedButton(onClick = { modeMenu = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(modeLabel(mode))
                        }
                        DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                            RouteMode.values().forEach { item ->
                                DropdownMenuItem(text = { Text(modeLabel(item)) }, onClick = {
                                    viewModel.selectMode(item); modeMenu = false
                                })
                            }
                        }
                    }
                    Text(
                        "В режимах с несколькими моделями выбранная модель запускается первой, остальные подключённые модели добавляются автоматически.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = { TextButton(onClick = { settingsOpen = false }) { Text("Готово") } }
        )
    }

    Row(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (sidebarVisible) {
            Card(modifier = Modifier.width(228.dp).fillMaxHeight()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Чаты", style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = { sidebarVisible = false }) { Text("Скрыть ‹") }
                    }
                    Button(
                        onClick = { viewModel.createConversation() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("+ Новый чат") }
                    if (conversations.isEmpty()) {
                        Text("Сохранённых чатов пока нет", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            items(conversations, key = { it.id }) { conversation ->
                                val title = conversation.title?.takeIf { it.isNotBlank() } ?: "Новый диалог"
                                if (conversation.id == selectedId) {
                                    Button(
                                        onClick = { viewModel.selectConversation(conversation.id) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(title, maxLines = 2) }
                                } else {
                                    OutlinedButton(
                                        onClick = { viewModel.selectConversation(conversation.id) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(title, maxLines = 2) }
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!sidebarVisible) {
                        TextButton(onClick = { sidebarVisible = true }) { Text("☰ Чаты") }
                    }
                    Text(
                        conversations.firstOrNull { it.id == selectedId }?.title
                            ?.takeIf { it.isNotBlank() } ?: "Новый чат",
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                TextButton(onClick = { settingsOpen = true }) {
                    Text("⚙", style = MaterialTheme.typography.headlineSmall)
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages, key = { it.id }) { message ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                if (message.role == "user") "Вы" else "H-Orchestra",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(message.content)
                        }
                    }
                }
                if (sending && streamingText.isNotEmpty()) {
                    item(key = "live-stream") {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    "Ответ генерируется…",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(streamingText)
                            }
                        }
                    }
                }
            }

            if (status != null) {
                Text(
                    status.orEmpty(), color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it },
                    modifier = Modifier.weight(1f), label = { Text("Сообщение") },
                    enabled = selectedId != null && !sending, minLines = 2, maxLines = 4
                )
                if (sending) {
                    TextButton(onClick = { viewModel.cancelGeneration() }) { Text("Отмена") }
                } else {
                    IconButton(
                        onClick = { viewModel.sendMessage(draft); draft = "" },
                        enabled = selectedId != null && draft.isNotBlank() && modelId != null
                    ) {
                        Text(
                            "➤", style = MaterialTheme.typography.headlineSmall,
                            color = if (selectedId != null && draft.isNotBlank() && modelId != null)
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        )
                    }
                }
            }
        }
    }
}

private fun modeLabel(mode: RouteMode): String = when (mode) {
    RouteMode.SINGLE_MODEL -> "Одна модель"
    RouteMode.DUAL_MODEL -> "Две модели"
    RouteMode.MULTI_MODEL -> "Несколько моделей"
    RouteMode.MULTI_MODEL_JUDGE -> "Несколько моделей + арбитр"
    RouteMode.EXPERT_MODE -> "Экспертный режим"
}
