package com.horchestra.presentation.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.lifecycle.viewModelScope
import com.horchestra.application.Orchestrator
import com.horchestra.hods.application.CreateHodsTaskFromCoreUseCase
import com.horchestra.hods.data.DevelopmentProjectEntity
import com.horchestra.hods.data.repository.DevelopmentProjectRepository
import com.horchestra.logging.OperationContext
import com.horchestra.application.UserSettingsRepository
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ChatAttachmentEntity
import com.horchestra.data.ChatProjectEntity
import com.horchestra.data.DocumentTextExtractor
import com.horchestra.data.dao.ChatAttachmentDao
import com.horchestra.data.dao.ChatProjectDao
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.data.repository.ConversationRepository
import com.horchestra.domain.EmbeddingMode
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.domain.RouteMode
import com.horchestra.embedding.api.EmbeddingConfig
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.providers.ConfiguredProviderRegistry
import com.horchestra.providers.ModelInfo
import com.horchestra.providers.ProviderManager
import com.horchestra.routing.RouteSelection
import com.horchestra.export.ChatExportService
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatSearchResult(
    val conversationId: String,
    val sourceTitle: String,
    val excerpt: String,
    val isAttachment: Boolean
)

@HiltViewModel
class ChatWorkspaceViewModel @Inject constructor(
    private val conversations: ConversationRepository,
    private val orchestrator: Orchestrator,
    private val createHodsTaskFromCore: CreateHodsTaskFromCoreUseCase,
    private val hodsProjectRepository: DevelopmentProjectRepository,
    private val providerRegistry: ConfiguredProviderRegistry,
    private val providerManager: ProviderManager,
    private val errorLogs: ErrorLogManager,
    private val appVersion: String,
    private val userSettings: UserSettingsRepository,
    private val projectDao: ChatProjectDao,
    private val attachmentDao: ChatAttachmentDao,
    @ApplicationContext private val appContext: Context
) : ViewModel() {
    private val _conversationList = MutableStateFlow<List<ConversationEntity>>(emptyList())
    val conversationList: StateFlow<List<ConversationEntity>> = _conversationList.asStateFlow()
    private val _projects = MutableStateFlow<List<ChatProjectEntity>>(emptyList())
    val projects: StateFlow<List<ChatProjectEntity>> = _projects.asStateFlow()
    private val _hodsProjects = MutableStateFlow<List<DevelopmentProjectEntity>>(emptyList())
    val hodsProjects: StateFlow<List<DevelopmentProjectEntity>> = _hodsProjects.asStateFlow()
    private val _hasCoreOperationContext = MutableStateFlow(false)
    val hasCoreOperationContext: StateFlow<Boolean> = _hasCoreOperationContext.asStateFlow()
    private val _library = MutableStateFlow<List<ChatAttachmentEntity>>(emptyList())
    val library: StateFlow<List<ChatAttachmentEntity>> = _library.asStateFlow()
    private val _attachments = MutableStateFlow<List<ChatAttachmentEntity>>(emptyList())
    val attachments: StateFlow<List<ChatAttachmentEntity>> = _attachments.asStateFlow()
    private val _messages = MutableStateFlow<List<ConversationMessageEntity>>(emptyList())
    private val _searchResults = MutableStateFlow<List<ChatSearchResult>>(emptyList())
    val searchResults: StateFlow<List<ChatSearchResult>> = _searchResults.asStateFlow()
    val messages: StateFlow<List<ConversationMessageEntity>> = _messages.asStateFlow()
    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()
    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()
    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()
    private val _availableModels = MutableStateFlow<List<ModelInfo>>(emptyList())
    val availableModels: StateFlow<List<ModelInfo>> = _availableModels.asStateFlow()
    private val _selectedProviderId = MutableStateFlow(userSettings.selectedProviderId())
    val selectedProviderId: StateFlow<String?> = _selectedProviderId.asStateFlow()
    private val _selectedModelId = MutableStateFlow(userSettings.selectedModelId())
    val selectedModelId: StateFlow<String?> = _selectedModelId.asStateFlow()
    private val _selectedMode = MutableStateFlow(userSettings.routeMode())
    val selectedMode: StateFlow<RouteMode> = _selectedMode.asStateFlow()
    private var messagesJob: Job? = null
    private var attachmentsJob: Job? = null
    private var generationJob: Job? = null
    private var lastCoreOperationContext: OperationContext? = null

    init {
        viewModelScope.launch {
            logEvent("startup", "Начато восстановление подключений провайдеров")
            runCatching { providerRegistry.restoreSavedProviders() }
                .onSuccess { result ->
                    logEvent(
                        "provider_restore",
                        "Восстановление завершено: roomProviders=${result.storedProviders}, roomModels=${result.storedModels}, restored=${result.restored}, missingCredentials=${result.missingCredentials}, credentialsPresent=${result.credentialsPresent}, credentialsUnreadable=${result.credentialsUnreadable}, providersWithoutModels=${result.providersWithoutModels}, invalidEntries=${result.invalidEntries}"
                    )
                    when {
                        result.storedProviders == 0 -> logWarning(
                            "provider_restore_empty",
                            "В Room не найдено сохранённых конфигураций провайдеров. Если подключения были настроены ранее, проверьте сохранность h-orchestra.db и факт переустановки или очистки данных приложения."
                        )
                        result.restored < result.storedProviders -> logWarning(
                            "provider_restore_partial",
                            "Восстановлено ${result.restored} из ${result.storedProviders} сохранённых провайдеров; missingCredentials=${result.missingCredentials}, credentialsUnreadable=${result.credentialsUnreadable}, invalidEntries=${result.invalidEntries}."
                        )
                    }
                }
                .onFailure { logFailure("ProviderRegistry", ErrorCode.STORAGE_ERROR, it) }
            refreshModels()
            launch { projectDao.observeAll().collect { _projects.value = it } }
            launch { hodsProjectRepository.observeAll().collect { _hodsProjects.value = it } }
            launch { attachmentDao.observeLibrary().collect { _library.value = it } }
            // Restore the last selected conversation after Activity/process recreation.
            // Previously the first active chat was selected on every process start,
            // making the app appear to lose the user's current chat.
            var preferredConversationId = appContext.getSharedPreferences(
                "chat_workspace_state", Context.MODE_PRIVATE
            ).getString("selected_conversation_id", null)
            conversations.observeActive().collect { list ->
                _conversationList.value = list
                if (_selectedId.value == null && list.isNotEmpty()) {
                    val preferred = preferredConversationId?.let { id -> list.firstOrNull { it.id == id }?.id }
                    selectConversation(preferred ?: list.first().id)
                } else if (_selectedId.value != null && list.none { it.id == _selectedId.value }) {
                    val fallback = preferredConversationId?.let { id -> list.firstOrNull { it.id == id }?.id }
                        ?: list.firstOrNull()?.id
                    if (fallback != null) selectConversation(fallback) else {
                        _selectedId.value = null
                        _messages.value = emptyList()
                        _attachments.value = emptyList()
                    }
                }
                // Follow selection writes made after startup, not only the initial preference.
                preferredConversationId = appContext.getSharedPreferences(
                    "chat_workspace_state", Context.MODE_PRIVATE
                ).getString("selected_conversation_id", preferredConversationId)
            }
        }
    }

    fun refreshModels() {
        val models = providerManager.listConfigs().flatMap { config ->
            config.supportedModelIds.map { ModelInfo(config.providerId, it, it) }
        }
        _availableModels.value = models
        logEvent("models_refresh", "Обновлён список моделей: providers=${models.map { it.providerId }.distinct().size}, models=${models.size}")
        if (_selectedProviderId.value == null || models.none { it.providerId == _selectedProviderId.value }) {
            _selectedProviderId.value = models.firstOrNull()?.providerId
        }
        val selectedModels = models.filter { it.providerId == _selectedProviderId.value }
        if (_selectedModelId.value == null || selectedModels.none { it.modelId == _selectedModelId.value }) {
            _selectedModelId.value = selectedModels.firstOrNull()?.modelId
        }
    }

    fun recordSettingsEvent(stage: String, message: String) {
        logEvent(stage, message, _selectedProviderId.value, _selectedModelId.value)
    }

    fun recordUiEvent(stage: String, message: String) {
        logEvent(stage, message, _selectedProviderId.value, _selectedModelId.value)
    }

    fun selectProvider(providerId: String) {
        _selectedProviderId.value = providerId
        _selectedModelId.value = _availableModels.value.firstOrNull { it.providerId == providerId }?.modelId
        persistChatSelection()
        logEvent("provider_selected", "Выбран провайдер; доступных моделей=${_availableModels.value.count { it.providerId == providerId }}", providerId, _selectedModelId.value)
    }

    fun selectModel(modelId: String) {
        _selectedModelId.value = modelId
        persistChatSelection()
        logEvent("model_selected", "Выбрана модель", _selectedProviderId.value, modelId)
    }
    fun selectMode(mode: RouteMode) {
        _selectedMode.value = mode
        persistChatSelection()
        logEvent("route_mode_selected", "Выбран режим обработки: ${mode.name}", _selectedProviderId.value, _selectedModelId.value)
    }

    fun createConversation() {
        logEvent("chat_create_requested", "Запрошено создание чата")
        viewModelScope.launch {
            runCatching { conversations.createConversation("Новый диалог") }
                .onSuccess { logEvent("chat_created", "Чат создан", requestId = it.id); selectConversation(it.id); _status.value = "Диалог создан." }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось создать диалог." }
        }
    }

    fun editUserMessage(messageId: String, content: String) {
        val clean = content.trim()
        if (clean.isBlank()) {
            _status.value = "Сообщение не может быть пустым."
            return
        }
        viewModelScope.launch {
            runCatching { conversations.editUserMessage(messageId, clean) }
                .onSuccess {
                    logEvent("chat_message_edited", "Сообщение пользователя изменено", requestId = messageId)
                    _status.value = "Сообщение изменено."
                }
                .onFailure {
                    logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it)
                    _status.value = it.message ?: "Не удалось изменить сообщение."
                }
        }
    }

    fun renameConversation(id: String, title: String) {
        viewModelScope.launch {
            runCatching { conversations.renameConversation(id, title.trim()) }
                .onSuccess { logEvent("chat_renamed", "Чат переименован", requestId = id); _status.value = "Название чата изменено." }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось переименовать чат." }
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            runCatching {
                // Remove only this conversation's attachment records and private copies.
                attachmentDao.getForConversation(id).forEach { attachment ->
                    runCatching { File(attachment.storedPath).delete() }
                }
                attachmentDao.deleteForConversation(id)
                conversations.deleteConversation(id)
            }
                .onSuccess {
                    logEvent("chat_deleted", "Чат и его сообщения удалены", requestId = id)
                    if (_selectedId.value == id) {
                        _selectedId.value = null
                        _messages.value = emptyList()
                        _attachments.value = emptyList()
                    }
                    _status.value = "Чат удалён."
                }
                .onFailure {
                    logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it)
                    _status.value = "Не удалось удалить чат: ${it.message ?: "ошибка хранилища"}"
                }
        }
    }

    fun togglePinned(conversation: ConversationEntity) {
        viewModelScope.launch {
            runCatching { conversations.setPinned(conversation.id, !conversation.isPinned) }
                .onSuccess { logEvent("chat_pin_changed", if (conversation.isPinned) "Чат откреплён" else "Чат закреплён", requestId = conversation.id) }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось изменить закрепление." }
        }
    }

    fun moveToProject(conversationId: String, projectId: String?) {
        viewModelScope.launch {
            runCatching { conversations.moveToProject(conversationId, projectId) }
                .onSuccess { logEvent("chat_moved_to_project", "Изменён проект чата: " + (projectId ?: "без проекта"), requestId = conversationId); _status.value = "Чат перемещён в проект." }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось переместить чат." }
        }
    }

    private fun persistChatSelection() {
        userSettings.saveChatSelection(_selectedProviderId.value, _selectedModelId.value, _selectedMode.value)
    }

    fun renameProject(id: String, name: String, onComplete: (Boolean) -> Unit = {}) {
        val clean = name.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            runCatching {
                check(projectDao.rename(id, clean) == 1) { "Проект не найден или уже удалён." }
            }
                .onSuccess { logEvent("project_renamed", "Проект переименован", requestId = id); _status.value = "Проект переименован."; onComplete(true) }
                .onFailure { logFailure("ChatProjectDao", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось переименовать проект: ${it.message ?: "ошибка хранилища"}"; onComplete(false) }
        }
    }

    fun deleteProject(id: String, onComplete: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            runCatching {
                check(projectDao.deleteAndDetachConversations(id) == 1) { "Проект не найден или уже удалён." }
                logEvent("project_deleted", "Проект удалён; чаты отвязаны и сохранены", requestId = id)
            }.onSuccess { _status.value = "Проект удалён. Чаты, сообщения и вложения сохранены."; onComplete(true) }
                .onFailure { logFailure("ChatProjectDao", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось удалить проект: ${it.message ?: "ошибка хранилища"}"; onComplete(false) }
        }
    }

    fun searchAllContent(query: String) {
        val clean = query.trim()
        if (clean.length < 2) { _searchResults.value = emptyList(); return }
        viewModelScope.launch {
            _status.value = "Поиск по истории всех чатов и вложениям…"
            val terms = ChatSearchTerms.tokenize(clean, minLength = 2, limit = 8)
            val messagesFound = terms.flatMap { term ->
                runCatching { conversations.searchAllConversations(term) }.getOrDefault(emptyList())
            }.distinctBy { it.id }.take(30)
            val filesFound = terms.flatMap { term ->
                runCatching { attachmentDao.searchAllAttachments(term) }.getOrDefault(emptyList())
            }.distinctBy { it.id }.take(30)
            val results = buildList {
                messagesFound.forEach { message ->
                    val title = conversations.getConversation(message.conversationId)?.title
                        ?.takeIf(String::isNotBlank) ?: "Чат ${message.conversationId.take(8)}"
                    add(ChatSearchResult(message.conversationId, title, message.content.take(700), false))
                }
                filesFound.forEach { file ->
                    val conversationId = file.conversationId.orEmpty()
                    val title = conversations.getConversation(conversationId)?.title
                        ?.takeIf(String::isNotBlank) ?: "Чат с вложением"
                    add(ChatSearchResult(conversationId, "${file.displayName} — $title",
                        file.extractedText.orEmpty().take(700), true))
                }
            }
            _searchResults.value = results
            _status.value = "Найдено результатов: ${results.size}"
        }
    }

    fun createProject(name: String) {
        val clean = name.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            runCatching {
                projectDao.insert(ChatProjectEntity(UUID.randomUUID().toString(), clean, System.currentTimeMillis()))
            }.onSuccess { _status.value = "Проект создан." }
                .onFailure { _status.value = "Не удалось создать проект." }
        }
    }

    fun deleteAttachment(attachment: ChatAttachmentEntity) {
        deleteAttachmentInternal(attachment, expectedConversationId = null)
    }

    /** Delete only an attachment that still belongs to the currently selected chat. */
    fun deleteAttachmentFromSelectedChat(attachment: ChatAttachmentEntity) {
        val selected = _selectedId.value ?: return
        deleteAttachmentInternal(attachment, expectedConversationId = selected)
    }

    private fun deleteAttachmentInternal(attachment: ChatAttachmentEntity, expectedConversationId: String?) {
        viewModelScope.launch {
            runCatching {
                val current = attachmentDao.getById(attachment.id)
                check(current != null) { "Вложение уже удалено." }
                if (expectedConversationId != null) {
                    check(current.conversationId == expectedConversationId && _selectedId.value == expectedConversationId) {
                        "Вложение не относится к выбранному чату."
                    }
                }
                if (current.conversationId == null) {
                    error("Вложение относится к общей библиотеке, а не к выбранному чату.")
                }
                val deletedRows = attachmentDao.delete(current.id)
                check(deletedRows == 1) { "Вложение изменилось или уже было удалено." }
                val file = File(current.storedPath)
                if (file.exists() && !file.delete()) {
                    _status.value = "Запись вложения удалена, но физический файл не удалось удалить: ${current.displayName}"
                } else {
                    _status.value = "Вложение удалено: ${current.displayName}"
                }
                logEvent("file_deleted", "Вложение удалено: " + current.displayName, requestId = current.id)
            }.onFailure {
                logFailure("ChatAttachmentDao", ErrorCode.STORAGE_ERROR, it)
                _status.value = "Не удалось удалить вложение: ${it.message ?: "ошибка хранилища"}"
            }
        }
    }

    fun importAttachments(uris: List<Uri>) {
        val conversationId = _selectedId.value
        viewModelScope.launch {
            var imported = 0
            var extractionFailures = 0
            uris.forEach { uri ->
                runCatching {
                    val resolver = appContext.contentResolver
                    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                        ?: "document-${System.currentTimeMillis()}"
                    val mime = resolver.getType(uri)
                    val dir = File(appContext.filesDir, "chat-library").apply { mkdirs() }
                    val safeName = displayName.replace(Regex("[^A-Za-zА-Яа-я0-9._-]"), "_").take(100)
                    val stored = File(dir, "${UUID.randomUUID()}-$safeName")
                    resolver.openInputStream(uri)?.use { input -> stored.outputStream().use { output -> input.copyTo(output) } }
                        ?: error("Не удалось открыть выбранный файл")
                    val extraction = withContext(Dispatchers.IO) {
                        runCatching { DocumentTextExtractor.extract(appContext, stored, mime) }
                    }
                    val extracted = extraction.getOrNull()
                    if (extracted.isNullOrBlank() && (mime?.startsWith("image/") == true ||
                            stored.extension.lowercase() in setOf("jpg", "jpeg", "png", "bmp"))) {
                        extractionFailures++
                    }
                    extraction.exceptionOrNull()?.let {
                        logFailure("DocumentTextExtractor", ErrorCode.UNKNOWN_ERROR, it)
                    }
                    attachmentDao.insert(
                        ChatAttachmentEntity(
                            id = UUID.randomUUID().toString(), conversationId = conversationId,
                            displayName = displayName, mimeType = mime, storedPath = stored.absolutePath,
                            sizeBytes = stored.length(), extractedText = extracted,
                            addedAt = System.currentTimeMillis()
                        )
                    )
                    imported++
                }.onFailure { _status.value = "Ошибка импорта файла: ${it.message ?: "неизвестная ошибка"}" }
            }
            if (imported > 0) _status.value = "Добавлено файлов: $imported." +
                if (extractionFailures > 0) " Для $extractionFailures изображений текст не распознан; проверь качество изображения и доступность OCR."
                else " Извлечённый текст доступен H-Orchestra как контекст запроса."
        }
    }

    fun selectConversation(id: String) {
        viewModelScope.launch { selectConversationAndAwait(id) }
    }

    /**
     * Updates the selected chat and durably records the user action before
     * returning. Navigation callers can await this method to avoid racing
     * Diagnostics against an asynchronous Room write.
     */
    suspend fun selectConversationAndAwait(id: String) {
        lastCoreOperationContext = null
        _hasCoreOperationContext.value = false
        if (_sending.value) cancelGeneration()
        _selectedId.value = id
        appContext.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE)
            .edit().putString("selected_conversation_id", id).apply()
        logEventAndAwait("chat_selected", "Выбран чат", requestId = id)
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            conversations.observeMessages(id).collect { _messages.value = it }
        }
        attachmentsJob?.cancel()
        attachmentsJob = viewModelScope.launch {
            attachmentDao.observeForConversation(id).collect { _attachments.value = it }
        }
    }

    fun sendMessage(text: String) {
        val clean = text.trim()
        val id = _selectedId.value
        if (clean.isEmpty() || id == null || _sending.value) return
        generationJob = viewModelScope.launch {
            lastCoreOperationContext = null
            _hasCoreOperationContext.value = false
            _sending.value = true
            _streamingText.value = ""
            _status.value = "Подготовка запроса…"
            logEvent("request_started", "Начата подготовка пользовательского запроса", _selectedProviderId.value, _selectedModelId.value)
            try {
                providerRegistry.restoreSavedProviders()
                refreshModels()
                val models = _availableModels.value
                if (models.isEmpty()) {
                    _status.value = "Нет подключённых LLM-провайдеров. Открой раздел «Модели» и добавь подключение."
                    logEvent("request_blocked_no_providers", "Запрос остановлен: список подключённых моделей пуст")
                    return@launch
                }
                val chosenTarget = models.firstOrNull {
                    it.providerId == _selectedProviderId.value && it.modelId == _selectedModelId.value
                } ?: models.first()
                val mode = _selectedMode.value
                val chosenModels = when (mode) {
                    RouteMode.SINGLE_MODEL -> listOf(chosenTarget)
                    RouteMode.DUAL_MODEL -> {
                        val second = models.firstOrNull { it != chosenTarget && it.providerId != chosenTarget.providerId }
                            ?: models.firstOrNull { it != chosenTarget }
                        listOfNotNull(chosenTarget, second)
                    }
                    RouteMode.MULTI_MODEL -> {
                        val crossProviderFirst = models.filter { it != chosenTarget }
                            .sortedBy { if (it.providerId == chosenTarget.providerId) 1 else 0 }
                        (listOf(chosenTarget) + crossProviderFirst).take(3)
                    }
                    RouteMode.MULTI_MODEL_JUDGE, RouteMode.EXPERT_MODE ->
                        (listOf(chosenTarget) + models.filter { it != chosenTarget }).take(5)
                }
                if (mode == RouteMode.DUAL_MODEL && chosenModels.size != 2) {
                    _status.value = "Режим «Две модели» требует два доступных подключения. Проверь подключения провайдеров в разделе «Модели»."
                    logEvent("route_blocked_insufficient_models", "Двухмодельный режим остановлен: недостаточно независимых подключений", chosenTarget.providerId, chosenTarget.modelId)
                    return@launch
                }
                if (mode == RouteMode.MULTI_MODEL && chosenModels.size < 2) {
                    _status.value = "Многомодельный режим требует не менее двух доступных моделей."
                    logEvent("route_blocked_insufficient_models", "Многомодельный режим остановлен: доступна только одна модель", chosenTarget.providerId, chosenTarget.modelId)
                    return@launch
                }
                val manualRoute = RouteSelection(
                    mode = mode,
                    profile = userSettings.routeProfile(),
                    selectedModels = chosenModels,
                    judgeModel = if (mode == RouteMode.MULTI_MODEL_JUDGE || mode == RouteMode.EXPERT_MODE)
                        models.firstOrNull { it !in chosenModels } ?: chosenModels.lastOrNull() else null,
                    usedExtendedRoute = mode != RouteMode.SINGLE_MODEL
                )
                _status.value = "Потоковая генерация: ${chosenTarget.providerId} / ${chosenTarget.modelId}"
                logEvent("route_resolved", "Сформирован маршрут: mode=${mode.name}, targets=${chosenModels.size}", chosenTarget.providerId, chosenTarget.modelId)
                val documentContext = runCatching { attachmentDao.getForConversation(id) }
                    .getOrDefault(emptyList())
                    .mapNotNull { item -> item.extractedText?.takeIf(String::isNotBlank)?.let { "Файл: ${item.displayName}\n$it" } }
                    .joinToString("\n\n").take(48_000)
                val priorMessages = runCatching { conversations.getMessages(id) }.getOrDefault(emptyList())
                val previousContext = priorMessages.takeLast(24).joinToString("\n\n") { message ->
                    val role = if (message.role == "assistant") "H-Orchestra" else "Пользователь"
                    "$role:\n${message.content.take(8_000)}"
                }.take(32_000)
                val searchTerms = ChatSearchTerms.tokenize(clean, minLength = 4, limit = 6)
                val crossChatMessages = searchTerms.flatMap { term ->
                    runCatching { conversations.searchAllConversations(term) }.getOrDefault(emptyList())
                }.distinctBy { it.id }.take(12)
                val crossChatFiles = searchTerms.flatMap { term ->
                    runCatching { attachmentDao.searchAllAttachments(term) }.getOrDefault(emptyList())
                }.distinctBy { it.id }.take(8)
                val globalKnowledge = buildString {
                    crossChatMessages.forEach { item ->
                        append("Найдено в другом чате [").append(item.conversationId).append("], ")
                            .append(if (item.role == "assistant") "ответ H-Orchestra" else "сообщение пользователя")
                            .append(":\n").append(item.content.take(2_000)).append("\n\n")
                    }
                    crossChatFiles.forEach { item ->
                        append("Найдено во вложении [").append(item.displayName).append("] из чата ")
                            .append(item.conversationId ?: "библиотеки").append(":\n")
                            .append(item.extractedText.orEmpty().take(3_000)).append("\n\n")
                    }
                }.take(24_000)
                val documentContextBlock = documentContext.takeIf(String::isNotBlank)
                    ?.let { "Прикреплённые документы этого чата:\n$it" }
                val globalKnowledgeBlock = globalKnowledge.takeIf(String::isNotBlank)
                    ?.let { "Релевантные материалы из других чатов и файлов (используй только если относятся к запросу):\n$it" }
                val conversationContext = listOfNotNull(
                    previousContext.takeIf(String::isNotBlank), documentContextBlock, globalKnowledgeBlock
                ).joinToString("\n\n").take(48_000)
                val result = orchestrator.processQuery(
                    conversationId = id,
                    query = clean,
                    conversationContext = conversationContext,
                    embeddingConfig = EmbeddingConfig(enabled = false, mode = EmbeddingMode.DISABLED,
                        localModelId = null, remoteProviderId = null, remoteModelId = null),
                    profile = userSettings.routeProfile(),
                    availableModels = models,
                    manualRouteOverride = manualRoute,
                    modelTimeoutMs = userSettings.modelTimeoutMs(),
                    onStreamDelta = { model, delta ->
                        if (model == chosenTarget) _streamingText.value += delta
                    }
                )
                lastCoreOperationContext = result.operationContext
                _hasCoreOperationContext.value = true
                val answer = result.report.finalResponse
                    ?: result.responses.firstOrNull { it.status.name == "SUCCESS" }?.rawText
                if (!answer.isNullOrBlank()) {
                    // Orchestrator persists the final report; fallback persists a direct model response.
                    if (result.report.finalResponse.isNullOrBlank()) {
                        conversations.appendMessage(id, result.requestId, "assistant", answer, System.currentTimeMillis())
                    }
                    val completed = result.responses.filter { it.status.name == "SUCCESS" }
                    val failed = result.responses.filter { it.status.name != "SUCCESS" }
                    _status.value = "Ответ получен. Успешно: " +
                        completed.joinToString { "${it.providerId}/${it.modelId}" } +
                        if (failed.isEmpty()) " (режим: ${result.route.mode.name})"
                        else ". Ошибки: " + failed.joinToString { "${it.providerId}/${it.modelId}: ${it.status.name}" }
                    logEvent("request_completed", "Генерация завершена успешно; successful=${completed.size}, failed=${failed.size}", chosenTarget.providerId, chosenTarget.modelId, result.requestId)
                } else {
                    val failures = result.responses.joinToString { it.providerId + ": " + it.status.name +
                        (it.errorCode?.let { code -> " (" + code.name + ")" } ?: "") }
                    _status.value = "Генерация не завершена. " + failures
                    logEvent("request_failed", "Генерация не завершена: $failures", chosenTarget.providerId, chosenTarget.modelId, result.requestId)
                }
            } catch (cancelled: CancellationException) {
                val partial = _streamingText.value
                if (partial.isNotBlank()) {
                    withContext(NonCancellable) {
                        runCatching {
                            conversations.appendMessage(id, null, "assistant", partial + "\n\n[Генерация отменена]", System.currentTimeMillis())
                        }
                    }
                }
                _status.value = "Генерация отменена пользователем."
                throw cancelled
            } catch (error: Exception) {
                logFailure("ChatWorkspace", ErrorCode.UNKNOWN_ERROR, error)
                _status.value = "Ошибка генерации: " + (error::class.simpleName ?: "неизвестная ошибка")
            } finally {
                _sending.value = false
                generationJob = null
            }
        }
    }

    /**
     * Starts an explicit HODS task from the most recent Core operation.
     * The operation context is returned by Orchestrator; no request/task ID is
     * substituted for operation_id. UI may bind this method to a user-confirmed
     * "Передать в HODS" action.
     */
    fun createHodsTaskFromLastOperation(
        projectId: String,
        title: String,
        safeDescription: String,
        parentTaskId: String? = null,
        priority: Int = 1,
        executionMode: String = "SEQUENTIAL",
        onCreated: (String) -> Unit = {}
    ) {
        val operationContext = lastCoreOperationContext
        if (operationContext == null) {
            _status.value = "Сначала выполните запрос Core, затем передайте его в HODS."
            return
        }
        viewModelScope.launch {
            try {
                val task = createHodsTaskFromCore(
                    operationContext = operationContext,
                    projectId = projectId,
                    title = title,
                    description = safeDescription,
                    priority = priority,
                    executionMode = executionMode,
                    parentTaskId = parentTaskId
                )
                _status.value = "Задача HODS создана и связана с операцией Core."
                lastCoreOperationContext = null
                _hasCoreOperationContext.value = false
                onCreated(task.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _status.value = "Не удалось передать задачу в HODS: ${error.message ?: "ошибка"}"
            }
        }
    }

    fun exportCurrentConversation(formatName: String) {
        val id = _selectedId.value ?: return
        viewModelScope.launch {
            runCatching {
                val chat = conversations.getConversation(id) ?: error("Чат не найден")
                val messages = conversations.getMessages(id)
                val format = ChatExportService.Format.valueOf(formatName)
                val bytes = ChatExportService.export(format, chat, messages)
                val displayName = ChatExportService.suggestedFileName(
                    format, listOf(ChatExportService.ChatData(chat, messages))
                )
                val directory = File(appContext.filesDir, "chat-library").apply { mkdirs() }
                val output = File(directory, "${UUID.randomUUID()}-$displayName")
                output.writeBytes(bytes)
                val extracted = if (format == ChatExportService.Format.TXT) {
                    bytes.toString(Charsets.UTF_8)
                } else runCatching { DocumentTextExtractor.extract(appContext, output, format.mimeType) }.getOrNull()
                attachmentDao.insert(
                    ChatAttachmentEntity(
                        id = UUID.randomUUID().toString(), conversationId = id,
                        displayName = displayName, mimeType = format.mimeType,
                        storedPath = output.absolutePath, sizeBytes = output.length(),
                        extractedText = extracted, addedAt = System.currentTimeMillis()
                    )
                )
                displayName
            }.onSuccess { _status.value = "Файл создан и сохранён в библиотеке: $it" }
                .onFailure { _status.value = "Не удалось создать файл: ${it.message ?: "ошибка экспорта"}" }
        }
    }

    fun cancelGeneration() {
        generationJob?.cancel(CancellationException("Cancelled from chat UI"))
    }

    private fun logEvent(stage: String, message: String, providerId: String? = null, modelId: String? = null, requestId: String? = null) {
        errorLogs.log(createLogEntry(stage, message, providerId, modelId, requestId))
    }

    private suspend fun logEventAndAwait(stage: String, message: String, providerId: String? = null, modelId: String? = null, requestId: String? = null) {
        errorLogs.logAndAwait(createLogEntry(stage, message, providerId, modelId, requestId))
    }

    private fun createLogEntry(stage: String, message: String, providerId: String?, modelId: String?, requestId: String?) =
        LogEntry(
            id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(),
            level = LogLevel.INFO, errorCode = ErrorCode.NO_ERROR, component = "ChatWorkspace",
            providerId = providerId, modelId = modelId, requestId = requestId,
            message = message, appVersion = appVersion, relatedToUserOperation = true,
            operationStage = stage
        )

    private fun logWarning(stage: String, message: String) {
        errorLogs.log(LogEntry(
            id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(),
            level = LogLevel.WARNING, errorCode = ErrorCode.PROVIDER_UNAVAILABLE,
            component = "ChatWorkspace", message = message, appVersion = appVersion,
            relatedToUserOperation = false, operationStage = stage
        ))
    }

    private fun logFailure(component: String, code: ErrorCode, error: Throwable) {
        errorLogs.log(LogEntry(
            id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(),
            level = LogLevel.ERROR, errorCode = code, component = component,
            message = code.name, exceptionClass = error::class.qualifiedName,
            sanitizedExceptionMessage = error.message, appVersion = appVersion,
            relatedToUserOperation = true
        ))
    }
}
