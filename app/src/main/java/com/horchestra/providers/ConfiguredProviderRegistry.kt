package com.horchestra.providers

import com.horchestra.data.ModelEntity
import com.horchestra.data.ProviderEntity
import com.horchestra.data.dao.ModelDao
import com.horchestra.data.dao.ProviderDao
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.providers.deepseek.DeepSeekProvider
import com.horchestra.providers.gigachat.GigaChatCertificateStore
import com.horchestra.providers.gigachat.GigaChatAuthenticationManager
import com.horchestra.providers.gigachat.GigaChatHttpClientFactory
import com.horchestra.providers.gigachat.GigaChatProvider
import com.horchestra.providers.openaicompatible.OpenAICompatibleProvider
import com.horchestra.providers.openai.OpenAIProvider
import com.horchestra.providers.qwen.QwenProvider
import com.horchestra.providers.yandexgpt.YandexGptProvider
import com.horchestra.security.ProviderSecrets
import com.horchestra.security.SecurityManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ProviderSavedSummary(
    val providerId: String,
    val displayName: String,
    val modelIds: List<String>,
    val status: String
)

data class ProviderRestoreResult(
    val restored: Int,
    val missingCredentials: Int,
    val invalidEntries: Int,
    val storedProviders: Int = 0,
    val storedModels: Int = 0,
    val providersWithoutModels: Int = 0,
    val credentialsPresent: Int = 0,
    val credentialsUnreadable: Int = 0
)

enum class ManagedProviderType { OPENAI, OPENAI_COMPATIBLE, DEEPSEEK, QWEN, GIGACHAT, YANDEXGPT }

