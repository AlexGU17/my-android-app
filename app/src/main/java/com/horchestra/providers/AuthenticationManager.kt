package com.horchestra.providers

import com.horchestra.domain.ErrorCode

/**
 * Управление токенами авторизации для провайдеров с OAuth2/IAM-подобной схемой
 * (например, GigaChat, YandexGPT) — отдельный модуль из списка §3.
 *
 * 401 допускает ОДНОКРАТНОЕ обновление токена для соответствующих провайдеров (§12);
 * повторный 401 после обновления трактуется как окончательный AUTH_ERROR, без retry.
 * Секреты (client_id/secret, refresh/IAM-токены) не логируются (§25, §39.3) и не входят
 * в ProviderConfig/Room — хранятся только через SecurityManager/Keystore.
 */
interface AuthenticationManager {
    /** Возвращает true, если providerId использует управляемую здесь схему авторизации. */
    fun supports(providerId: String): Boolean

    /** Текущий access-токен из кэша, либо null если отсутствует/истёк. */
    suspend fun getCachedAccessToken(providerId: String): String?

    /**
     * Принудительно обновляет токен (используется ParallelExecutor/адаптером ровно
     * один раз на 401, §12). Бросает AuthException с ErrorCode.AUTH_ERROR при неудаче.
     */
    suspend fun refreshAccessToken(providerId: String): String
}

class AuthException(
    val errorCode: ErrorCode,
    message: String,
    cause: Throwable? = null,
    /** Stable stage identifier; never contains endpoint, credentials, or response body. */
    val stage: String = "provider_auth",
    val httpStatus: Int? = null,
    /** Whitelisted server diagnostic; never contains raw response text or credentials. */
    val safeDetail: String? = null
) : Exception(message, cause) {
    /** Safe, structured diagnostic suitable for the local error log. */
    val diagnosticMessage: String
        get() = buildString {
            append("stage=").append(stage)
            httpStatus?.let { append(";http_status=").append(it) }
            append(";error_code=").append(errorCode.name)
            safeDetail?.let { append(";").append(it) }
            cause?.let { append(";cause=").append(it::class.simpleName ?: "Exception") }
        }
}
