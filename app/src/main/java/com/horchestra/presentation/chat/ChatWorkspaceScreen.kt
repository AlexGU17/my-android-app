package com.horchestra.presentation.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.data.ChatAttachmentEntity
import com.horchestra.data.ChatProjectEntity
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.domain.RouteMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatWorkspaceScreen(
    viewModel: ChatWorkspaceViewModel = hiltViewModel(),
    showSidebarControls: Boolean = true,
    onOpenMenu: () -> Unit = {}
) {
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
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val hodsProjects by viewModel.hodsProjects.collectAsStateWithLifecycle()
    val hasCoreOperationContext by viewModel.hasCoreOperationContext.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val attachments by viewModel.attachments.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var draft by remember { mutableStateOf("") }
    var settingsOpen by remember { mutableStateOf(false) }
    var globalSearchOpen by remember { mutableStateOf(false) }
    var globalSearchQuery by rememberSaveable { mutableStateOf("") }
    var providerMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var sidebarVisible by rememberSaveable { mutableStateOf(showSidebarControls) }
    var sidebarSection by rememberSaveable { mutableStateOf("Чаты") }
    var projectFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var editMessageTarget by remember { mutableStateOf<ConversationMessageEntity?>(null) }
    var editMessageDraft by remember { mutableStateOf("") }
    var createProjectOpen by remember { mutableStateOf(false) }
    var projectDraft by remember { mutableStateOf("") }
    var projectRenameTarget by remember { mutableStateOf<ChatProjectEntity?>(null) }
    var projectRenameDraft by remember { mutableStateOf("") }
    var projectDeleteTarget by remember { mutableStateOf<ChatProjectEntity?>(null) }
    var projectMenuTarget by remember { mutableStateOf<String?>(null) }
    var previewFile by remember { mutableStateOf<ChatAttachmentEntity?>(null) }
    var deleteAttachmentTarget by remember { mutableStateOf<ChatAttachmentEntity?>(null) }
    var exportMenuOpen by remember { mutableStateOf(false) }
    var handoffDialogOpen by remember { mutableStateOf(false) }
    var handoffProjectMenuOpen by remember { mutableStateOf(false) }
    var handoffProjectId by remember { mutableStateOf<String?>(null) }
    var handoffTitle by remember { mutableStateOf("") }
    var handoffDescription by remember { mutableStateOf("") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        uris: List<Uri> -> if (uris.isNotEmpty()) viewModel.importAttachments(uris)
    }
    val providers = models.map { it.providerId }.distinct()
    val providerModels = models.filter { it.providerId == providerId }

    if (globalSearchOpen) AlertDialog(
        onDismissRequest = { globalSearchOpen = false },
        title = { Text("Поиск по всем чатам и файлам") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(globalSearchQuery, { globalSearchQuery = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Что найти") }, singleLine = true)
                TextButton(onClick = { viewModel.searchAllContent(globalSearchQuery) }) { Text("Найти") }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(searchResults) { result ->
                        TextButton(onClick = { if (result.conversationId.isNotBlank()) viewModel.selectConversation(result.conversationId); globalSearchOpen = false }) {
                            Column { Text(result.sourceTitle); Text(result.excerpt, maxLines = 3, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { globalSearchOpen = false }) { Text("Закрыть") } }
    )

    if (handoffDialogOpen) AlertDialog(
        onDismissRequest = { handoffDialogOpen = false },
        title = { Text("Передать задачу в HODS") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Задача будет связана с исходной операцией Core. Введите отдельное безопасное описание для HODS.")
                Box {
                    OutlinedButton(
                        onClick = { handoffProjectMenuOpen = true },
                        enabled = hodsProjects.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(hodsProjects.firstOrNull { it.id == handoffProjectId }?.name
                            ?: if (hodsProjects.isEmpty()) "Сначала создайте проект HODS" else "Выберите проект HODS")
                    }
                    DropdownMenu(
                        expanded = handoffProjectMenuOpen,
                        onDismissRequest = { handoffProjectMenuOpen = false }
                    ) {
                        hodsProjects.forEach { project ->
                            DropdownMenuItem(
                                text = { Text(project.name) },
                                onClick = { handoffProjectId = project.id; handoffProjectMenuOpen = false }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = handoffTitle,
                    onValueChange = { handoffTitle = it },
                    label = { Text("Название задачи") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = handoffDescription,
                    onValueChange = { handoffDescription = it },
                    label = { Text("Безопасное описание задачи") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = handoffProjectId != null && handoffTitle.isNotBlank() && handoffDescription.isNotBlank(),
                onClick = {
                    val projectId = handoffProjectId ?: return@TextButton
                    viewModel.createHodsTaskFromLastOperation(
                        projectId = projectId,
                        title = handoffTitle,
                        safeDescription = handoffDescription
                    ) {
                        handoffDialogOpen = false
                        handoffProjectId = null
                        handoffTitle = ""
                        handoffDescription = ""
                    }
                }
            ) { Text("Создать задачу") }
        },
        dismissButton = { TextButton(onClick = { handoffDialogOpen = false }) { Text("Отмена") } }
    )

    if (settingsOpen) AlertDialog(
        onDismissRequest = { settingsOpen = false }, title = { Text("Параметры запроса") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Провайдер")
                ExposedDropdownMenuBox(
                    expanded = providerMenu,
                    onExpandedChange = { expanded -> providerMenu = expanded; viewModel.recordSettingsEvent("provider_menu", if (expanded) "Открыт список провайдеров" else "Закрыт список провайдеров") }
                ) {
                    OutlinedTextField(
                        value = providerId ?: if (providers.isEmpty()) "Нет подключённых провайдеров" else "Не выбран",
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                        enabled = providers.isNotEmpty(),
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerMenu) }
                    )
                    ExposedDropdownMenu(expanded = providerMenu, onDismissRequest = { providerMenu = false }) {
                        providers.forEach { id ->
                            DropdownMenuItem(text = { Text(id) }, onClick = {
                                viewModel.selectProvider(id); providerMenu = false
                            })
                        }
                    }
                }
                Text("Модель")
                ExposedDropdownMenuBox(
                    expanded = modelMenu,
                    onExpandedChange = { expanded -> modelMenu = expanded; viewModel.recordSettingsEvent("model_menu", if (expanded) "Открыт список моделей" else "Закрыт список моделей") }
                ) {
                    OutlinedTextField(
                        value = modelId ?: if (providerModels.isEmpty()) "Нет доступных моделей" else "Не выбрана",
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                        enabled = providerModels.isNotEmpty(),
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelMenu) }
                    )
                    ExposedDropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        providerModels.forEach { model ->
                            DropdownMenuItem(text = { Text(model.displayName) }, onClick = {
                                viewModel.selectModel(model.modelId); modelMenu = false
                            })
                        }
                    }
                }
                Text("Режим обработки")
                ExposedDropdownMenuBox(
                    expanded = modeMenu,
                    onExpandedChange = { expanded -> modeMenu = expanded; viewModel.recordSettingsEvent("route_mode_menu", if (expanded) "Открыт список режимов обработки" else "Закрыт список режимов обработки") }
                ) {
                    OutlinedTextField(
                        value = modeLabel(mode), onValueChange = {}, readOnly = true,
                        modifier = Modifier.menuAnchor().fillMaxWidth(), singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modeMenu) }
                    )
                    ExposedDropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                        RouteMode.values().forEach { item ->
                            DropdownMenuItem(text = { Text(modeLabel(item)) }, onClick = {
                                viewModel.selectMode(item); modeMenu = false
                            })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { viewModel.recordSettingsEvent("settings_closed", "Закрыто окно параметров запроса"); settingsOpen = false }) { Text("Готово") } }
    )

    renameTarget?.let { target -> AlertDialog(
        onDismissRequest = { renameTarget = null }, title = { Text("Переименовать чат") },
        text = { OutlinedTextField(renameDraft, { renameDraft = it }, label = { Text("Название") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { viewModel.renameConversation(target.id, renameDraft); renameTarget = null }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Отмена") } }
    ) }
    editMessageTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { editMessageTarget = null },
            title = { Text("Редактировать сообщение") },
            text = {
                OutlinedTextField(
                    value = editMessageDraft,
                    onValueChange = { editMessageDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 8,
                    label = { Text("Текст сообщения") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = editMessageDraft.isNotBlank() && editMessageDraft.trim() != target.content,
                    onClick = {
                        viewModel.editUserMessage(target.id, editMessageDraft)
                        editMessageTarget = null
                    }
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { editMessageTarget = null }) { Text("Отмена") } }
        )
    }
    deleteTarget?.let { target -> AlertDialog(
        onDismissRequest = { deleteTarget = null }, title = { Text("Удалить чат?") },
        text = { Text("Диалог и его сообщения будут удалены. Файлы в библиотеке сохранятся.") },
        confirmButton = { TextButton(onClick = { viewModel.deleteConversation(target.id); deleteTarget = null }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Отмена") } }
    ) }
    if (createProjectOpen) AlertDialog(
        onDismissRequest = { createProjectOpen = false }, title = { Text("Новая группа проектов") },
        text = { OutlinedTextField(projectDraft, { projectDraft = it }, label = { Text("Название группы") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { viewModel.createProject(projectDraft); projectDraft = ""; createProjectOpen = false }) { Text("Создать") } },
        dismissButton = { TextButton(onClick = { createProjectOpen = false }) { Text("Отмена") } }
    )

    projectRenameTarget?.let { project ->
        AlertDialog(
            onDismissRequest = { projectRenameTarget = null },
            title = { Text("Переименовать проект") },
            text = {
                OutlinedTextField(
                    value = projectRenameDraft,
                    onValueChange = { projectRenameDraft = it },
                    modifier = Modifier.testTag("project-rename-field"),
                    label = { Text("Название проекта") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = projectRenameDraft.isNotBlank() && projectRenameDraft.trim() != project.name,
                    onClick = {
                        viewModel.renameProject(project.id, projectRenameDraft) { success ->
                            if (success) projectRenameTarget = null
                        }
                    }
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { projectRenameTarget = null }) { Text("Отмена") } }
        )
    }

    projectDeleteTarget?.let { project ->
        AlertDialog(
            onDismissRequest = { projectDeleteTarget = null },
            title = { Text("Удалить проект?") },
            text = {
                Text("Проект «${project.name}» будет удалён. Чаты останутся в общем списке и не будут удалены.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteProject(project.id) { success ->
                        if (success) {
                            if (projectFilter == project.id) projectFilter = null
                            projectDeleteTarget = null
                        }
                    }
                }) { Text("Удалить проект") }
            },
            dismissButton = { TextButton(onClick = { projectDeleteTarget = null }) { Text("Отмена") } }
        )
    }
    deleteAttachmentTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { deleteAttachmentTarget = null },
            title = { Text("Удалить вложение?") },
            text = { Text("Файл «${file.displayName}» будет удалён из этого чата и из библиотеки. Это действие нельзя отменить.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteAttachmentFromSelectedChat(file)
                    deleteAttachmentTarget = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { deleteAttachmentTarget = null }) { Text("Отмена") } }
        )
    }
    previewFile?.let { file -> AlertDialog(
        onDismissRequest = { previewFile = null }, title = { Text(file.displayName) },
        text = { Column {
            Text(if (file.extractedText.isNullOrBlank()) "Текст не распознан. Возможно, файл содержит рукописный текст, слишком низкое качество изображения или повреждённую страницу." else "Извлечённый текст:")
            Text(file.extractedText?.take(10000) ?: "Нет извлечённого текста")
        } },
        confirmButton = {
            Row {
                TextButton(onClick = { file.extractedText?.let { clipboard.setText(AnnotatedString(it)) } }) {
                    Text("Копировать")
                }
                TextButton(onClick = { file.extractedText?.let { draft = (draft + "\n" + it).trim() }; previewFile = null }) {
                    Text("Вставить в запрос")
                }
            }
        },
        dismissButton = { TextButton(onClick = { previewFile = null }) { Text("Закрыть") } }
    ) }

    Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sidebarVisible && showSidebarControls) Card(Modifier.width(250.dp).fillMaxHeight()) {
            Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Рабочее пространство", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { sidebarVisible = false }) { Text("Скрыть ‹") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    listOf("Чаты", "Проекты", "Библиотека").forEach { section ->
                        TextButton(onClick = { sidebarSection = section }, modifier = Modifier.testTag("workspace-section-$section")) { Text(if (sidebarSection == section) "● $section" else section) }
                    }
                }
                when (sidebarSection) {
                    "Чаты" -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { projectFilter = null }) { Text("Все чаты") }
                            TextButton(onClick = { viewModel.createConversation() }) { Text("+ Новый") }
                        }
                        projectFilter?.let { id -> Text("Проект: ${projects.firstOrNull { it.id == id }?.name ?: "неизвестен"}") }
                        val visible = conversations.filter { projectFilter == null || it.projectId == projectFilter }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(visible, key = { it.id }) { chat ->
                                ChatListItem(chat, selectedId == chat.id, projects,
                                    { viewModel.selectConversation(chat.id) },
                                    { renameTarget = chat; renameDraft = chat.title.orEmpty() },
                                    { deleteTarget = chat }, { viewModel.togglePinned(chat) },
                                    { viewModel.moveToProject(chat.id, it) })
                            }
                        }
                    }
                    "Проекты" -> {
                        Button(onClick = { createProjectOpen = true }, modifier = Modifier.fillMaxWidth()) { Text("+ Новая группа проектов") }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                            items(projects, key = { it.id }) { project ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { projectFilter = project.id; sidebarSection = "Чаты" },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(project.name)
                                            Text("${conversations.count { it.projectId == project.id }} чатов", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    Box {
                                        TextButton(onClick = { projectMenuTarget = project.id }, modifier = Modifier.testTag("project-menu-${project.id}")) { Text("⋮") }
                                        DropdownMenu(
                                            expanded = projectMenuTarget == project.id,
                                            onDismissRequest = { projectMenuTarget = null }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Переименовать") },
                                                onClick = {
                                                    projectRenameDraft = project.name
                                                    projectRenameTarget = project
                                                    projectMenuTarget = null
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Удалить проект") },
                                                onClick = {
                                                    projectDeleteTarget = project
                                                    projectMenuTarget = null
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Text("Все файлы, добавленные в чаты", style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                            items(library, key = { it.id }) { file ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { previewFile = file }, modifier = Modifier.weight(1f)) {
                                        Column { Text(file.displayName, maxLines = 2); Text("${file.sizeBytes / 1024} КБ", style = MaterialTheme.typography.labelSmall) }
                                    }
                                    TextButton(onClick = { viewModel.deleteAttachment(file) }) { Text("×") }
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onOpenMenu, modifier = Modifier.testTag("main-menu-button")) { Text("☰") }
                    Text(
                        conversations.firstOrNull { it.id == selectedId }?.title?.takeIf(String::isNotBlank) ?: "Новый чат",
                        modifier = Modifier.testTag("selected-chat-title"),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { handoffDialogOpen = true }, enabled = hasCoreOperationContext) { Text("В HODS") }
                    TextButton(onClick = { globalSearchOpen = true }) { Text("Поиск") }
                    TextButton(onClick = { exportMenuOpen = true }, enabled = selectedId != null) { Text("Экспорт") }
                    DropdownMenu(exportMenuOpen, { exportMenuOpen = false }) {
                        listOf("TXT", "DOCX", "XLSX", "PDF").forEach { format ->
                            DropdownMenuItem(text = { Text(format) }, onClick = {
                                viewModel.exportCurrentConversation(format); exportMenuOpen = false
                            })
                        }
                    }
                    TextButton(onClick = { viewModel.recordSettingsEvent("settings_opened", "Открыто окно параметров запроса"); settingsOpen = true }) { Text("⚙", style = MaterialTheme.typography.headlineSmall) }
                }
            }
            if (attachments.isNotEmpty()) {
                LazyColumn(Modifier.fillMaxWidth().height(62.dp)) {
                    items(attachments, key = { it.id }) { file ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { previewFile = file }, modifier = Modifier.weight(1f)) { Text("📎 ${file.displayName}", maxLines = 1) }
                            Text(if (file.extractedText.isNullOrBlank()) "Нет текста" else "Текст готов", style = MaterialTheme.typography.labelSmall)
                            TextButton(
                                onClick = { deleteAttachmentTarget = file },
                                modifier = Modifier.testTag("delete-chat-attachment-${file.id}")
                            ) { Text("×") }
                        }
                    }
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(messages, key = { it.id }) { message ->
                    val user = message.role == "user"
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor =
                        if (user) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (user) "Вы" else "H-Orchestra", style = MaterialTheme.typography.labelMedium,
                                color = if (user) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(4.dp))
                            SelectionContainer { Text(message.content) }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                if (user) {
                                    TextButton(onClick = {
                                        editMessageTarget = message
                                        editMessageDraft = message.content
                                    }) { Text("Редактировать") }
                                }
                                TextButton(onClick = { clipboard.setText(AnnotatedString(message.content)) }) {
                                    Text("Копировать")
                                }
                            }
                        }
                    }
                }
                if (sending && streamingText.isNotEmpty()) item(key = "live-stream") {
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(12.dp)) { Text("Ответ генерируется…"); Text(streamingText) }
                    }
                }
            }
            status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                IconButton(onClick = { filePicker.launch(arrayOf(
                    "application/pdf",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "text/*", "image/bmp", "image/jpeg", "image/png"
                )) }, enabled = selectedId != null && !sending) { Text("📎") }
                OutlinedTextField(draft, { draft = it }, Modifier.weight(1f), label = { Text("Сообщение") },
                    enabled = selectedId != null && !sending, minLines = 2, maxLines = 4)
                if (sending) TextButton(onClick = { viewModel.cancelGeneration() }) { Text("Отмена") }
                else IconButton(onClick = { viewModel.sendMessage(draft); draft = "" },
                    enabled = selectedId != null && draft.isNotBlank() && modelId != null) { Text("➤", style = MaterialTheme.typography.headlineSmall) }
            }
        }
    }
}

