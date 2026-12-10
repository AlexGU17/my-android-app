package com.horchestra.providers

import com.horchestra.data.ModelEntity
import com.horchestra.data.ProviderEntity
import com.horchestra.data.dao.ModelDao
import com.horchestra.data.dao.ProviderDao
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.providers.openaicompatible.OpenAICompatibleProvider
import com.horchestra.security.ProviderSecrets
import com.horchestra.security.SecurityManager
import okhttp3.OkHttpClient
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

data class ProviderRestoreResult(val restored: Int, val missingCredentials: Int, val invalidEntries: Int)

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
        val normalizedEndpoint = endpoint.trim().trimEnd('/')
        val uri = URI(normalizedEndpoint)
        require(uri.scheme == "https" || (uri.scheme == "http" && (uri.host == "10.0.2.2" || uri.host == "127.0.0.1" || uri.host == "localhost"))) {
            "Для внешнего сервера требуется HTTPS. HTTP разрешён только для локального адреса."
        }
        require(!uri.host.isNullOrBlank()) { "Укажи корректный адрес API." }
        require(providerId.matches(Regex("[a-z0-9._-]{2,64}"))) { "Некорректный идентификатор провайдера." }
        require(modelId.isNotBlank()) { "Укажи идентификатор модели." }
        require(apiKey.isNotBlank()) { "Укажи API-ключ или токен." }

        val secretId = ProviderSecrets.openAiCompatibleSecretId(providerId)
        securityManager.storeSecret(secretId, apiKey.trim())
        try {
            val config = defaultConfig(providerId, displayName, normalizedEndpoint, listOf(modelId.trim()))
            providerDao.upsert(ProviderEntity(providerId, config.displayName, normalizedEndpoint, config.authType.name, config.connectionState.name))
            modelDao.deleteForProvider(providerId)
            modelDao.upsertAll(listOf(ModelEntity(providerId + ":" + modelId.trim(), providerId, modelId.trim(), modelId.trim())))
            register(config, secretId)
        } catch (error: Exception) {
            providerManager.unregister(providerId)
            runCatching { modelDao.deleteForProvider(providerId) }
            runCatching { providerDao.delete(providerId) }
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
                if (models.isEmpty()) {
                    invalidEntries++
                    return@forEach
                }
                val secretId = ProviderSecrets.openAiCompatibleSecretId(entity.providerId)
                // hasSecret only checks ciphertext presence; getSecret also verifies that
                // the Keystore key is still available and the value can be decrypted.
                if (securityManager.getSecret(secretId).isNullOrBlank()) {
                    missingCredentials++
                    return@forEach
                }
                val config = defaultConfig(entity.providerId, entity.displayName, entity.endpoint, models)
                register(config, secretId)
                restored++
            } catch (_: Exception) {
                invalidEntries++
            }
        }
        return ProviderRestoreResult(restored, missingCredentials, invalidEntries)
    }

    suspend fun testConnection(providerId: String): ConnectionResult? = providerManager.testConnection(providerId)

    /** Removes runtime registration, persisted metadata and the encrypted credential. */
    suspend fun removeProvider(providerId: String) {
        modelDao.deleteForProvider(providerId)
        providerDao.delete(providerId)
        securityManager.deleteSecret(ProviderSecrets.openAiCompatibleSecretId(providerId))
        providerManager.unregister(providerId)
    }

    private fun defaultConfig(providerId: String, displayName: String, endpoint: String, models: List<String>) = ProviderConfig(
        providerId = providerId,
        displayName = displayName.trim().ifBlank { providerId },
        endpoint = endpoint,
        authType = AuthType.API_KEY,
        supportedModelIds = models,
        connectionState = ConnectionState.UNKNOWN,
        supportedParameterRanges = SupportedParameterRanges(
            temperatureRange = 0.0..2.0,
            topPRange = 0.0..1.0,
            maxOutputTokensRange = 1..128_000,
            supportsStopSequences = true
        )
    )

    private fun register(config: ProviderConfig, secretId: String) {
        providerManager.register(
            OpenAICompatibleProvider(
                config, httpClient, errorLogManager, exceptionSanitizer, appVersion,
                ProviderSecrets.apiKeyProvider(securityManager, secretId)
            ),
            config
        )
    }
}
