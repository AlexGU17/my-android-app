package com.horchestra.providers.gigachat

import com.horchestra.domain.ErrorCode
import com.horchestra.providers.AuthException
import com.horchestra.providers.AuthenticationManager
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * OAuth2 client_credentials для GigaChat (§4): обмен Authorization key (сохранённого в
 * Keystore через SecurityManager, §25) на access_token по oauthEndpoint.
 * access_token кэшируется в памяти и обновляется заново по истечении срока действия
 * или по явному вызову [refreshAccessToken] (например, при 401, см. §12 — не более
 * одного принудительного обновления на попытку запроса).
 *
 * НИКОГДА не логировать authorizationKey/access_token — только через ErrorCode без
 * значений секретов (§25, §39.3).
 *
 * [httpClient] должен быть создан через [GigaChatHttpClientFactory.create] — тот же
 * экземпляр, что передаётся в [GigaChatProvider] — т.к. эндпоинт OAuth (oauthEndpoint)
 * в части конфигураций РФ требует того же дополнительного доверенного корневого
 * сертификата, что и сам chat-эндпоинт.
 */
class GigaChatAuthenticationManager(
    private val httpClient: OkHttpClient,
    private val oauthEndpoint: String, // например https://ngw.devices.sberbank.ru:9443/api/v2/oauth
    private val scope: String, // GIGACHAT_API_PERS / GIGACHAT_API_B2B / GIGACHAT_API_CORP
    /**
     * Base64(client_id:client_secret), читается из Keystore — собирается через
     * `ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY)`.
     */
    private val authorizationKeyProvider: suspend () -> String
) : AuthenticationManager {

    private val mutex = Mutex()
    private var cachedToken: String? = null
    private var expiresAtEpochMs: Long = 0L

    override fun supports(providerId: String): Boolean = providerId == "gigachat"

    override suspend fun getCachedAccessToken(providerId: String): String? = mutex.withLock {
        if (cachedToken != null && System.currentTimeMillis() < expiresAtEpochMs) cachedToken else null
    }

    override suspend fun refreshAccessToken(providerId: String): String = mutex.withLock {
        val authKey = authorizationKeyProvider()
        val request = Request.Builder()
            .url(oauthEndpoint)
            .addHeader("Authorization", "Basic $authKey")
            .addHeader("RqUID", UUID.randomUUID().toString())
            .addHeader("Content-Type", "application/x-www-form-urlencoded")
            .post("scope=$scope".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw AuthException(ErrorCode.AUTH_ERROR, "GigaChat OAuth вернул HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val json = Json.parseToJsonElement(body).jsonObject
                val token = json["access_token"]?.jsonPrimitive?.content
                    ?: throw AuthException(ErrorCode.AUTH_ERROR, "Ответ OAuth не содержит access_token")
                val expiresAtRaw = json["expires_at"]?.jsonPrimitive?.longOrNull
                // GigaChat API returns expires_at as Unix epoch seconds; tolerate millis
                // as well so older/mock gateways cannot accidentally cache an expired token.
                val expiresAt = when {
                    expiresAtRaw == null -> System.currentTimeMillis() + 25 * 60 * 1000
                    expiresAtRaw < 10_000_000_000L -> expiresAtRaw * 1000
                    else -> expiresAtRaw
                }

                cachedToken = token
                expiresAtEpochMs = expiresAt
                token
            }
        } catch (e: AuthException) {
            throw e
        } catch (e: Exception) {
            throw AuthException(ErrorCode.AUTH_ERROR, "Не удалось получить access_token GigaChat", e)
        }
    }
}
