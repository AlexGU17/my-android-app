package com.horchestra.providers.gigachat

import com.horchestra.domain.ErrorCode
import com.horchestra.providers.AuthException
import com.horchestra.providers.AuthenticationManager
import com.horchestra.security.ProviderSecrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.Base64
import javax.net.ssl.SSLHandshakeException

/**
 * OAuth2 client_credentials для GigaChat.
 * Секреты и тело ответа никогда не попадают в диагностический журнал.
 * OAuth использует тот же OkHttpClient, что и chat API, включая дополнительный CA.
 */
class GigaChatAuthenticationManager(
    private val httpClient: OkHttpClient,
    private val oauthEndpoint: String,
    private val scope: String,
    private val authorizationKeyProvider: suspend () -> String
) : AuthenticationManager {

    private val mutex = Mutex()
    private var cachedToken: String? = null
    private var expiresAtEpochMs: Long = 0L

    override fun supports(providerId: String): Boolean = providerId == "gigachat"

    override suspend fun getCachedAccessToken(providerId: String): String? = mutex.withLock {
        cachedToken?.takeIf { it.isNotBlank() && System.currentTimeMillis() < expiresAtEpochMs }
    }

    override suspend fun refreshAccessToken(providerId: String): String = mutex.withLock {
        try {
            val authKey = try {
                authorizationKeyProvider()
            } catch (e: ProviderSecrets.SecretNotConfiguredException) {
                throw AuthException(
                    ErrorCode.AUTH_ERROR,
                    "GigaChat authorization credentials are not configured",
                    e,
                    stage = "oauth_credentials"
                )
            }
            val normalizedAuthKey = authKey.trim().removePrefix("Basic ").trim().filterNot(Char::isWhitespace)
            if (normalizedAuthKey.isBlank()) {
                throw AuthException(
                    ErrorCode.AUTH_ERROR,
                    "GigaChat authorization credentials are empty",
                    stage = "oauth_credentials"
                )
            }
            val decodedCredentials = try {
                Base64.getDecoder().decode(normalizedAuthKey).toString(Charsets.UTF_8)
            } catch (e: IllegalArgumentException) {
                throw AuthException(
                    ErrorCode.AUTH_ERROR,
                    "GigaChat Authorization Key is not valid Base64",
                    e,
                    stage = "oauth_credentials",
                    safeDetail = "oauth_reason=authorization_key_invalid_base64"
                )
            }
            val separator = decodedCredentials.indexOf(':')
            if (separator <= 0 || separator == decodedCredentials.lastIndex) {
                throw AuthException(
                    ErrorCode.AUTH_ERROR,
                    "GigaChat Authorization Key must encode Client ID and Client Secret",
                    stage = "oauth_credentials",
                    safeDetail = "oauth_reason=authorization_key_format_invalid"
                )
            }

            val request = Request.Builder()
                .url(oauthEndpoint)
                .header("Authorization", "Basic $normalizedAuthKey")
                .header("RqUID", UUID.randomUUID().toString())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .header("User-Agent", "H-Orchestra-Android")
                .post("scope=${scope.trim().uppercase()}".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()

            withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val errorBody = response.body?.string().orEmpty()
                        val code = when (response.code) {
                            400, 401, 403 -> ErrorCode.AUTH_ERROR
                            429 -> ErrorCode.RATE_LIMITED
                            in 500..599 -> ErrorCode.PROVIDER_UNAVAILABLE
                            else -> ErrorCode.PROVIDER_UNAVAILABLE
                        }
                        throw AuthException(
                            code,
                            "GigaChat OAuth request failed",
                            stage = "oauth_token",
                            httpStatus = response.code,
                            safeDetail = safeOAuthErrorDetail(errorBody)
                        )
                    }

                    val body = response.body?.string().orEmpty()
                    val tokenData = try {
                        Json.parseToJsonElement(body).jsonObject
                    } catch (e: Exception) {
                        throw AuthException(
                            ErrorCode.PROVIDER_UNAVAILABLE,
                            "GigaChat OAuth returned an invalid response",
                            e,
                            stage = "oauth_response",
                            httpStatus = response.code
                        )
                    }

                    val token = try {
                        tokenData["access_token"]?.jsonPrimitive?.content
                            ?.takeIf { it.isNotBlank() }
                    } catch (e: Exception) {
                        throw AuthException(
                            ErrorCode.PROVIDER_UNAVAILABLE,
                            "GigaChat OAuth access token has an invalid type",
                            e,
                            stage = "oauth_access_token",
                            httpStatus = response.code
                        )
                    } ?: throw AuthException(
                        ErrorCode.PROVIDER_UNAVAILABLE,
                        "GigaChat OAuth response does not contain an access token",
                        stage = "oauth_access_token",
                        httpStatus = response.code
                    )

                    val expiresAtRaw = try {
                        tokenData["expires_at"]?.jsonPrimitive?.longOrNull
                    } catch (e: Exception) {
                        throw AuthException(
                            ErrorCode.PROVIDER_UNAVAILABLE,
                            "GigaChat OAuth expiry field has an invalid type",
                            e,
                            stage = "oauth_expiry",
                            httpStatus = response.code
                        )
                    }
                    val expiresAt = when {
                        expiresAtRaw == null -> System.currentTimeMillis() + DEFAULT_TOKEN_TTL_MS
                        expiresAtRaw < 10_000_000_000L -> expiresAtRaw * 1000
                        else -> expiresAtRaw
                    }
                    // Refresh one minute before expiry to avoid racing the provider's token clock.
                    cachedToken = token
                    expiresAtEpochMs = (expiresAt - TOKEN_EXPIRY_SKEW_MS)
                        .coerceAtLeast(System.currentTimeMillis())
                    token
                }
            }
        } catch (e: AuthException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: SSLHandshakeException) {
            throw AuthException(
                ErrorCode.PROVIDER_UNAVAILABLE,
                "GigaChat TLS handshake failed. Check device date/time and network interception; if Android does not trust the endpoint CA, import the official GigaChat root CA certificate in provider settings.",
                e,
                stage = "oauth_tls_trust"
            )
        } catch (e: IOException) {
            throw AuthException(
                ErrorCode.NETWORK_ERROR,
                "GigaChat OAuth transport failed",
                e,
                stage = "oauth_transport"
            )
        } catch (e: Exception) {
            throw AuthException(
                ErrorCode.PROVIDER_UNAVAILABLE,
                "GigaChat OAuth processing failed",
                e,
                stage = "oauth_response"
            )
        }
    }

    private fun safeOAuthErrorDetail(body: String): String? {
        val fields = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val serverCode = fields["code"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,32}")) }
        val message = fields["message"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.lowercase().orEmpty()
        val reason = when {
            serverCode == "4" || message.contains("can't decode 'authorization' header") ||
                message.contains("cannot decode 'authorization' header") -> "authorization_key_invalid_base64"
            serverCode == "6" || message.contains("credentials doesn't match db data") -> "authorization_key_scope_mismatch"
            message.contains("scope is empty") -> "scope_empty"
            message.contains("scope data format invalid") -> "scope_invalid"
            message.contains("scope from db") || message.contains("consumed scope") -> "scope_mismatch"
            message.contains("invalid_client") || message.contains("invalid authorization") -> "authorization_key_rejected"
            message.contains("unauthorized") -> "authorization_rejected"
            else -> null
        }
        val description = when (reason) {
            "authorization_key_invalid_base64" -> "Authorization Key не декодируется как Base64"
            "authorization_key_scope_mismatch", "scope_mismatch" -> "Учётные данные или Scope не соответствуют настройкам проекта"
            "scope_empty" -> "Параметр Scope пуст"
            "scope_invalid" -> "Формат Scope отклонён сервером"
            "authorization_key_rejected", "authorization_rejected" -> "Сервер отклонил данные авторизации"
            else -> null
        }
        return listOfNotNull(
            serverCode?.let { "oauth_server_code=$it" },
            reason?.let { "oauth_reason=$it" },
            description?.let { "oauth_description=$it" }
        ).takeIf { it.isNotEmpty() }?.joinToString(";")
    }

    companion object {
        /**
         * GigaChat chat/model REST API uses api.giga.chat, while the OAuth token
         * exchange remains on the documented ngw.devices.sberbank.ru host.
         * These are intentionally different endpoints.
         */
        const val DEFAULT_API_ENDPOINT = "https://api.giga.chat"
        const val DEFAULT_OAUTH_ENDPOINT = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"

        private const val DEFAULT_TOKEN_TTL_MS = 25 * 60 * 1000L
        private const val TOKEN_EXPIRY_SKEW_MS = 60 * 1000L
    }
}
