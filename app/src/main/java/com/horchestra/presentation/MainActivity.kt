package com.horchestra.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.testTag
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.BuildConfig
import com.horchestra.data.ChatAttachmentEntity
import com.horchestra.data.ChatProjectEntity
import com.horchestra.data.ConversationEntity
import com.horchestra.hods.presentation.DevelopmentWorkspace
import com.horchestra.presentation.chat.ChatWorkspaceScreen
import com.horchestra.presentation.chat.ChatWorkspaceViewModel
import com.horchestra.presentation.diagnostics.DiagnosticsScreen
import com.horchestra.presentation.embedding.EmbeddingModelSetupScreen
import com.horchestra.presentation.models.ProviderSetupScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

private enum class MainDestination(val label: String) {
    CHATS("Чаты"), LIBRARY("Библиотека"), SETTINGS("Настройки"), PROJECTS("Проекты"),
    MODELS("Модели и провайдеры"), EMBEDDINGS("Локальные эмбеддинги"), DEVELOPMENT("Разработка"), DIAGNOSTICS("Диагностика")
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { HOrchestraApp() } } }
    }
}

@Composable
private fun HOrchestraApp() {
    val chatViewModel: ChatWorkspaceViewModel = hiltViewModel()
    val conversations by chatViewModel.conversationList.collectAsStateWithLifecycle()
    val selectedConversationId by chatViewModel.selectedId.collectAsStateWithLifecycle()
    val projects by chatViewModel.projects.collectAsStateWithLifecycle()
    val library by chatViewModel.library.collectAsStateWithLifecycle()
    var destination by rememberSaveable { mutableStateOf(MainDestination.CHATS) }
    var selectedLibraryFile by remember { mutableStateOf<ChatAttachmentEntity?>(null) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()

    // Execute each transition directly against the single source of truth.
    // ModalNavigationDrawer handles back/scrim gestures on the same DrawerState.
    // Avoid mirroring targetValue into a second mutable flag: competing effects
    // could cancel or reverse a close requested by a navigation/chat callback.
    val openDrawer: () -> Unit = {
        drawerScope.launch { drawerState.open() }
    }
    val closeDrawer: () -> Unit = {
        drawerScope.launch { drawerState.close() }
    }
    var aboutOpen by rememberSaveable { mutableStateOf(false) }

    ModalNavigationDrawer(
        modifier = Modifier.fillMaxSize().testTag(
            if (drawerState.currentValue == DrawerValue.Closed &&
                drawerState.targetValue == DrawerValue.Closed
            ) "main-drawer-closed" else "main-drawer-open"
        ),
        drawerState = drawerState,
        gesturesEnabled = true,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.48f),
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.fillMaxHeight().widthIn(max = 330.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                HOrchestraDrawer(
                    destination = destination,
                    conversations = conversations,
                    selectedConversationId = selectedConversationId,
                    onNavigate = { target ->
                        chatViewModel.recordUiEvent("navigation", "Переход в раздел: " + target.label)
                        destination = target
                        closeDrawer()
                    },
                    onSelectChat = { chat ->
                        // Record the selection before waiting for the drawer animation.
                        // The event must not depend on UI transition timing; the chat
                        // workspace can safely update behind the modal drawer.
                        drawerScope.launch {
                            try {
                                // Do not expose Diagnostics navigation until the selection
                                // event has been committed to Room.
                                chatViewModel.selectConversationAndAwait(chat.id)
                            } finally {
                                drawerState.close()
                                destination = MainDestination.CHATS
                            }
                        }
                    },
                    onNewChat = {
                        chatViewModel.createConversation()
                        destination = MainDestination.CHATS
                        closeDrawer()
                    },
                    onAbout = { aboutOpen = true }
                )
            }
        }
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                if (destination == MainDestination.CHATS) {
                    ChatWorkspaceScreen(
                        viewModel = chatViewModel,
                        showSidebarControls = false,
                        onOpenMenu = { openDrawer(); chatViewModel.recordUiEvent("menu_opened", "Открыто главное меню") }
                    )
                } else {
                    DrawerPage(destination.label, onOpenMenu = openDrawer) {
                        when (destination) {
                            MainDestination.LIBRARY -> LibraryWorkspace(library) { selectedLibraryFile = it }
                            MainDestination.PROJECTS -> ProjectsWorkspace(projects, conversations, chatViewModel)
                            MainDestination.MODELS -> ProviderSetupScreen()
                            MainDestination.EMBEDDINGS -> EmbeddingModelSetupScreen()
                            MainDestination.DEVELOPMENT -> DevelopmentWorkspace()
                            MainDestination.DIAGNOSTICS -> DiagnosticsScreen()
                            MainDestination.SETTINGS -> SettingsWorkspace()
                            MainDestination.CHATS -> Unit
                        }
                    }
                }
            }
        }
    }

    if (aboutOpen) {
        AlertDialog(
            onDismissRequest = { aboutOpen = false },
            title = { Text("О программе") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("H-Orchestra")
                    Text(
                        "Версия ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        modifier = Modifier.testTag("about-version")
                    )
                }
            },
            confirmButton = { TextButton(onClick = { aboutOpen = false }) { Text("Закрыть") } }
        )
    }

    selectedLibraryFile?.let { file ->
        AlertDialog(
            onDismissRequest = { selectedLibraryFile = null },
            title = { Text(file.displayName) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(file.extractedText?.takeIf(String::isNotBlank) ?: "Текст не извлечён.")
                }
            },
            confirmButton = { TextButton(onClick = { selectedLibraryFile = null }) { Text("Закрыть") } }
        )
    }
}

