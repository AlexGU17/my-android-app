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
import com.horchestra.embedding.api.EmbeddingConfig
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.providers.ConfiguredProviderRegistry
import com.horchestra.providers.ModelInfo
import com.horchestra.providers.ProviderManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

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
    private var messagesJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching { providerRegistry.restoreSavedProviders() }
                .onFailure { logFailure("ProviderRegistry", ErrorCode.STORAGE_ERROR, it) }
            conversations.observeActive().collect { list ->
                _conversationList.value = list
                if (_selectedId.value == null && list.isNotEmpty()) selectConversation(list.first().id)
            }
        }
    }

    fun createConversation() {
        viewModelScope.launch {
            runCatching { conversations.createConversation("Новый диалог") }
                .onSuccess { selectConversation(it.id); _status.value = "Диалог создан." }
                .onFailure { logFailure("ConversationRepository", ErrorCode.STORAGE_ERROR, it); _status.value = "Не удалось создать диалог." }
        }
    }

    fun selectConversation(id: String) {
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
        viewModelScope.launch {
            _sending.value = true
            _status.value = "Подготовка запроса…"
            try {
                providerRegistry.restoreSavedProviders()
                val models: List<ModelInfo> = providerManager.listConfigs().flatMap { config ->
                    config.supportedModelIds.map { ModelInfo(config.providerId, it, it) }
                }
                if (models.isEmpty()) {
                    _status.value = "Нет подключённых LLM-провайдеров. Открой раздел «Модели», добавь API-адрес, модель и ключ, затем повтори отправку."
                    return@launch
                }
                _status.value = "Запрос отправлен через Orchestrator…"
                val result = orchestrator.processQuery(
                    conversationId = id, query = clean,
                    embeddingConfig = EmbeddingConfig(enabled = false, mode = EmbeddingMode.DISABLED,
                        localModelId = null, remoteProviderId = null, remoteModelId = null),
                    profile = userSettings.routeProfile(), availableModels = models,
                    modelTimeoutMs = userSettings.modelTimeoutMs()
                )
                val answer = result.report.finalResponse
                    ?: result.responses.firstOrNull { it.status.name == "SUCCESS" }?.rawText
                if (!result.report.finalResponse.isNullOrBlank()) {
                    _status.value = "Ответ получен и сохранён. Маршрут: " + result.route.mode.name
                } else if (!answer.isNullOrBlank()) {
                    conversations.appendMessage(id, result.requestId, "assistant", answer, System.currentTimeMillis())
                    _status.value = "Ответ модели получен. Итоговый аналитический отчёт не сформирован."
                } else {
                    val failures = result.responses.joinToString { it.providerId + ": " + it.status.name + (it.errorCode?.let { code -> " (" + code.name + ")" } ?: "") }
                    _status.value = "Модель не вернула ответ. " + failures
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                logFailure("ChatWorkspace", ErrorCode.UNKNOWN_ERROR, e)
                _status.value = "Ошибка отправки: " + (e::class.simpleName ?: "неизвестная ошибка")
            } finally { _sending.value = false }
        }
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