@Composable
private fun ChatListItem(
    conversation: ConversationEntity, selected: Boolean, projects: List<ChatProjectEntity>,
    onSelect: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit,
    onPin: () -> Unit, onMove: (String?) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    var projectMenuOpen by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (selected) Button(onClick = onSelect, modifier = Modifier.weight(1f)) {
                Text((if (conversation.isPinned) "📌 " else "") + (conversation.title?.takeIf(String::isNotBlank) ?: "Новый диалог"), maxLines = 2)
            } else OutlinedButton(onClick = onSelect, modifier = Modifier.weight(1f)) {
                Text((if (conversation.isPinned) "📌 " else "") + (conversation.title?.takeIf(String::isNotBlank) ?: "Новый диалог"), maxLines = 2)
            }
            TextButton(onClick = { menuOpen = true }) { Text("⋮") }
            DropdownMenu(menuOpen, { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Переименовать") }, onClick = { menuOpen = false; onRename() })
                DropdownMenuItem(text = { Text(if (conversation.isPinned) "Открепить" else "Закрепить") }, onClick = { menuOpen = false; onPin() })
                DropdownMenuItem(text = { Text("Добавить в проект ▸") }, onClick = { projectMenuOpen = true })
                DropdownMenuItem(text = { Text("Удалить") }, onClick = { menuOpen = false; onDelete() })
            }
            DropdownMenu(projectMenuOpen, { projectMenuOpen = false; menuOpen = false }) {
                projects.forEach { project -> DropdownMenuItem(text = { Text(project.name) }, onClick = { onMove(project.id); projectMenuOpen = false; menuOpen = false }) }
                DropdownMenuItem(text = { Text("Убрать из проекта") }, onClick = { onMove(null); projectMenuOpen = false; menuOpen = false })
            }
        }
        conversation.projectId?.let { id -> Text(projects.firstOrNull { it.id == id }?.name.orEmpty(),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary) }
    }
}

private fun modeLabel(mode: RouteMode): String = when (mode) {
    RouteMode.SINGLE_MODEL -> "Одна модель"
    RouteMode.DUAL_MODEL -> "Две модели"
    RouteMode.MULTI_MODEL -> "Несколько моделей"
    RouteMode.MULTI_MODEL_JUDGE -> "Несколько моделей + арбитр"
    RouteMode.EXPERT_MODE -> "Экспертный режим"
}