@Composable
private fun DrawerPage(title: String, onOpenMenu: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onOpenMenu, modifier = Modifier.testTag("main-menu-button")) { Text("☰", style = MaterialTheme.typography.titleLarge) }
            Text(title, modifier = Modifier.testTag("drawer-page-title"), style = MaterialTheme.typography.titleLarge)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
private fun HOrchestraDrawer(
    destination: MainDestination,
    conversations: List<ConversationEntity>,
    selectedConversationId: String?,
    onNavigate: (MainDestination) -> Unit,
    onSelectChat: (ConversationEntity) -> Unit,
    onNewChat: () -> Unit,
    onAbout: () -> Unit
) {
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = conversations.filter {
        query.isBlank() || (it.title ?: "Новый диалог").contains(query, ignoreCase = true)
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("H-Orchestra", style = MaterialTheme.typography.headlineSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onAbout, modifier = Modifier.size(40.dp).testTag("drawer-help-button")) {
                    Text("?", style = MaterialTheme.typography.titleLarge)
                }
                IconButton(onClick = { searchOpen = !searchOpen; query = "" }) {
                    Text(if (searchOpen) "×" else "⌕", style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
        if (searchOpen) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                singleLine = true, placeholder = { Text("Поиск по чатам") }
            )
        }

        // Keep navigation and chat content in one bounded scroll region.
        // The footer actions remain pinned and visible on short screens.
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            DrawerDestinationItem("▤", "Библиотека", destination == MainDestination.LIBRARY) { onNavigate(MainDestination.LIBRARY) }
            DrawerDestinationItem("⚙", "Настройки", destination == MainDestination.SETTINGS) { onNavigate(MainDestination.SETTINGS) }
            DrawerDestinationItem("▱", "Проекты", destination == MainDestination.PROJECTS) { onNavigate(MainDestination.PROJECTS) }
            DrawerDestinationItem("⌘", "Модели и провайдеры", destination == MainDestination.MODELS) { onNavigate(MainDestination.MODELS) }
            DrawerDestinationItem("◉", "Локальные эмбеддинги", destination == MainDestination.EMBEDDINGS) { onNavigate(MainDestination.EMBEDDINGS) }
            DrawerDestinationItem("▣", "Разработка", destination == MainDestination.DEVELOPMENT) { onNavigate(MainDestination.DEVELOPMENT) }
            DrawerDestinationItem("◷", "Диагностика", destination == MainDestination.DIAGNOSTICS) { onNavigate(MainDestination.DIAGNOSTICS) }

            Spacer(Modifier.height(6.dp))
            Text("Закреплённые", style = MaterialTheme.typography.titleMedium)
            val pinned = filtered.filter { it.isPinned }
            if (pinned.isEmpty()) {
                Text("Закреплённых чатов пока нет", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                pinned.forEach { chat -> DrawerChatRow(chat, onClick = { onSelectChat(chat) }, emphasized = true, selected = chat.id == selectedConversationId) }
            }

            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Чаты", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Text("${filtered.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            filtered.forEach { chat -> DrawerChatRow(chat, onClick = { onSelectChat(chat) }, selected = chat.id == selectedConversationId) }
            if (filtered.isEmpty()) {
                Text(if (conversations.isEmpty()) "Пока нет чатов. Создайте новый чат." else "Чаты по запросу не найдены.", modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onNewChat, modifier = Modifier.weight(1f).height(54.dp).testTag("drawer-new-chat-button"),
                shape = CircleShape, contentPadding = PaddingValues(horizontal = 18.dp)
            ) {
                Text("✎", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(8.dp))
                Text("Новый чат", style = MaterialTheme.typography.titleMedium)
            }
            Surface(
                modifier = Modifier.size(48.dp).clickable(onClick = onAbout),
                shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("?", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
        }
    }
}

@Composable
private fun DrawerDestinationItem(icon: String, label: String, selected: Boolean, onClick: () -> Unit) {
    NavigationDrawerItem(
        icon = { Text(icon, style = MaterialTheme.typography.titleLarge) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        selected = selected, onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("drawer-destination-$label"),
        shape = MaterialTheme.shapes.large
    )
}

@Composable
private fun DrawerChatRow(chat: ConversationEntity, onClick: () -> Unit, emphasized: Boolean = false, selected: Boolean = false) {
    val title = chat.title?.takeIf(String::isNotBlank) ?: "Новый диалог"
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.Tab).testTag("chat-row-${chat.id}").semantics(mergeDescendants = true) { contentDescription = title }.padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("○", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Text(
            title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (emphasized) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
        )
        if (emphasized) Text("•", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun LibraryWorkspace(files: List<ChatAttachmentEntity>, onSelect: (ChatAttachmentEntity) -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Библиотека", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        if (files.isEmpty()) Text("Здесь будут файлы, добавленные в чаты.")
        else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            files.forEach { file ->
                ListItem(
                    headlineContent = { Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${file.sizeBytes / 1024} КБ") },
                    modifier = Modifier.clickable { onSelect(file) }
                )
            }
        }
    }
}

@Composable
private fun ProjectsWorkspace(
    projects: List<ChatProjectEntity>,
    conversations: List<ConversationEntity>,
    viewModel: ChatWorkspaceViewModel
) {
    var menuTarget by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<ChatProjectEntity?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ChatProjectEntity?>(null) }

    Column(Modifier.fillMaxSize().padding(20.dp).testTag("projects-workspace")) {
        Text("Проекты", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        if (projects.isEmpty()) {
            Text("Проектов пока нет. Создать проект можно из рабочего пространства чатов.")
        } else {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                projects.forEach { project ->
                    Row(
                        Modifier.fillMaxWidth().testTag("projects-project-row-${project.id}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(project.name, style = MaterialTheme.typography.titleMedium)
                            Text("${conversations.count { it.projectId == project.id }} чатов", style = MaterialTheme.typography.bodySmall)
                        }
                        Box {
                            TextButton(
                                onClick = { menuTarget = project.id },
                                modifier = Modifier.testTag("projects-project-menu-${project.id}")
                            ) { Text("⋮") }
                            DropdownMenu(
                                expanded = menuTarget == project.id,
                                onDismissRequest = { menuTarget = null }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Переименовать") },
                                    onClick = {
                                        renameDraft = project.name
                                        renameTarget = project
                                        menuTarget = null
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Удалить проект") },
                                    onClick = {
                                        deleteTarget = project
                                        menuTarget = null
                                    }
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }

    renameTarget?.let { project ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Переименовать проект") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    modifier = Modifier.testTag("projects-rename-field"),
                    label = { Text("Название проекта") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameDraft.isNotBlank() && renameDraft.trim() != project.name,
                    onClick = {
                        viewModel.renameProject(project.id, renameDraft) { success ->
                            if (success) renameTarget = null
                        }
                    }
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Отмена") } }
        )
    }

    deleteTarget?.let { project ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Удалить проект?") },
            text = {
                Text("Проект «${project.name}» будет удалён. Чаты, сообщения и вложения останутся сохранены.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteProject(project.id) { success ->
                        if (success) deleteTarget = null
                    }
                }) { Text("Удалить проект") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun SettingsWorkspace() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("orchestration_settings", 0) }
    val profiles = listOf("ECONOMY", "BALANCED", "HIGH_QUALITY", "EXPERT")
    var profile by rememberSaveable { mutableStateOf(prefs.getString("route_profile", "ECONOMY")?.takeIf { it in profiles } ?: "ECONOMY") }
    var timeout by rememberSaveable { mutableStateOf(prefs.getInt("model_timeout_seconds", 30).toString()) }
    var status by rememberSaveable { mutableStateOf("Параметры применяются к новым запросам.") }

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineMedium)
        Text("H-Orchestra 2.7")
        Text("Профиль маршрутизации", style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            profiles.forEachIndexed { index, value ->
                SegmentedButton(
                    selected = profile == value, onClick = { profile = value },
                    shape = SegmentedButtonDefaults.itemShape(index, profiles.size)
                ) {
                    Text(when (value) {
                        "ECONOMY" -> "Экономный"
                        "BALANCED" -> "Сбаланс."
                        "HIGH_QUALITY" -> "Качество"
                        else -> "Эксперт"
                    })
                }
            }
        }
        OutlinedTextField(
            value = timeout, onValueChange = { timeout = it.filter(Char::isDigit).take(3) },
            modifier = Modifier.fillMaxWidth(), label = { Text("Тайм-аут одной модели, секунд (5–300)") },
            singleLine = true
        )
        Text("Семантическая маршрутизация использует лексический fallback, пока локальные эмбеддинги не настроены и не откалиброваны.")
        Text("Диалоги и метаданные провайдеров хранятся в Room. API-ключи хранятся отдельно в зашифрованном хранилище Android Keystore.")
        Button(onClick = {
            val seconds = timeout.toIntOrNull()?.coerceIn(5, 300) ?: 30
            timeout = seconds.toString()
            prefs.edit().putString("route_profile", profile).putInt("model_timeout_seconds", seconds).apply()
            status = "Сохранено. Профиль и тайм-аут применяются к новым запросам."
        }) { Text("Сохранить настройки") }
        Text(status, style = MaterialTheme.typography.bodySmall)
    }
}
