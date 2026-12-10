package com.horchestra.presentation.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.data.repository.ConversationRepository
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
    private val conversations: ConversationRepository
) : ViewModel() {
    private val _conversationList = MutableStateFlow<List<ConversationEntity>>(emptyList())
    val conversationList: StateFlow<List<ConversationEntity>> = _conversationList.asStateFlow()

    private val _messages = MutableStateFlow<List<ConversationMessageEntity>>(emptyList())
    val messages: StateFlow<List<ConversationMessageEntity>> = _messages.asStateFlow()

    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId.asStateFlow()

    private val _status = MutableStateFlow<String?>(null)
    private var messagesJob: Job? = null
    val status: StateFlow<String?> = _status.asStateFlow()

    init {
        viewModelScope.launch {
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
            _status.value = "Диалог создан. Для генерации ответов необходимо настроить LLM-провайдера."
        }
    }

    fun selectConversation(id: String) {
        _selectedId.value = id
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            conversations.observeMessages(id).collect { _messages.value = it }
        }
    }

    fun sendLocalMessage(text: String) {
        val clean = text.trim()
        val id = _selectedId.value
        if (clean.isEmpty() || id == null) return
        viewModelScope.launch {
            conversations.appendMessage(
                conversationId = id,
                requestId = null,
                role = "user",
                content = clean,
                createdAt = System.currentTimeMillis()
            )
            _status.value = "Сообщение сохранено в истории. Ответ модели пока недоступен: подключение LLM-провайдеров в интерфейсе ещё не реализовано."
        }
    }

    fun clearStatus() {
        _status.value = null
    }
}
