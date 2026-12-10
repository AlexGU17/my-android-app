package com.horchestra.providers

import com.horchestra.data.ModelEntity
import com.horchestra.data.ProviderEntity
import com.horchestra.data.dao.ModelDao
import com.horchestra.data.dao.ProviderDao
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.providers.deepseek.DeepSeekProvider
import com.horchestra.providers.gigachat.GigaChatAuthenticationManager
import com.horchestra.providers.gigachat.GigaChatHttpClientFactory
import com.horchestra.providers.gigachat.GigaChatProvider
import com.horchestra.providers.openaicompatible.OpenAICompatibleProvider
import com.horchestra.providers.qwen.QwenProvider
import com.horchestra.providers.yandexgpt.YandexGptProvider
import com.horchestra.security.ProviderSecrets
import com.horchestra.security.SecurityManager
import okhttp3.OkHttpClient
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

data class ProviderRestoreResult(val restored: Int, val missingCredentials: Int, val invalidEntries: Int)

/** Persistent registry: metadata in Room, API keys and provider-specific secrets in Android Keystore. */
@Singleton
class ConfiguredProviderRegistry @Inject constructor(
    private val providerDao: ProviderDao,
    private val modelDao: ModelDao,
    private val providerManager: ProviderManager,
    private val securityManager: SecurityManager,
    private val httpClient: OkHttpClient,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String
) {
    suspend fun addOpenAiCompatible(providerId: String, displayName: String, endpoint: String, modelId: String, apiKey: String) {
        val normalized = validateEndpoint(endpoint)
        require(providerId.matches(Regex("[a-z0-9._-]{2,64}"))) { "Некорректный идентификатор провайдера." }
        require(modelId.isNotBlank()) { "Укажи идентификатор модели." }
        require(apiKey.isNotBlank()) { "Укажи API-ключ или токен." }
        val secretId = ProviderSecrets.openAiCompatibleSecretId(providerId)
        persistProvider(providerId, displayName, normalized, AuthType.API_KEY, listOf(modelId.trim()), secretId, apiKey) {
            OpenAICompatibleProvider(config(providerId, displayName, normalized, listOf(modelId.trim())), httpClient,
                errorLogManager, exceptionSanitizer, appVersion, ProviderSecrets.apiKeyProvider(securityManager, secretId))
        }
    }

    suspend fun addDeepSeek(apiKey: String, models: List<String>, endpoint: String = DEEPSEEK_ENDPOINT) {
        addApiKeyProvider(DEEPSEEK_ID, "DeepSeek", endpoint, models, apiKey, ProviderSecrets.DEEPSEEK_API_KEY) { cfg, key ->
            DeepSeekProvider(cfg, httpClient, errorLogManager, exceptionSanitizer, appVersion, key)
        }
    }

    suspend fun addQwen(apiKey: String, models: List<String>, endpoint: String) {
        addApiKeyProvider(QWEN_ID, "Qwen / DashScope", endpoint, models, apiKey, ProviderSecrets.QWEN_API_KEY) { cfg, key ->
            QwenProvider(cfg, httpClient, errorLogManager, exceptionSanitizer, appVersion, key)
        }
    }

    suspend fun addGigaChat(authorizationKey: String, models: List<String>, scope: String = GIGACHAT_SCOPE_PERS,
                            endpoint: String = GIGACHAT_ENDPOINT) {
        val normalized = validateEndpoint(endpoint)
        require(authorizationKey.isNotBlank()) { "Укажи Authorization Key GigaChat." }
        require(models.isNotEmpty()) { "Укажи хотя бы одну модель GigaChat." }
        require(scope in GIGACHAT_SCOPES) { "Недопустимый scope GigaChat." }
        val secretId = ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY
        val scopeId = ProviderSecrets.GIGACHAT_SCOPE
        securityManager.storeSecret(secretId, authorizationKey.trim())
        securityManager.storeSecret(scopeId, scope)
        try {
            saveMetadata(GIGACHAT_ID, "GigaChat", normalized, AuthType.OAUTH2, models)
            registerGigaChat(GIGACHAT_ID, "GigaChat", normalized, models, scope)
        } catch (error: Exception) {
            providerManager.unregister(GIGACHAT_ID)
            runCatching { modelDao.deleteForProvider(GIGACHAT_ID) }
            runCatching { providerDao.delete(GIGACHAT_ID) }
            runCatching { securityManager.deleteSecret(secretId) }
            runCatching { securityManager.deleteSecret(scopeId) }
            throw error
        }
    }

    suspend fun addYandexGpt(apiKey: String, folderId: String, models: List<String>,
                             endpoint: String = YANDEX_ENDPOINT) {
        val normalized = validateEndpoint(endpoint)
        require(apiKey.isNotBlank()) { "Укажи API-ключ Yandex Cloud." }
        require(folderId.isNotBlank()) { "Укажи Folder ID Yandex Cloud." }
        require(models.isNotEmpty()) { "Укажи хотя бы одну модель YandexGPT." }
        val secretId = ProviderSecrets.YANDEXGPT_API_KEY
        val folderSecretId = ProviderSecrets.YANDEXGPT_FOLDER_ID
        securityManager.storeSecret(secretId, apiKey.trim())
        securityManager.storeSecret(folderSecretId, folderId.trim())
        try {
            saveMetadata(YANDEX_ID, "YandexGPT", normalized, AuthType.API_KEY, models)
            registerYandex(YANDEX_ID, "YandexGPT", normalized, models, folderId.trim())
        } catch (error: Exception) {
            providerManager.unregister(YANDEX_ID)
            runCatching { modelDao.deleteForProvider(YANDEX_ID) }
            runCatching { providerDao.delete(YANDEX_ID) }
            runCatching { securityManager.deleteSecret(secretId) }
            runCatching { securityManager.deleteSecret(folderSecretId) }
            throw error
        }
    }

    private suspend fun addApiKeyProvider(
        id: String, name: String, endpoint: String, models: List<String>, apiKey: String, secretId: String,
        factory: (ProviderConfig, suspend () -> String) -> LLMProvider
    ) {
        val normalized = validateEndpoint(endpoint)
        require(models.isNotEmpty()) { "Укажи хотя бы одну модель." }
        require(models.none { it.isBlank() }) { "ID моделей не должны быть пустыми." }
        val cfg = config(id, name, normalized, models)
        // API key is passed in only for this call and never written to Room.
        val keyProvider: suspend () -> String = { securityManager.getSecret(secretId)
            ?: throw ProviderSecrets.SecretNotConfiguredException(secretId) }
        val providerFactory = { factory(cfg, keyProvider) }
        persistProvider(id, name, normalized, AuthType.API_KEY, models, secretId, apiKey, providerFactory)
    }

    private suspend fun persistProvider(
        id: String, name: String, endpoint: String, authType: AuthType, models: List<String>,
        secretId: String, secretValue: String?, factory: () -> LLMProvider
    ) {
        require(models.isNotEmpty() && models.none { it.isBlank() }) { "Укажи корректные ID моделей." }
        if (secretValue != null) securityManager.storeSecret(secretId, secretValue.trim())
        try {
            saveMetadata(id, name, endpoint, authType, models)
            providerManager.register(factory(), config(id, name, endpoint, models))
        } catch (error: Exception) {
            providerManager.unregister(id)
            runCatching { modelDao.deleteForProvider(id) }
            runCatching { providerDao.delete(id) }
            if (secretValue != null) runCatching { securityManager.deleteSecret(secretId) }
            throw error
        }
    }

    private suspend fun saveMetadata(id: String, name: String, endpoint: String, authType: AuthType, models: List<String>) {
        providerDao.upsert(ProviderEntity(id, name.trim().ifBlank { id }, endpoint, authType.name, ConnectionState.UNKNOWN.name))
        modelDao.deleteForProvider(id)
        modelDao.upsertAll(models.distinct().map { model ->
            ModelEntity("$id:$model", id, model, model)
        })
    }

    suspend fun restoreSavedProviders(): ProviderRestoreResult {
        var restored = 0
        var missingCredentials = 0
        var invalidEntries = 0
        providerDao.getAllForRegistry().forEach { entity ->
            try {
                val models = modelDao.getForProvider(entity.providerId).map { it.modelId }
                if (models.isEmpty()) { invalidEntries++; return@forEach }
                val secretIds = when (entity.providerId) {
                    DEEPSEEK_ID -> listOf(ProviderSecrets.DEEPSEEK_API_KEY)
                    QWEN_ID -> listOf(ProviderSecrets.QWEN_API_KEY)
                    GIGACHAT_ID -> listOf(ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY, ProviderSecrets.GIGACHAT_SCOPE)
                    YANDEX_ID -> listOf(ProviderSecrets.YANDEXGPT_API_KEY, ProviderSecrets.YANDEXGPT_FOLDER_ID)
                    else -> listOf(ProviderSecrets.openAiCompatibleSecretId(entity.providerId))
                }
                if (secretIds.any { securityManager.getSecret(it).isNullOrBlank() }) {
                    missingCredentials++
                    return@forEach
                }
                when (entity.providerId) {
                    DEEPSEEK_ID -> registerDeepSeek(entity.providerId, entity.displayName, entity.endpoint, models)
                    QWEN_ID -> registerQwen(entity.providerId, entity.displayName, entity.endpoint, models)
                    GIGACHAT_ID -> registerGigaChat(entity.providerId, entity.displayName, entity.endpoint, models,
                        securityManager.getSecret(ProviderSecrets.GIGACHAT_SCOPE) ?: GIGACHAT_SCOPE_PERS)
                    YANDEX_ID -> registerYandex(entity.providerId, entity.displayName, entity.endpoint, models,
                        securityManager.getSecret(ProviderSecrets.YANDEXGPT_FOLDER_ID)!!)
                    else -> {
                        val secretId = ProviderSecrets.openAiCompatibleSecretId(entity.providerId)
                        providerManager.register(OpenAICompatibleProvider(
                            config(entity.providerId, entity.displayName, entity.endpoint, models), httpClient,
                            errorLogManager, exceptionSanitizer, appVersion,
                            ProviderSecrets.apiKeyProvider(securityManager, secretId)
                        ), config(entity.providerId, entity.displayName, entity.endpoint, models))
                    }
                }
                restored++
            } catch (_: Exception) { invalidEntries++ }
        }
        return ProviderRestoreResult(restored, missingCredentials, invalidEntries)
    }

    suspend fun testConnection(providerId: String): ConnectionResult? = providerManager.testConnection(providerId)

    suspend fun removeProvider(providerId: String) {
        modelDao.deleteForProvider(providerId)
        providerDao.delete(providerId)
        providerManager.unregister(providerId)
        val secretIds = when (providerId) {
            DEEPSEEK_ID -> listOf(ProviderSecrets.DEEPSEEK_API_KEY)
            QWEN_ID -> listOf(ProviderSecrets.QWEN_API_KEY)
            GIGACHAT_ID -> listOf(ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY, ProviderSecrets.GIGACHAT_SCOPE)
            YANDEX_ID -> listOf(ProviderSecrets.YANDEXGPT_API_KEY, ProviderSecrets.YANDEXGPT_FOLDER_ID)
            else -> listOf(ProviderSecrets.openAiCompatibleSecretId(providerId))
        }
        secretIds.forEach { securityManager.deleteSecret(it) }
    }

    private fun registerDeepSeek(id: String, name: String, endpoint: String, models: List<String>) {
        val cfg = config(id, name, endpoint, models)
        providerManager.register(DeepSeekProvider(cfg, httpClient, errorLogManager, exceptionSanitizer, appVersion,
            ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.DEEPSEEK_API_KEY)), cfg)
    }

    private fun registerQwen(id: String, name: String, endpoint: String, models: List<String>) {
        val cfg = config(id, name, endpoint, models)
        providerManager.register(QwenProvider(cfg, httpClient, errorLogManager, exceptionSanitizer, appVersion,
            ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.QWEN_API_KEY)), cfg)
    }

    private fun registerGigaChat(id: String, name: String, endpoint: String, models: List<String>, scope: String) {
        val cfg = config(id, name, endpoint, models, AuthType.OAUTH2, GigaChatProvider.defaultParameterRanges())
        val client = GigaChatHttpClientFactory.create(null)
        val auth = GigaChatAuthenticationManager(client, GIGACHAT_OAUTH_ENDPOINT, scope,
            ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY))
        providerManager.register(GigaChatProvider(cfg, client, auth, errorLogManager, exceptionSanitizer, appVersion), cfg)
    }

    private fun registerYandex(id: String, name: String, endpoint: String, models: List<String>, folderId: String) {
        val cfg = config(id, name, endpoint, models, AuthType.API_KEY, YandexGptProvider.defaultParameterRanges())
        providerManager.register(YandexGptProvider(cfg, httpClient, errorLogManager, exceptionSanitizer, appVersion,
            folderId, ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.YANDEXGPT_API_KEY)), cfg)
    }

    private fun config(id: String, name: String, endpoint: String, models: List<String>,
                       authType: AuthType = AuthType.API_KEY,
                       ranges: SupportedParameterRanges = SupportedParameterRanges(
                           temperatureRange = 0.0..2.0, topPRange = 0.0..1.0,
                           maxOutputTokensRange = 1..128_000, supportsStopSequences = true
                       )) = ProviderConfig(
        providerId = id, displayName = name.trim().ifBlank { id }, endpoint = endpoint,
        authType = authType, supportedModelIds = models, connectionState = ConnectionState.UNKNOWN,
        supportedParameterRanges = ranges
    )

    private fun validateEndpoint(value: String): String {
        val normalized = value.trim().trimEnd('/')
        val uri = URI(normalized)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank()) {
            "Для внешнего API требуется корректный HTTPS endpoint."
        }
        return normalized
    }

    companion object {
        const val DEEPSEEK_ID = "deepseek"
        const val QWEN_ID = "qwen"
        const val GIGACHAT_ID = "gigachat"
        const val YANDEX_ID = "yandexgpt"
        const val DEEPSEEK_ENDPOINT = "https://api.deepseek.com"
        const val QWEN_ENDPOINT = "https://dashscope-intl.aliyuncs.com"
        const val GIGACHAT_ENDPOINT = "https://api.giga.chat"
        const val GIGACHAT_OAUTH_ENDPOINT = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"
        const val GIGACHAT_SCOPE_PERS = "GIGACHAT_API_PERS"
        const val YANDEX_ENDPOINT = "https://llm.api.cloud.yandex.net"
        val GIGACHAT_SCOPES = setOf("GIGACHAT_API_PERS", "GIGACHAT_API_B2B", "GIGACHAT_API_CORP")
    }
}
