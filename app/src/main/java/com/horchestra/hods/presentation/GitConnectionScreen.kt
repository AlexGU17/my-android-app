package com.horchestra.hods.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.hods.data.GitConnectionEntity
import com.horchestra.hods.git.GitPlatformType

/**
 * Первый реальный экран HODS (§13: вкладка "Разработка ПО" → "Репозитории").
 * Остальные 11 разделов из §13 (Проекты/Задачи/Агенты/...) — ещё не сделаны;
 * этот экран сейчас — единственная точка входа, без навигации между разделами
 * (см. README — это честно зафиксировано как следующий шаг, не как готовность §13).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitConnectionScreen(viewModel: GitConnectionViewModel = hiltViewModel()) {
    val connections by viewModel.connections.collectAsStateWithLifecycle()
    val testStates by viewModel.testStates.collectAsStateWithLifecycle()
    val formState by viewModel.formState.collectAsStateWithLifecycle()
    var showAddForm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Репозитории") })
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddForm = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Добавить подключение")
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (connections.isEmpty()) {
                EmptyConnectionsState(onAddClick = { showAddForm = true })
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(connections, key = { it.id }) { connection ->
                        ConnectionCard(
                            connection = connection,
                            testState = testStates[connection.id] ?: ConnectionTestState.Idle,
                            onTest = { viewModel.testConnection(connection.id) },
                            onDelete = { viewModel.deleteConnection(connection.id) }
                        )
                    }
                }
            }

            if (showAddForm) {
                ModalBottomSheet(onDismissRequest = { showAddForm = false }) {
                    AddConnectionForm(
                        state = formState,
                        onPlatformSelected = viewModel::onPlatformSelected,
                        onServerUrlChanged = viewModel::onServerUrlChanged,
                        onAccountNameChanged = viewModel::onAccountNameChanged,
                        onTokenChanged = viewModel::onTokenChanged,
                        onSubmit = { viewModel.submitNewConnection(onDone = { showAddForm = false }) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyConnectionsState(onAddClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Нет подключений", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Подключите GitHub, GitLab или Gitea, чтобы читать репозитории и готовить изменения.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAddClick) { Text("Подключить репозиторий") }
    }
}

@Composable
private fun ConnectionCard(
    connection: GitConnectionEntity,
    testState: ConnectionTestState,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(connection.providerType, style = MaterialTheme.typography.titleSmall)
                    Text(connection.serverUrl, style = MaterialTheme.typography.bodySmall)
                    connection.accountName?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                ConnectionStatusBadge(connection.connectionStatus, testState)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onTest, enabled = testState != ConnectionTestState.Testing) {
                    Text(if (testState == ConnectionTestState.Testing) "Проверяем…" else "Проверить подключение")
                }
                TextButton(onClick = onDelete) { Text("Удалить") }
            }
            if (testState is ConnectionTestState.Done && !testState.success && testState.message != null) {
                Spacer(Modifier.height(8.dp))
                Text(testState.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ConnectionStatusBadge(storedStatus: String, testState: ConnectionTestState) {
    val (label, color) = when {
        testState is ConnectionTestState.Done && testState.success -> "Подключено" to MaterialTheme.colorScheme.primary
        testState is ConnectionTestState.Done && !testState.success -> "Ошибка" to MaterialTheme.colorScheme.error
        testState == ConnectionTestState.Testing -> "Проверка…" to MaterialTheme.colorScheme.onSurfaceVariant
        storedStatus == "CONNECTED" -> "Подключено" to MaterialTheme.colorScheme.primary
        storedStatus == "ERROR" -> "Ошибка" to MaterialTheme.colorScheme.error
        else -> "Не проверено" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(label, color = color, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun AddConnectionForm(
    state: AddConnectionFormState,
    onPlatformSelected: (GitPlatformType) -> Unit,
    onServerUrlChanged: (String) -> Unit,
    onAccountNameChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onSubmit: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        Text("Новое подключение", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(16.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GitPlatformType.values().forEach { platform ->
                FilterChip(
                    selected = state.platformType == platform,
                    onClick = { onPlatformSelected(platform) },
                    label = { Text(platform.name) },
                    leadingIcon = if (state.platformType == platform) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = state.serverUrl,
            onValueChange = onServerUrlChanged,
            label = { Text("Адрес сервера") },
            placeholder = { Text(if (state.platformType == GitPlatformType.GITEA) "https://gitea.example.com/api/v1" else "") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = state.accountName,
            onValueChange = onAccountNameChanged,
            label = { Text("Имя аккаунта (необязательно)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = state.token,
            onValueChange = onTokenChanged,
            label = { Text("Токен доступа") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation()
        )

        if (state.error != null) {
            Spacer(Modifier.height(8.dp))
            Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onSubmit,
            enabled = !state.isSubmitting,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (state.isSubmitting) "Сохраняем…" else "Подключить")
        }
        Spacer(Modifier.height(16.dp)) // отступ снизу под системные жесты
    }
}
