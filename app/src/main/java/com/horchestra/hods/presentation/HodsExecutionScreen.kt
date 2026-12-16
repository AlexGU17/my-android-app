package com.horchestra.hods.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.hods.data.DevelopmentAgentEntity
import com.horchestra.hods.data.DevelopmentProjectEntity
import com.horchestra.hods.data.DevelopmentTaskEntity

@Composable
fun HodsExecutionScreen(viewModel: HodsExecutionViewModel = hiltViewModel()) {
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val projectId by viewModel.selectedProjectId.collectAsStateWithLifecycle()
    val taskId by viewModel.selectedTaskId.collectAsStateWithLifecycle()
    val agentId by viewModel.selectedAgentId.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val project = projects.firstOrNull { it.id == projectId }
    val task = tasks.firstOrNull { it.id == taskId }
    val agent = agents.firstOrNull { it.id == agentId }
    var showCreateProject by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Исполнение HODS", style = MaterialTheme.typography.titleLarge)
        Text("Все запуски проходят через execution policy, обязательный аудит и единый operation_id.")
        Button(onClick = { showCreateProject = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Создать HODS-проект")
        }
        HodsDropdown(
            label = "Проект",
            value = project?.name ?: "Выберите проект",
            options = projects,
            labelOf = { it.name },
            onSelect = viewModel::selectProject
        )
        HodsDropdown(
            label = "Задача",
            value = task?.title ?: "Выберите задачу",
            options = tasks,
            labelOf = { it.title },
            onSelect = viewModel::selectTask
        )
        HodsDropdown(
            label = "Агент",
            value = agent?.runtimeId ?: "Выберите агента",
            options = agents,
            labelOf = { "${it.runtimeId} · ${it.status}" },
            onSelect = viewModel::selectAgent
        )
        if (task != null && agent != null && task.assignedAgentId != agent.id) {
            Button(
                onClick = viewModel::assignAgent,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Назначить агента выбранной задаче") }
        }
        HodsDropdown(
            label = "Действие",
            value = actionLabel(state.action),
            options = ACTION_OPTIONS,
            labelOf = { actionLabel(it) },
            onSelect = viewModel::selectAction
        )
        if (state.action == "CODE_CHANGE" || state.action == "TEST") {
            OutlinedTextField(
                value = state.parametersJson,
                onValueChange = viewModel::changeParameters,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (state.action == "CODE_CHANGE") "JSON изменений файлов" else "JSON параметров теста") },
                placeholder = {
                    Text(
                        if (state.action == "CODE_CHANGE")
                            """{"edits":[{"path":"src/File.kt","content":"новое содержимое"}]}"""
                        else """{"build_execution_id":"UUID сборки"}"""
                    )
                },
                minLines = 4
            )
        }
        Button(
            onClick = viewModel::requestRun,
            enabled = !state.running && task != null && agent != null &&
                task.assignedAgentId == agent.id,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.running) CircularProgressIndicator()
            else Text(if (state.action == "CODE_CHANGE") "Запросить подтверждение изменения" else "Запустить")
        }
        state.message?.let {
            Card(Modifier.fillMaxWidth()) {
                Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.primary)
            }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (task != null) {
            Text("operation_id: ${task.operationId ?: "не задан"}", style = MaterialTheme.typography.bodySmall)
            Text("Статус задачи: ${task.status}", style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showCreateProject) {
        CreateHodsProjectDialog(
            onDismiss = { showCreateProject = false },
            onCreate = { name, permissions ->
                viewModel.createProject(name, permissions)
                showCreateProject = false
            }
        )
    }

    if (state.confirmationRequired) {
        AlertDialog(
            onDismissRequest = viewModel::dismissConfirmation,
            title = { Text("Подтверждение изменения кода") },
            text = { Text("Разрешить агенту изменить файлы выбранного проекта? Решение будет записано в журнал аудита до отправки задания.") },
            confirmButton = {
                TextButton(onClick = viewModel::confirmCodeChange) { Text("Подтвердить и выполнить") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissConfirmation) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun <T> HodsDropdown(
    label: String,
    value: String,
    options: List<T>,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            modifier = Modifier.fillMaxWidth().clickable { expanded = true },
            label = { Text(label) }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(labelOf(option)) },
                    onClick = { onSelect(option); expanded = false }
                )
            }
        }
    }
}


@Composable
private fun CreateHodsProjectDialog(
    onDismiss: () -> Unit,
    onCreate: (String, Set<String>) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var read by rememberSaveable { mutableStateOf(true) }
    var edit by rememberSaveable { mutableStateOf(false) }
    var build by rememberSaveable { mutableStateOf(true) }
    var test by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый HODS-проект") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название проекта") })
                Text("Разрешения проекта", style = MaterialTheme.typography.titleSmall)
                PermissionRow("Просмотр рабочей области", read) { read = it }
                PermissionRow("Изменение кода (с подтверждением)", edit) { edit = it }
                PermissionRow("Сборка", build) { build = it }
                PermissionRow("Тестирование", test) { test = it }
                Text(
                    "Каталог проекта на Astra Linux нужно создать отдельно: /var/lib/hods-agent/workspaces/<project-id>.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val actions = buildSet {
                        if (read) add("WORKSPACE_INSPECT")
                        if (edit) add("CODE_CHANGE")
                        if (build) add("BUILD")
                        if (test) add("TEST")
                    }
                    onCreate(name, actions)
                },
                enabled = name.isNotBlank() && (read || edit || build || test)
            ) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
private fun PermissionRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private val ACTION_OPTIONS = listOf("WORKSPACE_INSPECT", "CODE_CHANGE", "BUILD", "TEST")
private fun actionLabel(action: String) = when (action) {
    "WORKSPACE_INSPECT" -> "Просмотр рабочей области"
    "CODE_CHANGE" -> "Изменение кода"
    "BUILD" -> "Сборка"
    "TEST" -> "Тестирование"
    else -> action
}
