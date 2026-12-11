package com.horchestra.providers.common

import com.horchestra.domain.ErrorCode
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Классификация исхода одной попытки HTTP-вызова — нужна, чтобы отделить
 * "повторяем" от "не повторяем" согласно §12:
 * - HTTP 429 -> RATE_LIMITED, ограниченный повтор, учитывать Retry-After;
 * - 5xx и временные IOException -> ограниченный повтор;
 * - обычные 4xx -> без повтора;
 * - 401 -> допускает однократное обновление OAuth-токена для соответствующих провайдеров;
 * - тайм-аут -> TIMEOUT; отмена -> CANCELLED.
 * Не более двух повторов, экспоненциальный backoff 1–8 секунд.
 */
sealed class AttemptOutcome {
    data class Success(val bodyRaw: String, val latencyMs: Long) : AttemptOutcome()
    data class RetryableFailure(val errorCode: ErrorCode, val retryAfterSeconds: Long?, val cause: Throwable? = null, val httpStatus: Int? = null) : AttemptOutcome()
    data class NonRetryableFailure(val errorCode: ErrorCode, val message: String?, val httpStatus: Int? = null, val cause: Throwable? = null, val stage: String? = null) : AttemptOutcome()
    data class AuthFailure(val alreadyRefreshedOnce: Boolean) : AttemptOutcome()
    object TimedOut : AttemptOutcome()
    object Cancelled : AttemptOutcome()
}

object RetryPolicy {
    const val MAX_RETRIES = com.horchestra.domain.Thresholds.LlmRetry.MAX_RETRIES // 2
    private val BACKOFF_MIN = com.horchestra.domain.Thresholds.LlmRetry.BACKOFF_MIN_SECONDS // 1
    private val BACKOFF_MAX = com.horchestra.domain.Thresholds.LlmRetry.BACKOFF_MAX_SECONDS // 8

    /**
     * Экспоненциальный backoff в секундах, ограниченный [BACKOFF_MIN, BACKOFF_MAX],
     * с небольшим джиттером, чтобы параллельные ретраи моделей не синхронизировались.
     * retryAfterSeconds (из заголовка Retry-After при HTTP 429) имеет приоритет.
     */
    fun backoffSeconds(attemptIndex: Int, retryAfterSeconds: Long?): Double {
        if (retryAfterSeconds != null) return retryAfterSeconds.toDouble()
        val base = BACKOFF_MIN.toDouble() * 2.0.pow(attemptIndex)
        val capped = min(base, BACKOFF_MAX.toDouble())
        val jitter = Random.nextDouble(0.0, 0.3 * capped)
        return capped + jitter
    }

    suspend fun delayBeforeRetry(attemptIndex: Int, retryAfterSeconds: Long?) {
        delay((backoffSeconds(attemptIndex, retryAfterSeconds) * 1000).toLong())
    }

    fun httpStatusToOutcome(code: Int, retryAfterSeconds: Long?): AttemptOutcome = when {
        code == 401 -> AttemptOutcome.AuthFailure(alreadyRefreshedOnce = false)
        code == 429 -> AttemptOutcome.RetryableFailure(ErrorCode.RATE_LIMITED, retryAfterSeconds, httpStatus = code)
        code in 500..599 -> AttemptOutcome.RetryableFailure(ErrorCode.NETWORK_ERROR, null, httpStatus = code)
        // Обычные 4xx (кроме 401/429) -> без повтора (§12).
        code in 400..499 -> AttemptOutcome.NonRetryableFailure(
            errorCode = when (code) {
                400, 422 -> ErrorCode.INVALID_REQUEST
                403 -> ErrorCode.AUTH_ERROR
                404 -> ErrorCode.MODEL_NOT_FOUND
                else -> ErrorCode.UNKNOWN_ERROR
            },
            message = "HTTP $code", httpStatus = code
        )
        else -> AttemptOutcome.NonRetryableFailure(ErrorCode.UNKNOWN_ERROR, "HTTP $code", code)
    }
}
