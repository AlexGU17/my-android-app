package com.horchestra.providers.common

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.LogEntry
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
 * конкретного провайдера (§4: "добавлять новые провайдеры без изменения Orchestrator").
 *
 * §12 (latencyMs, TimeoutCancellationException перехватывается раньше CancellationException)
 * соблюдается здесь: withTimeout оборачивает только сетевой вызов, подготовка запроса
 * (валидация параметров, сборка HTTP-запроса) в latencyMs НЕ входит — latencyMs измеряется
 * от начала отправки HTTP-запроса (§22).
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

    /** Строит платформо-специфичный HTTP-запрос (эндпоинт, заголовки, тело) под конкретный API. */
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

    override suspend fun sendRequestStreaming(request: LLMRequest, onDelta: suspend (String) -> Unit): LLMResponse {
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
                kotlinx.coroutines.withContext(Dispatchers.IO) {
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
                }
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
            val code = when (e.statusCode) { 401, 403 -> ErrorCode.AUTH_ERROR; 429 -> ErrorCode.RATE_LIMITED; else -> ErrorCode.PROVIDER_UNAVAILABLE }
            log(code, LogLevel.ERROR, validated.requestId, "HTTP ${e.statusCode}")
            return LLMResponse(validated.requestId, providerId, validated.modelId,
                if (e.statusCode == 429) ResponseStatus.RATE_LIMITED else ResponseStatus.ERROR, errorCode = code)
        } catch (e: Exception) {
            call?.cancel()
            log(ErrorCode.NETWORK_ERROR, LogLevel.ERROR, validated.requestId, e.message)
            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.NETWORK_ERROR)
        } finally { cancellationHandle?.dispose() }
    }

    private class StreamingHttpException(val statusCode: Int, message: String) : IOException(message)

    /** Парсит тело ответа в normalized text + token usage, специфично для формата провайдера. */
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
            return LLMResponse(
                requestId = request.requestId,
                providerId = providerId,
                modelId = request.modelId,
                status = ResponseStatus.ERROR,
                errorCode = ErrorCode.INVALID_REQUEST
            )
        }

        var attempt = 0
        var usedRefresh = false

        while (true) {
            val outcome = try {
                withTimeout(validated.timeoutMs) { executeOnce(validated) }
            } catch (e: TimeoutCancellationException) {
                // TimeoutCancellationException перехватывается раньше CancellationException (§12).
                AttemptOutcome.TimedOut
            } catch (e: kotlinx.coroutines.CancellationException) {
                AttemptOutcome.Cancelled
            } catch (e: AuthException) {
                // OAuth failures occur while buildHttpRequest obtains the initial token.
                AttemptOutcome.NonRetryableFailure(e.errorCode, e.diagnosticMessage)
            } catch (e: IOException) {
                AttemptOutcome.RetryableFailure(ErrorCode.NETWORK_ERROR, null)
            } catch (e: ProviderSecrets.SecretNotConfiguredException) {
                // Секрет (API-ключ) ещё не введён пользователем — это НЕ сетевая ошибка
                // и повтор её не исправит; трактуем как AUTH_ERROR без retry, чтобы UI
                // (экран "Управление провайдерами", §27) мог предложить ввести ключ (§25).
                AttemptOutcome.NonRetryableFailure(ErrorCode.AUTH_ERROR, "Секрет не настроен: ${e.secretId}")
            } catch (e: Exception) {
                // Keep unexpected adapter/configuration failures visible and non-retryable.
                AttemptOutcome.NonRetryableFailure(
                    ErrorCode.PROVIDER_UNAVAILABLE,
                    "stage=request_execution;exception=${e::class.simpleName ?: "Exception"}"
                )
            }

            when (outcome) {
                is AttemptOutcome.Success -> {
                    val parsed = parseResponseBody(outcome.bodyRaw)
                    return LLMResponse(
                        requestId = validated.requestId,
                        providerId = providerId,
                        modelId = validated.modelId,
                        status = ResponseStatus.SUCCESS,
                        rawText = parsed.text,
                        inputTokens = parsed.inputTokens,
                        outputTokens = parsed.outputTokens,
                        latencyMs = outcome.latencyMs
                    )
                }

                AttemptOutcome.TimedOut -> {
                    log(ErrorCode.TIMEOUT, LogLevel.WARNING, validated.requestId, "Тайм-аут ${validated.timeoutMs}ms")
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.TIMEOUT, errorCode = ErrorCode.TIMEOUT)
                }

                AttemptOutcome.Cancelled -> {
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.CANCELLED, errorCode = ErrorCode.CANCELLED)
                }

                is AttemptOutcome.AuthFailure -> {
                    // 401 допускает однократное обновление OAuth-токена (§12).
                    if (!usedRefresh && authenticationManager?.supports(providerId) == true) {
                        usedRefresh = true
                        try {
                            authenticationManager.refreshAccessToken(providerId)
                            continue // повторяем немедленно с новым токеном, без увеличения attempt
                        } catch (e: AuthException) {
                            log(ErrorCode.AUTH_ERROR, LogLevel.ERROR, validated.requestId, "Обновление токена не удалось")
                            return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.AUTH_ERROR)
                        }
                    }
                    log(ErrorCode.AUTH_ERROR, LogLevel.ERROR, validated.requestId, "401 без доступного обновления токена")
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = ErrorCode.AUTH_ERROR)
                }

                is AttemptOutcome.RetryableFailure -> {
                    if (attempt >= RetryPolicy.MAX_RETRIES) {
                        log(outcome.errorCode, LogLevel.ERROR, validated.requestId, "Повторы исчерпаны")
                        val status = if (outcome.errorCode == ErrorCode.RATE_LIMITED) ResponseStatus.RATE_LIMITED else ResponseStatus.ERROR
                        return LLMResponse(validated.requestId, providerId, validated.modelId, status, errorCode = outcome.errorCode)
                    }
                    RetryPolicy.delayBeforeRetry(attempt, outcome.retryAfterSeconds)
                    attempt += 1
                    continue
                }

                is AttemptOutcome.NonRetryableFailure -> {
                    val level = if (outcome.errorCode == ErrorCode.AUTH_ERROR) LogLevel.ERROR else LogLevel.WARNING
                    log(outcome.errorCode, level, validated.requestId, outcome.message)
                    return LLMResponse(validated.requestId, providerId, validated.modelId, ResponseStatus.ERROR, errorCode = outcome.errorCode)
                }
            }
        }
    }

    private suspend fun executeOnce(request: LLMRequest): AttemptOutcome {
        val accessToken = authenticationManager?.takeIf { it.supports(providerId) }?.getCachedAccessToken(providerId)
        val httpRequest = buildHttpRequest(request, accessToken)
        val startNanos = System.nanoTime()

        // OkHttp.execute() is blocking. Provider checks are initiated from viewModelScope
        // (Android Main), so every synchronous network call must run on Dispatchers.IO.
        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(httpRequest).execute().use { response ->
                    val latencyMs = (System.nanoTime() - startNanos) / 1_000_000
                    if (response.isSuccessful) {
                        val body = response.body?.string().orEmpty()
                        AttemptOutcome.Success(body, latencyMs)
                    } else {
                        val retryAfter = response.header("Retry-After")?.toLongOrNull()
                        RetryPolicy.httpStatusToOutcome(response.code, retryAfter)
                    }
                }
            } catch (e: IOException) {
                AttemptOutcome.RetryableFailure(ErrorCode.NETWORK_ERROR, null)
            }
        }
    }

    override suspend fun testConnection(): ConnectionResult {
        val modelId = config.supportedModelIds.firstOrNull()
            ?: return ConnectionResult(providerId, false, ErrorCode.INVALID_REQUEST, "Не настроена модель")
        return try {
            // Real smoke request: a registry-only check would report success even with a bad
            // key or unreachable endpoint. This sends a tiny billable prompt to the selected API.
            val response = sendRequest(
                LLMRequest(
                    requestId = "connection-test-${UUID.randomUUID()}",
                    providerId = providerId,
                    modelId = modelId,
                    prompt = "Ответь одним словом: OK",
                    temperature = 0.0,
                    maxOutputTokens = 8,
                    timeoutMs = 20_000
                )
            )
            if (response.status == ResponseStatus.SUCCESS) {
                ConnectionResult(providerId, success = true)
            } else {
                ConnectionResult(providerId, success = false,
                    errorCode = response.errorCode ?: ErrorCode.PROVIDER_UNAVAILABLE,
                    message = "Проверочный запрос завершился со статусом ${response.status}")
            }
        } catch (e: Exception) {
            log(ErrorCode.PROVIDER_UNAVAILABLE, LogLevel.WARNING, null, e.message)
            ConnectionResult(providerId, success = false, errorCode = ErrorCode.PROVIDER_UNAVAILABLE, message = "Провайдер недоступен")
        }
    }

    private fun log(
        code: ErrorCode,
        level: LogLevel,
        requestId: String?,
        rawMessage: String?,
        exceptionClass: String? = null
    ) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = level,
                errorCode = code,
                component = this::class.simpleName ?: "LLMProvider",
                providerId = providerId,
                modelId = null,
                requestId = requestId,
                message = code.name,
                exceptionClass = exceptionClass,
                sanitizedExceptionMessage = rawMessage?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = requestId != null
            )
        )
    }

    companion object {
        fun defaultHttpClient(connectTimeoutSeconds: Long = 10): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
                // Тайм-аут конкретного запроса контролируется через withTimeout(request.timeoutMs),
                // а не через OkHttp readTimeout, чтобы соблюсти "индивидуальный тайм-аут модели" (§12).
                .readTimeout(0, TimeUnit.SECONDS)
                .build()
    }
}
