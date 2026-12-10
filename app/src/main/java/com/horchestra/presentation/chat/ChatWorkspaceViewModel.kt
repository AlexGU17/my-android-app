package com.horchestra.presentation.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.application.Orchestrator
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.data.repository.ConversationRepository
import com.horchestra.domain.EmbeddingMode
import com.horchestra.domain.RouteProfile
import com.horchestra.embedding.api.EmbeddingConfig
import com.horchestra.providers.ConfiguredProviderRegistry
import com.horchestra.providers.ModelInfo
import com.horchestra.providers.ProviderManager
import dagger.hilt.android.lifecycle.HiltViewModel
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
    private val providerManager: ProviderManager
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
            conversations.observeActive().collect { list ->
                _conversationList.value = list
                if (_selectedId.value == null && list.isNotEmpty()) selectConversation(list.first().id)
            }
        }
    }

    fun createConversation() {
        viewModelScope.launch {
            val created = conversations.createConversation("Новый диалог")
            selectConversation(created.id)
            _status.value = "Диалог создан."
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
                    conversationId = id,
                    query = clean,
                    embeddingConfig = EmbeddingConfig(
                        enabled = false,
                        mode = EmbeddingMode.DISABLED,
                        localModelId = null,
                        remoteProviderId = null,
                        remoteModelId = null
                    ),
                    profile = RouteProfile.ECONOMY,
                    availableModels = models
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
            } catch (e: Exception) {
                _status.value = "Ошибка отправки: " + (e.message ?: e::class.simpleName.orEmpty())
            } finally {
                _sending.value = false
            }
        }
    }
}
