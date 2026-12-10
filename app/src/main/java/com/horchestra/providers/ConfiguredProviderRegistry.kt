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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

data class ProviderRestoreResult(val restored: Int, val missingCredentials: Int, val invalidEntries: Int)

enum class ManagedProviderType { OPENAI_COMPATIBLE, DEEPSEEK, QWEN, GIGACHAT, YANDEXGPT }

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
    private val appVersion: String
) {
    suspend fun addOpenAiCompatible(providerId: String, displayName: String, endpoint: String, modelId: String, apiKey: String) {
        validateCommon(providerId, endpoint, modelId, apiKey)
        saveAndRegister(providerId, displayName, endpoint.trim().trimEnd('/'), modelId.trim(),
            ProviderSecrets.openAiCompatibleSecretId(providerId), apiKey, ManagedProviderType.OPENAI_COMPATIBLE, null)
    }

    suspend fun addDeepSeek(apiKey: String, modelId: String = "deepseek-flash") {
        addApiKeyProvider("deepseek", "DeepSeek", "https://api.deepseek.com", modelId, apiKey,
            ProviderSecrets.DEEPSEEK_API_KEY, ManagedProviderType.DEEPSEEK)
    }

    suspend fun addQwen(apiKey: String, modelId: String, endpoint: String = "https://dashscope.aliyuncs.com") {
        addApiKeyProvider("qwen", "Qwen / Alibaba Model Studio", endpoint, modelId, apiKey,
            ProviderSecrets.QWEN_API_KEY, ManagedProviderType.QWEN)
    }

    suspend fun addGigaChat(authorizationKey: String, modelId: String, scope: String = "GIGACHAT_API_PERS") {
        require(scope in setOf("GIGACHAT_API_PERS", "GIGACHAT_API_B2B", "GIGACHAT_API_CORP")) { "Недопустимый scope GigaChat." }
        require(modelId.isNotBlank()) { "Укажи идентификатор модели GigaChat." }
        require(authorizationKey.isNotBlank()) { "Укажи Authorization key GigaChat." }
        val metadata = buildJsonObject { put("type", ManagedProviderType.GIGACHAT.name); put("scope", scope) }.toString()
        saveAndRegister("gigachat", "GigaChat", "https://api.giga.chat", modelId.trim(),
            ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY, authorizationKey.trim(), ManagedProviderType.GIGACHAT, metadata)
    }

    suspend fun addYandexGpt(apiKey: String, folderId: String, modelId: String = "yandexgpt/latest") {
        require(folderId.matches(Regex("[a-z0-9]{5,64}"))) { "Проверь ID каталога Yandex Cloud." }
        require(modelId.isNotBlank()) { "Укажи модель YandexGPT." }
        val metadata = buildJsonObject { put("type", ManagedProviderType.YANDEXGPT.name); put("folderId", folderId) }.toString()
        saveAndRegister("yandexgpt", "YandexGPT", "https://ai.api.cloud.yandex.net", modelId.trim(),
            ProviderSecrets.YANDEXGPT_API_KEY, apiKey, ManagedProviderType.YANDEXGPT, metadata, folderId)
    }

    private suspend fun addApiKeyProvider(
        id: String, name: String, endpoint: String, model: String, key: String, secretId: String, type: ManagedProviderType
    ) {
        validateCommon(id, endpoint, model, key)
        val metadata = buildJsonObject { put("type", type.name) }.toString()
        saveAndRegister(id, name, endpoint.trim().trimEnd('/'), model.trim(), secretId, key.trim(), type, metadata)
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
        id: String, name: String, endpoint: String, model: String, secretId: String, secret: String,
        type: ManagedProviderType, metadata: String?, folderId: String? = null
    ) {
        securityManager.storeSecret(secretId, secret)
        try {
            val config = config(id, name, endpoint, listOf(model), type)
            providerDao.upsert(ProviderEntity(id, name, endpoint, config.authType.name, config.connectionState.name, metadata))
            modelDao.deleteForProvider(id)
            modelDao.upsertAll(listOf(ModelEntity("$id:$model", id, model, model)))
            register(config, secretId, type, metadata, folderId)
        } catch (error: Exception) {
            providerManager.unregister(id)
            runCatching { modelDao.deleteForProvider(id) }
            runCatching { providerDao.delete(id) }
            runCatching { securityManager.deleteSecret(secretId) }
            throw error
        }
    }

    suspend fun restoreSavedProviders(): ProviderRestoreResult {
        var restored = 0
        var missingCredentials = 0
        var invalidEntries = 0
        providerDao.getAllForRegistry().forEach { entity ->
            try {
                val models = modelDao.getForProvider(entity.providerId).map { it.modelId }
                if (models.isEmpty()) { invalidEntries++; return@forEach }
                val meta = entity.metadataJson?.let { Json.parseToJsonElement(it).jsonObject }
                val type = meta?.get("type")?.jsonPrimitive?.content
                    ?.let { runCatching { ManagedProviderType.valueOf(it) }.getOrNull() }
                    ?: ManagedProviderType.OPENAI_COMPATIBLE
                val secretId = secretIdFor(type, entity.providerId)
                if (securityManager.getSecret(secretId).isNullOrBlank()) { missingCredentials++; return@forEach }
                val folder = meta?.get("folderId")?.jsonPrimitive?.content
                val config = config(entity.providerId, entity.displayName, entity.endpoint, models, type)
                register(config, secretId, type, entity.metadataJson, folder)
                restored++
            } catch (_: Exception) { invalidEntries++ }
        }
        return ProviderRestoreResult(restored, missingCredentials, invalidEntries)
    }

    suspend fun testConnection(providerId: String): ConnectionResult? = providerManager.testConnection(providerId)

    suspend fun removeProvider(providerId: String) {
        val entity = providerDao.getById(providerId)
        val type = entity?.metadataJson?.let { raw ->
            runCatching { ManagedProviderType.valueOf(Json.parseToJsonElement(raw).jsonObject["type"]!!.jsonPrimitive.content) }.getOrNull()
        } ?: ManagedProviderType.OPENAI_COMPATIBLE
        val secretId = secretIdFor(type, providerId)
        // Keep runtime registration until persistent cleanup succeeds.
        modelDao.deleteForProvider(providerId)
        providerDao.delete(providerId)
        securityManager.deleteSecret(secretId)
        providerManager.unregister(providerId)
    }

    private fun secretIdFor(type: ManagedProviderType, id: String): String = when (type) {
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
                ManagedProviderType.OPENAI_COMPATIBLE -> SupportedParameterRanges(0.0..2.0, 0.0..1.0, 1..128_000, true)
            })

    private fun register(config: ProviderConfig, secretId: String, type: ManagedProviderType, metadata: String?, folderId: String? = null) {
        val secret = ProviderSecrets.apiKeyProvider(securityManager, secretId)
        val provider: LLMProvider = when (type) {
            ManagedProviderType.OPENAI_COMPATIBLE -> OpenAICompatibleProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.DEEPSEEK -> DeepSeekProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.QWEN -> QwenProvider(config, httpClient, errorLogManager, exceptionSanitizer, appVersion, secret)
            ManagedProviderType.GIGACHAT -> {
                val scope = metadata?.let { Json.parseToJsonElement(it).jsonObject["scope"]?.jsonPrimitive?.content }
                    ?: "GIGACHAT_API_PERS"
                val auth = GigaChatAuthenticationManager(
                    GigaChatHttpClientFactory.create(null),
                    "https://ngw.devices.sberbank.ru:9443/api/v2/oauth", scope, secret
                )
                GigaChatProvider(config, GigaChatHttpClientFactory.create(null), auth, errorLogManager, exceptionSanitizer, appVersion)
            }
            ManagedProviderType.YANDEXGPT -> YandexGptProvider(
                config, httpClient, errorLogManager, exceptionSanitizer, appVersion,
                folderId ?: error("Не задан folderId YandexGPT"), secret
            )
        }
        providerManager.register(provider, config)
    }
}
