package com.horchestra.hods.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.hods.data.GitConnectionEntity
import com.horchestra.hods.data.repository.GitConnectionRepository
import com.horchestra.hods.git.GitPlatformType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Per-connection состояние проверки — отдельно от самого списка, чтобы
 * "идёт проверка" не требовало перезагружать весь список подключений.
 */
sealed class ConnectionTestState {
    object Idle : ConnectionTestState()
    object Testing : ConnectionTestState()
    data class Done(val success: Boolean, val message: String?) : ConnectionTestState()
}

data class AddConnectionFormState(
    val platformType: GitPlatformType = GitPlatformType.GITHUB,
    val serverUrl: String = defaultServerUrl(GitPlatformType.GITHUB),
    val accountName: String = "",
    val token: String = "",
    val isSubmitting: Boolean = false,
    val error: String? = null
) {
    companion object {
        /** Разумные значения по умолчанию — пользователь может переопределить (self-hosted GitLab/Gitea). */
        fun defaultServerUrl(platform: GitPlatformType): String = when (platform) {
            GitPlatformType.GITHUB -> "https://api.github.com"
            GitPlatformType.GITLAB -> "https://gitlab.com/api/v4"
            GitPlatformType.GITEA -> ""
        }
    }
}

@HiltViewModel
class GitConnectionViewModel @Inject constructor(
    private val repository: GitConnectionRepository
) : ViewModel() {

    val connections: StateFlow<List<GitConnectionEntity>> = repository.observeConnections()
        .catch { emit(emptyList()) } // список подключений не должен падать на ошибке — пустой список лучше, чем краш экрана
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _testStates = MutableStateFlow<Map<String, ConnectionTestState>>(emptyMap())
    val testStates: StateFlow<Map<String, ConnectionTestState>> = _testStates

    private val _formState = MutableStateFlow(AddConnectionFormState())
    val formState: StateFlow<AddConnectionFormState> = _formState

    fun onPlatformSelected(platform: GitPlatformType) {
        _formState.value = _formState.value.copy(
            platformType = platform,
            serverUrl = AddConnectionFormState.defaultServerUrl(platform)
        )
    }

    fun onServerUrlChanged(value: String) {
        _formState.value = _formState.value.copy(serverUrl = value)
    }

    fun onAccountNameChanged(value: String) {
        _formState.value = _formState.value.copy(accountName = value)
    }

    fun onTokenChanged(value: String) {
        _formState.value = _formState.value.copy(token = value)
    }

    fun submitNewConnection(onDone: () -> Unit) {
        val form = _formState.value
        if (form.serverUrl.isBlank()) {
            _formState.value = form.copy(error = "Укажите адрес сервера")
            return
        }
        if (form.token.isBlank()) {
            _formState.value = form.copy(error = "Укажите токен доступа")
            return
        }
        _formState.value = form.copy(isSubmitting = true, error = null)
        viewModelScope.launch {
            try {
                val connection = repository.createConnection(
                    platformType = form.platformType,
                    serverUrl = form.serverUrl.trimEnd('/'),
                    accountName = form.accountName.ifBlank { null },
                    token = form.token
                )
                _formState.value = AddConnectionFormState() // сброс формы после успеха
                testConnection(connection.id) // сразу проверяем — иначе непонятно, рабочий ли токен
                onDone()
            } catch (e: Exception) {
                _formState.value = form.copy(isSubmitting = false, error = "Не удалось сохранить подключение: ${e.message}")
            }
        }
    }

    fun testConnection(connectionId: String) {
        _testStates.value = _testStates.value + (connectionId to ConnectionTestState.Testing)
        viewModelScope.launch {
            val result = try {
                repository.testConnection(connectionId)
            } catch (e: Exception) {
                com.horchestra.hods.git.GitConnectionTestResult(success = false, message = e.message)
            }
            _testStates.value = _testStates.value + (connectionId to ConnectionTestState.Done(result.success, result.message))
        }
    }

    fun deleteConnection(connectionId: String) {
        viewModelScope.launch {
            repository.deleteConnection(connectionId)
            _testStates.value = _testStates.value - connectionId
        }
    }
}