/** Persistent registry: metadata in Room, API keys only in Android Keystore. */
@Singleton
class ConfiguredProviderRegistry @Inject constructor(
    private val providerDao: ProviderDao,
    private val modelDao: ModelDao,
    private val providerManager: ProviderManager,
    private val securityManager: SecurityManager,
    private val httpClient: OkHttpClient,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String,
    private val gigaChatCertificateStore: GigaChatCertificateStore
) {
    private val restoreMutex = Mutex()

    suspend fun addOpenAiCompatible(providerId: String, displayName: String, endpoint: String, modelId: String, apiKey: String) {
        validateCommon(providerId, endpoint, modelId, apiKey)
        saveAndRegister(providerId, displayName, endpoint.trim().trimEnd('/'), listOf(modelId.trim()),
            ProviderSecrets.openAiCompatibleSecretId(providerId), apiKey, ManagedProviderType.OPENAI_COMPATIBLE, null)
    }

    suspend fun addOpenAi(apiKey: String, modelIds: List<String>, endpoint: String = "https://api.openai.com") {
        addApiKeyProvider("openai", "OpenAI", endpoint, modelIds, apiKey,
            ProviderSecrets.OPENAI_API_KEY, ManagedProviderType.OPENAI)
    }

    suspend fun addDeepSeek(apiKey: String, modelIds: List<String>, endpoint: String = "https://api.deepseek.com") {
        addApiKeyProvider("deepseek", "DeepSeek", endpoint, modelIds, apiKey,
            ProviderSecrets.DEEPSEEK_API_KEY, ManagedProviderType.DEEPSEEK)
    }

    suspend fun addQwen(apiKey: String, modelIds: List<String>, endpoint: String = "https://dashscope.aliyuncs.com") {
        addApiKeyProvider("qwen", "Qwen / Alibaba Model Studio", endpoint, modelIds, apiKey,
            ProviderSecrets.QWEN_API_KEY, ManagedProviderType.QWEN)
    }

    suspend fun addGigaChat(authorizationKey: String, modelIds: List<String>, scope: String = "GIGACHAT_API_PERS", endpoint: String = GigaChatAuthenticationManager.DEFAULT_API_ENDPOINT) {
        require(scope in setOf("GIGACHAT_API_PERS", "GIGACHAT_API_B2B", "GIGACHAT_API_CORP")) { "Недопустимый scope GigaChat." }
        validateCommon("gigachat", endpoint, modelIds.firstOrNull().orEmpty(), authorizationKey)
        val metadata = buildJsonObject { put("type", ManagedProviderType.GIGACHAT.name); put("scope", scope) }.toString()
        saveAndRegister("gigachat", "GigaChat", endpoint.trim().trimEnd('/'), modelIds, 
            ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY, authorizationKey.trim(), ManagedProviderType.GIGACHAT, metadata)
    }

    suspend fun addYandexGpt(apiKey: String, folderId: String, modelIds: List<String>, endpoint: String = "https://ai.api.cloud.yandex.net") {
        require(folderId.matches(Regex("[a-z0-9]{5,64}"))) { "Проверь ID каталога Yandex Cloud." }
        validateCommon("yandexgpt", endpoint, modelIds.firstOrNull().orEmpty(), apiKey)
        val metadata = buildJsonObject { put("type", ManagedProviderType.YANDEXGPT.name); put("folderId", folderId) }.toString()
        saveAndRegister("yandexgpt", "YandexGPT", endpoint.trim().trimEnd('/'), modelIds,
            ProviderSecrets.YANDEXGPT_API_KEY, apiKey.trim(), ManagedProviderType.YANDEXGPT, metadata, folderId)
    }

    private suspend fun addApiKeyProvider(
        id: String, name: String, endpoint: String, models: List<String>, key: String, secretId: String, type: ManagedProviderType
    ) {
        require(models.isNotEmpty()) { "Укажи хотя бы одну модель." }
        validateCommon(id, endpoint, models.first(), key)
        val metadata = buildJsonObject { put("type", type.name) }.toString()
        saveAndRegister(id, name, endpoint.trim().trimEnd('/'), models.map { it.trim() }.distinct(), secretId, key.trim(), type, metadata)
    }

    private fun validateCommon(id: String, endpoint: String, model: String, key: String) {
        require(id.matches(Regex("[a-z0-9._-]{2,64}"))) { "Некорректный идентификатор провайдера." }
        val uri = URI(endpoint.trim())
        require(uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("10.0.2.2", "127.0.0.1", "localhost"))) {
            "Для внешнего сервера требуется HTTPS."
        }
        require(!uri.host.isNullOrBlank()) { "Укажи корректный адрес API." }
        require(model.isNotBlank()) { "Укажи идентификатор модели." }
        require(key.isNotBlank()) { "Укажи API-ключ или токен." }
    }

    private suspend fun saveAndRegister(
        id: String, name: String, endpoint: String, models: List<String>, secretId: String, secret: String,
        type: ManagedProviderType, metadata: String?, folderId: String? = null
    ) {
        require(models.isNotEmpty() && models.all { it.isNotBlank() }) { "Укажи корректные ID моделей." }
        // Snapshot the previous state so a failed edit cannot destroy a working provider.
        val previousProvider = providerDao.getById(id)
        val previousModels = modelDao.getForProvider(id)
        val previousHadSecret = securityManager.hasSecret(secretId)
        // Never overwrite a credential that exists but cannot be decrypted.
        // A null read can mean a lost/invalidated Keystore key, not an absent secret.
        // Explicit re-entry of a credential is the recovery path for an unreadable old ciphertext.
        val previousSecret = if (previousHadSecret) securityManager.getSecret(secretId) else null
        securityManager.storeSecret(secretId, secret)
        try {
            val config = config(id, name, endpoint, models, type)
            providerDao.replaceConfiguration(
                ProviderEntity(id, name, endpoint, config.authType.name, config.connectionState.name, metadata),
                models.distinct().map { ModelEntity("$id:$it", id, it, it) }
            )
            register(config, secretId, type, metadata, folderId)
        } catch (error: Exception) {
            providerManager.unregister(id)
            runCatching {
                if (previousProvider != null) {
                    providerDao.replaceConfiguration(previousProvider, previousModels)
                } else {
                    providerDao.deleteConfiguration(id)
                }
                if (previousHadSecret && previousSecret != null) securityManager.storeSecret(secretId, previousSecret)
                else if (!previousHadSecret) securityManager.deleteSecret(secretId)
                if (previousProvider != null && previousSecret != null) {
                    val oldMeta = previousProvider.metadataJson?.let { Json.parseToJsonElement(it).jsonObject }
                    val oldTypeName = oldMeta?.get("type")?.jsonPrimitive?.content
                    val oldType = oldTypeName?.let { ManagedProviderType.valueOf(it) } ?: ManagedProviderType.OPENAI_COMPATIBLE
                    val oldFolder = oldMeta?.get("folderId")?.jsonPrimitive?.content
                    val oldConfig = config(previousProvider.providerId, previousProvider.displayName,
                        previousProvider.endpoint, previousModels.map { it.modelId }, oldType)
                    register(oldConfig, secretId, oldType, previousProvider.metadataJson, oldFolder)
                }
            }
            throw error
        }
    }

    /**
     * Rebuilds the in-memory registry from Room. The mutex prevents the two
     * startup consumers (ChatWorkspace and ProviderSetup) from restoring the
     * same providers concurrently. Only aggregate counts are returned; no
     * credentials or secret identifiers are exposed.
     */
    suspend fun restoreSavedProviders(): ProviderRestoreResult = restoreMutex.withLock {
        var restored = 0
        var missingCredentials = 0
        var invalidEntries = 0
        var storedModels = 0
        var providersWithoutModels = 0
        var credentialsPresent = 0
        var credentialsUnreadable = 0

        val entities = providerDao.getAllForRegistry()
        entities.forEach { entity ->
            try {
                val models = modelDao.getForProvider(entity.providerId).map { it.modelId }
                storedModels += models.size
                if (models.isEmpty()) {
                    providersWithoutModels++
                    invalidEntries++
                    return@forEach
                }

                val meta = entity.metadataJson?.let { Json.parseToJsonElement(it).jsonObject }
                val storedType = meta?.get("type")?.jsonPrimitive?.content
                // Default only legacy entries with no type; never guess an explicit unknown type.
                val type = if (storedType == null) ManagedProviderType.OPENAI_COMPATIBLE
                    else runCatching { ManagedProviderType.valueOf(storedType) }.getOrNull()
                        ?: run { invalidEntries++; return@forEach }
                val secretId = secretIdFor(type, entity.providerId)
                if (!securityManager.hasSecret(secretId)) {
                    missingCredentials++
                    return@forEach
                }
                credentialsPresent++
                if (securityManager.getSecret(secretId).isNullOrBlank()) {
                    credentialsUnreadable++
                    missingCredentials++
                    return@forEach
                }

                val folder = meta?.get("folderId")?.jsonPrimitive?.content
                val config = config(entity.providerId, entity.displayName, entity.endpoint, models, type)
                register(config, secretId, type, entity.metadataJson, folder)
                restored++
            } catch (_: Exception) {
                invalidEntries++
            }
        }

        ProviderRestoreResult(
            restored = restored,
            missingCredentials = missingCredentials,
            invalidEntries = invalidEntries,
            storedProviders = entities.size,
            storedModels = storedModels,
            providersWithoutModels = providersWithoutModels,
            credentialsPresent = credentialsPresent,
            credentialsUnreadable = credentialsUnreadable
        )
    }

    /** Includes persisted providers even when their credential cannot be decrypted or registered. */
    suspend fun getSavedProviderSummaries(): List<ProviderSavedSummary> {
        val activeIds = providerManager.listConfigs().map { it.providerId }.toSet()
        return providerDao.getAllForRegistry().map { entity ->
            val modelIds = modelDao.getForProvider(entity.providerId).map { it.modelId }
            val secretId = secretIdForStoredProvider(entity)
            val state = when {
                secretId == null -> "Повреждена конфигурация"
                modelIds.isEmpty() -> "Нет моделей"
                !securityManager.hasSecret(secretId) -> "Требуется API-ключ"
                securityManager.getSecret(secretId).isNullOrBlank() -> "Ключ недоступен — повторно введите"
                entity.providerId in activeIds -> "Восстановлен"
                else -> "Не активирован — проверьте конфигурацию"
            }
            ProviderSavedSummary(entity.providerId, entity.displayName, modelIds, state)
        }
    }

    private fun secretIdForStoredProvider(entity: ProviderEntity): String? {
        val rawMetadata = entity.metadataJson
        val type = if (rawMetadata.isNullOrBlank()) {
            ManagedProviderType.OPENAI_COMPATIBLE
        } else {
            runCatching {
                val rawType = Json.parseToJsonElement(rawMetadata).jsonObject["type"]?.jsonPrimitive?.content
                if (rawType == null) ManagedProviderType.OPENAI_COMPATIBLE else ManagedProviderType.valueOf(rawType)
            }.getOrNull() ?: return null
        }
        return secretIdFor(type, entity.providerId)
    }

    /** Replaces only the credential for a persisted provider; Room metadata and models are untouched. */
    suspend fun replaceCredential(providerId: String, newSecret: String) {
        require(newSecret.isNotBlank()) { "Введите новый API-ключ." }
        val entity = providerDao.getById(providerId) ?: error("Сохранённый провайдер не найден.")
        val metadata = entity.metadataJson?.let { Json.parseToJsonElement(it).jsonObject }
        val storedType = metadata?.get("type")?.jsonPrimitive?.content
        val type = if (storedType == null) ManagedProviderType.OPENAI_COMPATIBLE
            else ManagedProviderType.valueOf(storedType)
        val secretId = secretIdFor(type, providerId)
        val models = modelDao.getForProvider(providerId).map { it.modelId }
        require(models.isNotEmpty()) { "У сохранённого провайдера отсутствует список моделей; конфигурация не изменена." }

        // Build and validate the provider before changing the persistent credential.
        // If registration fails, the previous unreadable/missing credential remains
        // untouched and the Room configuration is preserved.
        val folder = metadata?.get("folderId")?.jsonPrimitive?.content
        val providerConfig = config(providerId, entity.displayName, entity.endpoint, models, type)
        val candidateSecret = newSecret.trim()
        require(candidateSecret.isNotBlank()) { "Введите новый API-ключ." }

        // Provider adapters resolve the secret lazily. Probe the candidate by temporarily
        // installing it, register, and restore the old persisted value on failure.
        val previousSecret = securityManager.getSecret(secretId)
        securityManager.storeSecret(secretId, candidateSecret)
        try {
            register(providerConfig, secretId, type, entity.metadataJson, folder)
        } catch (error: Exception) {
            if (previousSecret != null) {
                runCatching { securityManager.storeSecret(secretId, previousSecret) }
            } else {
                runCatching { securityManager.deleteSecret(secretId) }
            }
            throw error
        }
    }

    suspend fun testConnection(providerId: String): ConnectionResult? = providerManager.testConnection(providerId)

    suspend fun removeProvider(providerId: String) {
        val entity = providerDao.getById(providerId)
        val type = entity?.metadataJson?.let { raw ->
            runCatching { ManagedProviderType.valueOf(Json.parseToJsonElement(raw).jsonObject["type"]!!.jsonPrimitive.content) }.getOrNull()
        } ?: ManagedProviderType.OPENAI_COMPATIBLE
        val secretId = secretIdFor(type, providerId)
        // Keep runtime registration until persistent cleanup succeeds.
        providerDao.deleteConfiguration(providerId)
        securityManager.deleteSecret(secretId)
        providerManager.unregister(providerId)
    }

    private fun secretIdFor(type: ManagedProviderType, id: String): String = when (type) {
        ManagedProviderType.OPENAI -> ProviderSecrets.OPENAI_API_KEY
        ManagedProviderType.OPENAI_COMPATIBLE -> ProviderSecrets.openAiCompatibleSecretId(id)
        ManagedProviderType.DEEPSEEK -> ProviderSecrets.DEEPSEEK_API_KEY
        ManagedProviderType.QWEN -> ProviderSecrets.QWEN_API_KEY
        ManagedProviderType.GIGACHAT -> ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY
        ManagedProviderType.YANDEXGPT -> ProviderSecrets.YANDEXGPT_API_KEY
    }

    private fun config(id: String, name: String, endpoint: String, models: List<String>, type: ManagedProviderType) =
        ProviderConfig(id, name, endpoint, if (type == ManagedProviderType.GIGACHAT) AuthType.OAUTH2 else AuthType.API_KEY,
            models, ConnectionState.UNKNOWN, when (type) {
                ManagedProviderType.GIGACHAT -> GigaChatProvider.defaultParameterRanges()
                ManagedProviderType.YANDEXGPT -> YandexGptProvider.defaultParameterRanges()
                ManagedProviderType.DEEPSEEK -> DeepSeekProvider.defaultParameterRanges()
                ManagedProviderType.QWEN -> QwenProvider.defaultParameterRanges()
                ManagedProviderType.OPENAI -> OpenAIProvider.defaultParameterRanges()
                ManagedProviderType.OPENAI_COMPATIBLE -> SupportedParameterRanges(0.0..2.0, 0.0..1.0, 1..128_000, true)
            })

    private fun register(config: ProviderConfig, secretId: String, type: ManagedProviderType, metadata: String?, folderId: String? = null) {
        val secret = ProviderSecrets.apiKeyProvider(securityManager, secretId)
        val provider: LLMProvider = when (type) {
            ManagedProviderType.OPENAI -> OpenAIProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.OPENAI_COMPATIBLE -> OpenAICompatibleProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.DEEPSEEK -> DeepSeekProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.QWEN -> QwenProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.GIGACHAT -> {
                val scope = metadata?.let { Json.parseToJsonElement(it).jsonObject["scope"]?.jsonPrimitive?.content }
                    ?: "GIGACHAT_API_PERS"
                val gigaClient = GigaChatHttpClientFactory.create(gigaChatCertificateStore.openInputStream())
                val auth = GigaChatAuthenticationManager(
                    gigaClient,
                    GigaChatAuthenticationManager.DEFAULT_OAUTH_ENDPOINT, scope, secret
                )
                GigaChatProvider(config, gigaClient, auth, errorLogManager, exceptionSanitizer, appVersion)
            }
            ManagedProviderType.YANDEXGPT -> YandexGptProvider(
                config, httpClient, errorLogManager, exceptionSanitizer, appVersion,
                folderId ?: error("Не задан folderId YandexGPT"), secret
            )
        }
        providerManager.register(provider, config)
    }
}
