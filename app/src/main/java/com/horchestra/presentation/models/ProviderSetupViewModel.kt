package com.horchestra.presentation.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.providers.ConfiguredProviderRegistry
import com.horchestra.providers.ProviderManager
import com.horchestra.providers.gigachat.GigaChatCertificateStore
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class ProviderSetupViewModel @Inject constructor(
    private val registry: ConfiguredProviderRegistry,
    private val providerManager: ProviderManager,
    private val errorLogs: ErrorLogManager,
    private val appVersion: String,
    private val gigaChatCertificateStore: GigaChatCertificateStore
) : ViewModel() {
    private val _status = MutableStateFlow("Загружаю сохранённые подключения…")
    val status: StateFlow<String> = _status.asStateFlow()
    private val _providers = MutableStateFlow<List<String>>(emptyList())
    val providers: StateFlow<List<String>> = _providers.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _testing = MutableStateFlow<String?>(null)
    val testing: StateFlow<String?> = _testing.asStateFlow()
    private val _connectionChecks = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val connectionChecks: StateFlow<Map<String, Boolean>> = _connectionChecks.asStateFlow()
    private val _certificateStatus = MutableStateFlow(if (gigaChatCertificateStore.isInstalled()) "Корневой сертификат GigaChat установлен." else "Корневой сертификат GigaChat не импортирован.")
    val certificateStatus: StateFlow<String> = _certificateStatus.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { registry.restoreSavedProviders() }
                .onSuccess { result ->
                    refresh()
                    _status.value = when {
                        result.storedProviders == 0 -> "В Room не найдено сохранённых подключений. Проверьте прежнюю базу приложения; повторно устанавливать APK пока не нужно."
                        result.missingCredentials > 0 -> "В Room: ${result.storedProviders}, восстановлено: ${result.restored}. Для ${result.missingCredentials} подключений требуется проверить сохранённые ключи."
                        result.invalidEntries > 0 -> "В Room: ${result.storedProviders}, восстановлено: ${result.restored}. Некорректных записей: ${result.invalidEntries}; без моделей: ${result.providersWithoutModels}."
                        else -> "Восстановлено подключений: ${result.restored}."
                    }
                }
                .onFailure { logFailure(it); _status.value = "Не удалось восстановить подключения: " + it::class.simpleName }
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
                logFailure(it)
                _status.value = "Не удалось сохранить провайдера: " + it::class.simpleName
            }
            _saving.value = false
        }
    }


    fun addOpenAi(apiKey: String, models: String, endpoint: String) = saveProvider("OpenAI") {
        registry.addOpenAi(apiKey, parseModels(models), endpoint)
    }

    fun addDeepSeek(apiKey: String, models: String, endpoint: String) = saveProvider("DeepSeek") {
        registry.addDeepSeek(apiKey, parseModels(models), endpoint)
    }

    fun addQwen(apiKey: String, models: String, endpoint: String) = saveProvider("Qwen") {
        registry.addQwen(apiKey, parseModels(models), endpoint)
    }

    fun addGigaChat(authorizationKey: String, models: String, scope: String, endpoint: String) = saveProvider("GigaChat") {
        registry.addGigaChat(authorizationKey, parseModels(models), scope, endpoint)
    }

    fun addYandexGpt(apiKey: String, folderId: String, models: String, endpoint: String) = saveProvider("YandexGPT") {
        registry.addYandexGpt(apiKey, folderId, parseModels(models), endpoint)
    }

    private fun parseModels(value: String): List<String> =
        value.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun saveProvider(label: String, action: suspend () -> Unit) {
        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true
            try {
                action()
                refresh()
                _status.value = "$label подключён. Секрет сохранён в Android Keystore."
            } catch (error: Exception) {
                logFailure(error)
                _status.value = "Не удалось подключить $label: ${error::class.simpleName}"
            } finally {
                _saving.value = false
            }
        }
    }


    fun importGigaChatCertificate(bytes: ByteArray) {
        viewModelScope.launch {
            runCatching {
                gigaChatCertificateStore.install(bytes)
                registry.restoreSavedProviders() // Rebuilds the GigaChat client with the newly imported CA.
                refresh()
            }
                .onSuccess { _certificateStatus.value = "Корневой сертификат GigaChat проверен и сохранён. Сохранённое подключение перезапущено с новым TLS-хранилищем." }
                .onFailure { _certificateStatus.value = "Сертификат не принят: ${it.message ?: it::class.simpleName}" }
        }
    }

    fun removeGigaChatCertificate() {
        runCatching {
            gigaChatCertificateStore.remove()
            viewModelScope.launch { registry.restoreSavedProviders(); refresh() }
        }
            .onSuccess { _certificateStatus.value = "Дополнительный сертификат удалён. GigaChat будет использовать системное хранилище Android." }
            .onFailure { _certificateStatus.value = "Не удалось удалить сертификат." }
    }

    fun recoverProvider(providerId: String, replacementKey: String, onComplete: (Boolean) -> Unit = {}) {
        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true
            try {
                registry.replaceCredential(providerId, replacementKey)
                refresh()
                _status.value = "Ключ обновлён. Сохранённая конфигурация и список моделей провайдера сохранены."
                onComplete(true)
            } catch (error: Exception) {
                logFailure(error)
                _status.value = "Не удалось восстановить подключение: ${error.message ?: error::class.simpleName}"
                onComplete(false)
            } finally {
                _saving.value = false
            }
        }
    }

    fun testConnection(providerId: String) { viewModelScope.launch {
        _testing.value = providerId
        _connectionChecks.value = _connectionChecks.value - providerId
        try {
            val result = registry.testConnection(providerId)
            val success = result?.success == true
            _connectionChecks.value = _connectionChecks.value + (providerId to success)
            _status.value = when {
                result == null -> "Провайдер не зарегистрирован или ключ не восстановлен."
                result.success -> "Проверка подключения успешна: $providerId"
                providerId == "gigachat" && result.errorCode == ErrorCode.PROVIDER_UNAVAILABLE ->
                    "GigaChat не прошёл проверку. Откройте «Диагностика»: если stage=oauth_tls_trust, проверьте дату/время устройства и импортируйте официальный корневой CA-сертификат в настройках GigaChat."
                else -> "Проверка не пройдена: ${result.errorCode?.name ?: "ошибка провайдера"}"
            }
        } catch (error: Exception) {
            _connectionChecks.value = _connectionChecks.value + (providerId to false)
            logFailure(error)
            _status.value = "Ошибка проверки: ${error::class.simpleName}"
        } finally {
            _testing.value = null
        }
    } }

    fun removeProvider(providerId: String) { viewModelScope.launch {
        runCatching { registry.removeProvider(providerId) }
            .onSuccess { refresh(); _status.value = "Подключение удалено вместе с зашифрованным ключом." }
            .onFailure { logFailure(it); _status.value = "Не удалось удалить подключение." }
    } }

    private suspend fun refresh() {
        _providers.value = registry.getSavedProviderSummaries().map { summary ->
            "${summary.providerId}|${summary.displayName} — ${summary.modelIds.joinToString()} • ${summary.status}"
        }
    }

    private fun logFailure(error: Throwable) {
        errorLogs.log(LogEntry(
            id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(),
            level = LogLevel.ERROR, errorCode = ErrorCode.STORAGE_ERROR, component = "ProviderSetup",
            message = ErrorCode.STORAGE_ERROR.name, exceptionClass = error::class.qualifiedName,
            sanitizedExceptionMessage = error.message, appVersion = appVersion,
            relatedToUserOperation = true
        ))
    }
}
