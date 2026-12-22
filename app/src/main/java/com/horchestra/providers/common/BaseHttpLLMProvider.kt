package com.horchestra.providers.common

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.LogEntry
import com.horchestra.logging.DiagnosticClassifier
import com.horchestra.providers.*
import com.horchestra.security.ProviderSecrets
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Общая логика для всех HTTP-адаптеров LLM-провайдеров. Конкретные провайдеры
 * (OpenAI, DeepSeek, Qwen, GigaChat, YandexGPT, OpenAI-compatible) реализуют только
 * [buildHttpRequest] и [parseResponseBody] — остальное (валидация, retry, тайм-аут,
 * санитизированное логирование) общее, чтобы Orchestrator не зависел от деталей
 * конкретного API.
 */
abstract class BaseHttpLLMProvider(
    override val providerId: String,
    protected val config: ProviderConfig,
    protected val httpClient: OkHttpClient,
    protected val authenticationManager: AuthenticationManager?,
    protected val errorLogManager: ErrorLogManager,
    protected val exceptionSanitizer: ExceptionSanitizer,
    protected val appVersion: String
) : LLMProvider {

    protected abstract suspend fun buildHttpRequest(
        request: LLMRequest,
        accessToken: String?,
        streaming: Boolean = false
    ): okhttp3.Request

    protected open fun extractStreamDelta(data: String): String? {
        if (data == "[DONE]") return null
        return runCatching {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(data).jsonObject
            root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
        }.getOrNull()
    }

    override suspend fun sendRequestStreaming(request: LLMRequest, onDelta: suspend (String) -> Unit): LLMResponse =
        streamOnce(request, onDelta, tokenAlreadyRefreshed = false)

    private suspend fun streamOnce(
        request: LLMRequest,
        onDelta: suspend (String) -> Unit,
        tokenAlreadyRefreshed: Boolean
    ): LLMResponse {
        val validated = try { ParameterValidator.validate(request, config.supportedParameterRanges) }
        catch (e: ParameterValidationException) {
            log(ErrorCode.INVALID_REQUEST, LogLevel.WARNING, request.requestId, e.message)
            return LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.INVALID_REQUEST)
        }
        var call: okhttp3.Call? = null
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call?.cancel()
        }
        try {
            val token = authenticationManager?.takeIf { it.supports(providerId) }?.getCachedAccessToken(providerId)
            val httpRequest = buildHttpRequest(validated, token, streaming = true)
            call = httpClient.newCall(httpRequest)
            val activeCall = call!!
            val started = System.nanoTime()
            val text = withTimeout(validated.timeoutMs) {
                withContext(Dispatchers.IO) {
                    try {
                        activeCall.execute().use { response ->
                            if (!response.isSuccessful) throw StreamingHttpException(response.code, response.body?.string().orEmpty())
                            val source = response.body?.source() ?: throw IOException("Empty stream body")
                            val output = StringBuilder()
                            var data = StringBuilder()
                            while (!source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                if (line.isEmpty()) {
                                    val event = data.toString().trim()
                                    if (event == "[DONE]") break
                                    if (event.isNotEmpty()) {
                                        val delta = extractStreamDelta(event)
                                        if (!delta.isNullOrEmpty()) { output.append(delta); onDelta(delta) }
                                    }
                                    data = StringBuilder()
                                } else if (line.startsWith("data:")) {
                                    if (data.isNotEmpty()) data.append('\n')
                                    data.append(line.removePrefix("data:").trimStart())
                                }
                            }
                            val tail = data.toString().trim()
                            if (tail.isNotEmpty() && tail != "[DONE]") {
                                val delta = extractStreamDelta(tail)
                                if (!delta.isNullOrEmpty()) { output.append(delta); onDelta(delta) }
                            }
                            output.toString()
                        }
                    } catch (e: IOException) {
                        // OkHttp reports Call.cancel() as IOException. Preserve the coroutine
                        // cancellation cause (timeout or caller cancellation) instead of mapping
                        // the cancelled call to a generic network ERROR.
                        currentCoroutineContext().ensureActive()
                        throw e
                    }
                }
            }
            if (text.isBlank()) {
                // Some compatible APIs return a successful but non-streaming JSON payload
                // even when stream=true. Retry once using the regular response parser.
                val fallback = sendRequest(validated)
                if (fallback.status == ResponseStatus.SUCCESS && !fallback.rawText.isNullOrBlank()) {
                    onDelta(fallback.rawText)
                }
                return fallback
            }
            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.SUCCESS,
                rawText = text, latencyMs = (System.nanoTime() - started) / 1_000_000)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            call?.cancel()
            log(ErrorCode.TIMEOUT, LogLevel.WARNING, validated.requestId, "Streaming timeout")
            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.TIMEOUT, errorCode = ErrorCode.TIMEOUT)
        } catch (e: CancellationException) {
            call?.cancel()
            throw e
        } catch (e: AuthException) {
            call?.cancel()
            log(e.errorCode, LogLevel.ERROR, validated.requestId, e.diagnosticMessage, e::class.simpleName)
            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = e.errorCode)
        } catch (e: ProviderSecrets.SecretNotConfiguredException) {
            call?.cancel()
            log(ErrorCode.AUTH_ERROR, LogLevel.ERROR, validated.requestId, "stage=provider_credentials", e::class.simpleName)
            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.AUTH_ERROR)
        } catch (e: StreamingHttpException) {
            val auth = authenticationManager
            if (e.statusCode == 401 && !tokenAlreadyRefreshed && auth != null && auth.supports(providerId)) {
                try {
                    auth.refreshAccessToken(providerId)
                    return streamOnce(validated, onDelta, tokenAlreadyRefreshed = true)
                } catch (refreshError: AuthException) {
                    log(ErrorCode.AUTH_ERROR, LogLevel.ERROR, validated.requestId,
                        refreshError.diagnosticMessage, refreshError::class.simpleName, stage = refreshError.stage)
                    return LLMResponse(validated.requestId, providerId, validated.modelId,
                        ResponseStatus.ERROR, errorCode = ErrorCode.AUTH_ERROR)
                }
            }
            val code = when (e.statusCode) { 401, 403 -> ErrorCode.AUTH_ERROR; 429 -> ErrorCode.RATE_LIMITED; else -> ErrorCode.PROVIDER_UNAVAILABLE }
            log(code, LogLevel.ERROR, validated.requestId, "HTTP ${e.statusCode}")
            return LLMResponse(validated.requestId, providerId, validated.modelId,
                if (e.statusCode == 429) ResponseStatus.RATE_LIMITED else ResponseStatus.ERROR, errorCode = code)
        } catch (e: javax.net.ssl.SSLHandshakeException) {
            call?.cancel()
            log(ErrorCode.PROVIDER_UNAVAILABLE, LogLevel.ERROR, validated.requestId,
                "stage=stream_tls_trust", e::class.simpleName, stage = "stream_tls_trust", cause = e)
            return LLMResponse(validated.requestId, providerId, validated.modelId,
                ResponseStatus.ERROR, errorCode = ErrorCode.PROVIDER_UNAVAILABLE)
        } catch (e: javax.net.ssl.SSLPeerUnverifiedException) {
            call?.cancel()
            log(ErrorCode.PROVIDER_UNAVAILABLE, LogLevel.ERROR, validated.requestId,
                "stage=stream_tls_trust", e::class.simpleName, stage = "stream_tls_trust", cause = e)
            return LLMResponse(validated.requestId, providerId, validated.modelId,
                ResponseStatus.ERROR, errorCode = ErrorCode.PROVIDER_UNAVAILABLE)
        } catch (e: Exception) {
            call?.cancel()
            log(ErrorCode.NETWORK_ERROR, LogLevel.ERROR, validated.requestId, e.message)
            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.NETWORK_ERROR)
        } finally { cancellationHandle?.dispose() }
    }

    private class StreamingHttpException(val statusCode: Int, message: String) : IOException(message)

    protected abstract fun parseResponseBody(rawBody: String): ParsedBody

    data class ParsedBody(
        val text: String,
        val inputTokens: Int? = null,
        val outputTokens: Int? = null
    )

    override suspend fun sendRequest(request: LLMRequest): LLMResponse {
        val validated = try {
            ParameterValidator.validate(request, config.supportedParameterRanges)
        } catch (e: ParameterValidationException) {
            log(ErrorCode.INVALID_REQUEST, LogLevel.WARNING, request.requestId, e.message)
            return LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.ERROR,
                errorCode = ErrorCode.INVALID_REQUEST)
        }
        var attempt = 0
        var usedRefresh = false
        val operationStartedNanos = System.nanoTime()
        val attemptSequence = mutableListOf<String>()
        while (true) {
            val outcome = try {
                withTimeout(validated.timeoutMs) { executeOnce(validated) }
            } catch (e: TimeoutCancellationException) {
                AttemptOutcome.TimedOut
            } catch (e: kotlinx.coroutines.CancellationException) {
                AttemptOutcome.Cancelled
            } catch (e: AuthException) {
                AttemptOutcome.NonRetryableFailure(e.errorCode, e.diagnosticMessage, e.httpStatus, e, e.stage)
            } catch (e: IOException) {
                AttemptOutcome.RetryableFailure(ErrorCode.NETWORK_ERROR, null, cause = e)
            } catch (e: ProviderSecrets.SecretNotConfiguredException) {
                AttemptOutcome.NonRetryableFailure(ErrorCode.AUTH_ERROR, "Секрет не настроен: ${e.secretId}")
            } catch (e: Exception) {
                AttemptOutcome.NonRetryableFailure(ErrorCode.PROVIDER_UNAVAILABLE,
                    "stage=request_execution;exception=${e::class.simpleName ?: "Exception"}")
            }
            attemptSequence += when (outcome) {
                is AttemptOutcome.Success -> "attempt-" + (attempt + 1) + ":success"
                is AttemptOutcome.RetryableFailure -> "attempt-" + (attempt + 1) + ":" + outcome.errorCode.name.lowercase()
                is AttemptOutcome.NonRetryableFailure -> "attempt-" + (attempt + 1) + ":" + outcome.errorCode.name.lowercase()
                is AttemptOutcome.AuthFailure -> "attempt-" + (attempt + 1) + ":http_401"
                AttemptOutcome.TimedOut -> "attempt-" + (attempt + 1) + ":timeout"
                AttemptOutcome.Cancelled -> "attempt-" + (attempt + 1) + ":cancelled"
            }
            when (outcome) {
                is AttemptOutcome.Success -> {
                    val parsed = parseResponseBody(outcome.bodyRaw)
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.SUCCESS,
                        rawText = parsed.text, inputTokens = parsed.inputTokens,
                        outputTokens = parsed.outputTokens, latencyMs = outcome.latencyMs)
                }
                AttemptOutcome.TimedOut -> {
                    log(ErrorCode.TIMEOUT, LogLevel.WARNING, validated.requestId, "Тайм-аут ${validated.timeoutMs}ms",
                        stage = "chat_completion", attemptCount = attempt + 1,
                        durationMs = (System.nanoTime() - operationStartedNanos) / 1_000_000,
                        attemptSequence = attemptSequence.joinToString(" -> "))
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.TIMEOUT, errorCode = ErrorCode.TIMEOUT)
                }
                AttemptOutcome.Cancelled -> return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.CANCELLED, errorCode = ErrorCode.CANCELLED)
                is AttemptOutcome.AuthFailure -> {
                    if (!usedRefresh && authenticationManager?.supports(providerId) == true) {
                        usedRefresh = true
                        try { authenticationManager.refreshAccessToken(providerId); continue }
                        catch (e: AuthException) {
                            log(ErrorCode.AUTH_ERROR, LogLevel.ERROR, validated.requestId, "Обновление токена не удалось")
                            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.AUTH_ERROR)
                        }
                    }
                    log(ErrorCode.AUTH_ERROR, LogLevel.ERROR, validated.requestId, "401 без доступного обновления токена")
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.AUTH_ERROR)
                }
                is AttemptOutcome.RetryableFailure -> {
                    if (attempt >= RetryPolicy.MAX_RETRIES) {
                        log(outcome.errorCode, LogLevel.ERROR, validated.requestId, "Повторы исчерпаны",
                            outcome.cause?.let { it::class.simpleName }, stage = "chat_completion",
                            httpStatus = outcome.httpStatus, cause = outcome.cause, attemptCount = attempt + 1,
                            durationMs = (System.nanoTime() - operationStartedNanos) / 1_000_000,
                            attemptSequence = attemptSequence.joinToString(" -> "))
                        return LLMResponse(validated.requestId, providerId, validated.modelId,
                            if (outcome.errorCode == ErrorCode.RATE_LIMITED) ResponseStatus.RATE_LIMITED else ResponseStatus.ERROR,
                            errorCode = outcome.errorCode)
                    }
                    RetryPolicy.delayBeforeRetry(attempt, outcome.retryAfterSeconds)
                    attempt += 1
                }
                is AttemptOutcome.NonRetryableFailure -> {
                    val level = if (outcome.errorCode == ErrorCode.AUTH_ERROR) LogLevel.ERROR else LogLevel.WARNING
                    log(outcome.errorCode, level, validated.requestId, outcome.message,
                        outcome.cause?.let { it::class.simpleName }, stage = outcome.stage ?: "chat_completion",
                        httpStatus = outcome.httpStatus, cause = outcome.cause, attemptCount = attempt + 1,
                        durationMs = (System.nanoTime() - operationStartedNanos) / 1_000_000,
                        attemptSequence = attemptSequence.joinToString(" -> "))
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = outcome.errorCode)
                }
            }
        }
    }

    private suspend fun executeOnce(request: LLMRequest): AttemptOutcome {
        val accessToken = authenticationManager?.takeIf { it.supports(providerId) }?.getCachedAccessToken(providerId)
        val httpRequest = buildHttpRequest(request, accessToken)
        val startNanos = System.nanoTime()
        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(httpRequest).execute().use { response ->
                    val latencyMs = (System.nanoTime() - startNanos) / 1_000_000
                    if (response.isSuccessful) {
                        AttemptOutcome.Success(response.body?.string().orEmpty(), latencyMs)
                    } else {
                        RetryPolicy.httpStatusToOutcome(response.code, response.header("Retry-After")?.toLongOrNull())
                    }
                }
            } catch (e: IOException) {
                AttemptOutcome.RetryableFailure(ErrorCode.NETWORK_ERROR, null, cause = e)
            }
        }
    }

    override suspend fun testConnection(): ConnectionResult {
        val modelId = config.supportedModelIds.firstOrNull()
            ?: return ConnectionResult(providerId, false, ErrorCode.INVALID_REQUEST, "Не настроена модель")
        return try {
            val response = sendRequest(LLMRequest("connection-test-${UUID.randomUUID()}", providerId, modelId,
                "Ответь одним словом: OK", temperature = 0.0, maxOutputTokens = 8, timeoutMs = 20_000))
            if (response.status == ResponseStatus.SUCCESS) ConnectionResult(providerId, true)
            else ConnectionResult(providerId, false, response.errorCode ?: ErrorCode.PROVIDER_UNAVAILABLE,
                "Проверочный запрос завершился со статусом ${response.status}")
        } catch (e: Exception) {
            log(ErrorCode.PROVIDER_UNAVAILABLE, LogLevel.WARNING, null, e.message)
            ConnectionResult(providerId, false, ErrorCode.PROVIDER_UNAVAILABLE, "Провайдер недоступен")
        }
    }

    private fun log(
        code: ErrorCode, level: LogLevel, requestId: String?, rawMessage: String?,
        exceptionClass: String? = null, stage: String? = null, httpStatus: Int? = null,
        cause: Throwable? = null, attemptCount: Int? = null, durationMs: Long? = null,
        attemptSequence: String? = null
    ) {
        errorLogManager.log(LogEntry(
            id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(), level = level,
            errorCode = code, component = this::class.simpleName ?: "LLMProvider",
            providerId = providerId, modelId = null, requestId = requestId, message = code.name,
            exceptionClass = exceptionClass,
            sanitizedExceptionMessage = rawMessage?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
            stackSummary = cause?.let { exceptionSanitizer.sanitizeStackSummary(exceptionSanitizer.sanitizeMessage(it.stackTraceToString(), emptySet())) },
            operationStage = stage, httpStatus = httpStatus,
            causeCategory = DiagnosticClassifier.classify(cause, httpStatus, code),
            diagnosisConfidence = DiagnosticClassifier.confidence(cause, httpStatus, code),
            attemptCount = attemptCount, durationMs = durationMs, attemptSequence = attemptSequence,
            serverCode = Regex("""(?:oauth_server_code|code)=([A-Za-z0-9_.-]{1,32})""").find(rawMessage.orEmpty())?.groupValues?.get(1),
            safeServerDescription = Regex("""oauth_description=([^;]{1,160})""").find(rawMessage.orEmpty())?.groupValues?.get(1),
            recommendation = DiagnosticClassifier.recommendation(cause, httpStatus, code),
            appVersion = appVersion, relatedToUserOperation = requestId != null
        ))
    }

    companion object {
        fun defaultHttpClient(connectTimeoutSeconds: Long = 10): OkHttpClient =
            OkHttpClient.Builder().connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(SOCKET_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(SOCKET_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()

        const val SOCKET_READ_TIMEOUT_SECONDS = 120L
        const val SOCKET_WRITE_TIMEOUT_SECONDS = 30L
    }
}
