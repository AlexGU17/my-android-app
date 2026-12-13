package com.horchestra.presentation.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.lifecycle.viewModelScope
import com.horchestra.application.Orchestrator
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
    private val _library = MutableStateFlow<List<ChatAttachmentEntity>>(emptyList())
    val library: StateFlow<List<ChatAttachmentEntity>> = _library.asStateFlow()
    private val _attachments = MutableStateFlow<List<ChatAttachmentEntity>>(emptyList())
    val attachments: StateFlow<List<ChatAttachmentEntity>> = _attachments.asStateFlow()
    private val _searchResults = MutableStateFlow<List<ChatSearchResult>>(emptyList())
    val searchResults: StateFlow<List<ChatSearchResult>> = _searchResults.asStateFlow()
    private val _messages = MutableStateFlow<List<ConversationMessageEntity>>(emptyList())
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

    init {
        viewModelScope.launch {
            runCatching { providerRegistry.restoreSavedProviders() }
                .onFailure { logFailure("ProviderRegistry", ErrorCode.STORAGE_ERROR, it) }
            refreshModels()
            launch { projectDao.observeAll().collect { _projects.value = it } }
            launch { attachmentDao.observeLibrary().collect { _library.value = it } }
            conversations.observeActive().collect { list ->
                _conversationList.value = list
                if (_selectedId.value == null && list.isNotEmpty()) selectConversation(list.first().id)
            }
        }
    }

    fun refreshModels() {
        val models = providerManager.listConfigs().flatMap { config ->
            config.supportedModelIds.map { ModelInfo(config.providerId, it, it) }
        }
        _availableModels.value = models
        if (_selectedProviderId.value == null || models.none { it.providerId == _selectedProviderId.value }) {
            _selectedProviderId.value = models.firstOrNull()?.providerId
        }
        val selectedModels = models.filter { it.providerId == _selectedProviderId.value }
        if (_selectedModelId.value == null || selectedModels.none { it.modelId == _selectedModelId.value }) {
            _selectedModelId.value = selectedModels.firstOrNull()?.modelId
        }
    }

    fun selectProvider(providerId: String) {
        _selectedProviderId.value = providerId
        _selectedModelId.value = _availableModels.value.firstOrNull { it.providerId == providerId }?.modelId
        persistChatSelection()
    }

    fun selectModel(modelId: String) { _selectedModelId.value = modelId; persistChatSelection() }
    fun selectMode(mode: RouteMode) { _selectedMode.value = mode; persistChatSelection() }

    private fun persistChatSelection() {
        userSettings.saveChatSelection(_selectedProviderId.value, _selectedModelId.value, _selectedMode.value)
    }

    fun createConversation() {
        viewModelScope.launch {
            runCatching { conversations.createConversation("Новый диалог") }
                .onSuccess { selectConversation(it.id); _status.value = "Диалог создан." }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось создать диалог." }
        }
    }

    fun renameConversation(id: String, title: String) {
        viewModelScope.launch {
            runCatching { conversations.renameConversation(id, title.trim()) }
                .onSuccess { _status.value = "Название чата изменено." }
                .onFailure { _status.value = "Не удалось переименовать чат." }
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            runCatching { conversations.deleteConversation(id) }
                .onSuccess {
                    if (_selectedId.value == id) {
                        _selectedId.value = null
                        _messages.value = emptyList()
                        _attachments.value = emptyList()
                    }
                    _status.value = "Чат удалён."
                }
                .onFailure { _status.value = "Не удалось удалить чат." }
        }
    }

    fun togglePinned(conversation: ConversationEntity) {
        viewModelScope.launch {
            runCatching { conversations.setPinned(conversation.id, !conversation.isPinned) }
                .onFailure { _status.value = "Не удалось изменить закрепление." }
        }
    }

    fun moveToProject(conversationId: String, projectId: String?) {
        viewModelScope.launch {
            runCatching { conversations.moveToProject(conversationId, projectId) }
                .onSuccess { _status.value = "Чат перемещён в проект." }
                .onFailure { _status.value = "Не удалось переместить чат." }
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

    fun searchAllContent(query: String) {
        val clean = query.trim()
        if (clean.length < 2) { _searchResults.value = emptyList(); return }
        viewModelScope.launch {
            _status.value = "Поиск по истории всех чатов и вложениям…"
            val terms = clean.lowercase().split(Regex("[^\\\\p{L}\\\\p{N}]+"))
                .filter { it.length >= 2 }.distinct().take(8)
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
                    val title = conversations.getConversation(file.conversationId.orEmpty())?.title
                        ?.takeIf(String::isNotBlank) ?: "Чат с вложением"
                    add(ChatSearchResult(file.conversationId.orEmpty(), "${file.displayName} — $title",
                        file.extractedText.orEmpty().take(700), true))
                }
            }
            _searchResults.value = results
            _status.value = "Найдено результатов: ${results.size}"
        }
    }

    fun deleteAttachment(attachment: ChatAttachmentEntity) {
        viewModelScope.launch {
            runCatching {
                attachmentDao.delete(attachment.id)
                File(attachment.storedPath).delete()
            }.onFailure { _status.value = "Не удалось удалить файл из библиотеки." }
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
        if (_sending.value) cancelGeneration()
        _selectedId.value = id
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
            _sending.value = true
            _streamingText.value = ""
            _status.value = "Подготовка запроса…"
            try {
                providerRegistry.restoreSavedProviders()
                refreshModels()
                val models = _availableModels.value
                if (models.isEmpty()) {
                    _status.value = "Нет подключённых LLM-провайдеров. Открой раздел «Модели» и добавь подключение."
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
                    _status.value = "Режим «Две модели» требует два доступных подключения. Проверь GigaChat и YandexGPT в разделе «Модели»."
                    return@launch
                }
                if (mode == RouteMode.MULTI_MODEL && chosenModels.size < 2) {
                    _status.value = "Многомодельный режим требует не менее двух доступных моделей."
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
                persistChatSelection()
                val documentContext = runCatching { attachmentDao.getForConversation(id) }
                    .getOrDefault(emptyList())
                    .mapNotNull { item -> item.extractedText?.takeIf(String::isNotBlank)?.let { "Файл: ${item.displayName}\n$it" } }
                    .joinToString("\n\n").take(48_000)
                val priorMessages = runCatching { conversations.getMessages(id) }.getOrDefault(emptyList())
                val conversationContext = priorMessages.takeLast(24).joinToString("\n\n") { message ->
                    val role = if (message.role == "assistant") "H-Orchestra" else "Пользователь"
                    "$role:\n${message.content.take(8_000)}"
                }.take(32_000)
                val searchTerms = clean.lowercase().split(Regex("[^\\\\p{L}\\\\p{N}]+"))
                    .filter { it.length >= 4 }.distinct().take(6)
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
                val contextParts = listOfNotNull(
                    conversationContext.takeIf(String::isNotBlank), documentContextBlock, globalKnowledgeBlock
                )
                val boundedContext = contextParts.joinToString("\n\n").take(48_000)
                persistChatSelection()
                _status.value = "Запрос отправлен моделям: " + chosenModels.joinToString { "${it.providerId}/${it.modelId}" }
                val result = orchestrator.processQuery(
                    conversationId = id,
                    query = clean,
                    conversationContext = boundedContext,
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
                } else {
                    val failures = result.responses.joinToString { it.providerId + ": " + it.status.name +
                        (it.errorCode?.let { code -> " (" + code.name + ")" } ?: "") }
                    _status.value = "Генерация не завершена. " + failures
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
