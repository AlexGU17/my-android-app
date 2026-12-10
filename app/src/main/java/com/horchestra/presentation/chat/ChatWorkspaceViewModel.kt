package com.horchestra.presentation.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.application.Orchestrator
import com.horchestra.application.UserSettingsRepository
import com.horchestra.data.ConversationEntity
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
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class ChatWorkspaceViewModel @Inject constructor(
    private val conversations: ConversationRepository,
    private val orchestrator: Orchestrator,
    private val providerRegistry: ConfiguredProviderRegistry,
    private val providerManager: ProviderManager,
    private val errorLogs: ErrorLogManager,
    private val appVersion: String,
    private val userSettings: UserSettingsRepository
) : ViewModel() {
    private val _conversationList = MutableStateFlow<List<ConversationEntity>>(emptyList())
    val conversationList: StateFlow<List<ConversationEntity>> = _conversationList.asStateFlow()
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
    private val _selectedProviderId = MutableStateFlow<String?>(null)
    val selectedProviderId: StateFlow<String?> = _selectedProviderId.asStateFlow()
    private val _selectedModelId = MutableStateFlow<String?>(null)
    val selectedModelId: StateFlow<String?> = _selectedModelId.asStateFlow()
    private val _selectedMode = MutableStateFlow(RouteMode.SINGLE_MODEL)
    val selectedMode: StateFlow<RouteMode> = _selectedMode.asStateFlow()
    private var messagesJob: Job? = null
    private var generationJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching { providerRegistry.restoreSavedProviders() }
                .onFailure { logFailure("ProviderRegistry", ErrorCode.STORAGE_ERROR, it) }
            refreshModels()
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
    }

    fun selectModel(modelId: String) { _selectedModelId.value = modelId }
    fun selectMode(mode: RouteMode) { _selectedMode.value = mode }

    fun createConversation() {
        viewModelScope.launch {
            runCatching { conversations.createConversation("Новый диалог") }
                .onSuccess { selectConversation(it.id); _status.value = "Диалог создан." }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось создать диалог." }
        }
    }

    fun selectConversation(id: String) {
        if (_sending.value) cancelGeneration()
        _selectedId.value = id
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            conversations.observeMessages(id).collect { _messages.value = it }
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
            var targetModel: ModelInfo? = null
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
                targetModel = chosenTarget
                val mode = _selectedMode.value
                val chosenModels = when (mode) {
                    RouteMode.SINGLE_MODEL -> listOf(chosenTarget)
                    RouteMode.DUAL_MODEL -> (listOf(chosenTarget) + models.filter { it != chosenTarget }).take(2)
                    RouteMode.MULTI_MODEL -> (listOf(chosenTarget) + models.filter { it != chosenTarget }).take(3)
                    RouteMode.MULTI_MODEL_JUDGE, RouteMode.EXPERT_MODE ->
                        (listOf(chosenTarget) + models.filter { it != chosenTarget }).take(5)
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
                val result = orchestrator.processQuery(
                    conversationId = id,
                    query = clean,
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
                    _status.value = "Ответ получен. Провайдер: ${targetModel.providerId}; модель: ${targetModel.modelId}; режим: ${result.route.mode.name}"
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
                            conversations.appendMessage(id, null, "assistant", partial + "

[Генерация отменена]", System.currentTimeMillis())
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
