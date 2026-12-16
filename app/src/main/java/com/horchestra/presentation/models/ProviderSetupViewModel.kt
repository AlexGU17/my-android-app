package com.horchestra.presentation.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.providers.ConfiguredProviderRegistry
import com.horchestra.providers.ProviderManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class ProviderSetupViewModel @Inject constructor(
    private val registry: ConfiguredProviderRegistry,
    private val providerManager: ProviderManager
) : ViewModel() {
    private val _status = MutableStateFlow("Загружаю сохранённые подключения…")
    val status: StateFlow<String> = _status.asStateFlow()
    private val _providers = MutableStateFlow<List<String>>(emptyList())
    val providers: StateFlow<List<String>> = _providers.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { registry.restoreSavedProviders() }
                .onSuccess { refresh(); _status.value = if (_providers.value.isEmpty()) "Провайдеры ещё не добавлены." else "Подключения восстановлены." }
                .onFailure { _status.value = "Не удалось восстановить подключения: " + (it.message ?: "ошибка") }
        }
    }

    fun addOpenAiCompatible(name: String, endpoint: String, model: String, key: String) {
        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true
            runCatching {
                val id = name.trim().lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-').ifBlank { "custom-api" }
                registry.addOpenAiCompatible(id, name, endpoint, model, key)
            }.onSuccess {
                refresh()
                _status.value = "Провайдер сохранён. API-ключ зашифрован Android Keystore. Можно отправить тестовое сообщение в разделе «Чаты»."
            }.onFailure {
                _status.value = it.message ?: "Не удалось сохранить провайдера."
            }
            _saving.value = false
        }
    }

    private fun refresh() {
        _providers.value = providerManager.listConfigs().map { it.displayName + " — " + it.supportedModelIds.joinToString() }
    }
}
