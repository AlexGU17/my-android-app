package com.horchestra.application

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.domain.Thresholds
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.LogEntry
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationId
import com.horchestra.providers.LLMRequest
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ProviderManager
import com.horchestra.providers.ResponseStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * ParallelExecutor — параллельное выполнение запросов к моделям (§12).
 *
 * Каждая модель получает собственный LLMRequest и индивидуальный тайм-аут —
 * тайм-аут одной модели НЕ отменяет остальные. Сам тайм-аут и retry-политика HTTP
 * реализованы внутри LLMProvider.sendRequest (BaseHttpLLMProvider, см. §4-адаптеры):
 * ParallelExecutor не дублирует эту логику, а лишь ограничивает параллелизм
 * (Semaphore, по умолчанию MAX_CONCURRENT_MODELS=5) и агрегирует результаты.
 *
 * При внешней отмене всей операции: уже завершённые ответы сохраняются сразу по
 * готовности через [onResponseReady]; незавершённым задачам назначается статус
 * CANCELLED; частичные результаты возвращаются; отмена пробрасывается дальше
 * вызывающему коду (повторный throw CancellationException).
 *
 * Результаты агрегируются в исходном порядке задач (§12) — список на выходе
 * соответствует порядку [requests], а не порядку завершения.
 */
interface ParallelExecutor {
    suspend fun executeStreaming(
        requests: List<LLMRequest>,
        onDelta: suspend (LLMRequest, String) -> Unit,
        onResponseReady: suspend (LLMResponse) -> Unit = {}
    ): List<LLMResponse> = execute(requests, onResponseReady)

    suspend fun execute(
        requests: List<LLMRequest>,
        /** Вызывается сразу по готовности каждого ответа — для немедленного сохранения в Room (§12). */
        onResponseReady: suspend (LLMResponse) -> Unit = {}
    ): List<LLMResponse>
}

class DefaultParallelExecutor(
    private val providerManager: ProviderManager,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String,
    private val maxConcurrent: Int = Thresholds.Execution.MAX_CONCURRENT_MODELS,
    private val centralLoggingManager: CentralLoggingManager? = null
) : ParallelExecutor {

    override suspend fun executeStreaming(
        requests: List<LLMRequest>,
        onDelta: suspend (LLMRequest, String) -> Unit,
        onResponseReady: suspend (LLMResponse) -> Unit
    ): List<LLMResponse> = coroutineScope {
        requireCorrelatedRequests(requests)
        val semaphore = Semaphore(maxConcurrent)
        val results = arrayOfNulls<LLMResponse>(requests.size)
        val jobs = requests.mapIndexed { index, request ->
            launch {
                var fragmentCount = 0L
                val response = semaphore.withPermit {
                    emitStreamEvent(request, "provider.stream.started", LogEventStatus.STARTED, 0L)
                    val provider = providerManager.get(request.providerId)
                    if (provider == null) {
                        log(request, ErrorCode.PROVIDER_UNAVAILABLE, "Провайдер ${request.providerId} не зарегистрирован")
                        LLMResponse(request.requestId, request.providerId, request.modelId,
                            ResponseStatus.ERROR, errorCode = ErrorCode.PROVIDER_UNAVAILABLE, operationId = request.operationId)
                    } else {
                        try {
                            provider.sendRequestStreaming(request) { delta ->
                                fragmentCount += 1
                                onDelta(request, delta)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            log(request, ErrorCode.UNKNOWN_ERROR, e.message)
                            LLMResponse(request.requestId, request.providerId, request.modelId,
                                ResponseStatus.ERROR, errorCode = ErrorCode.UNKNOWN_ERROR, operationId = request.operationId)
                        }
                    }
                }
                emitStreamEvent(request,
                    when (response.status) {
                        ResponseStatus.SUCCESS -> "provider.stream.completed"
                        ResponseStatus.CANCELLED -> "provider.stream.cancelled"
                        else -> "provider.stream.failed"
                    },
                    when (response.status) {
                        ResponseStatus.SUCCESS -> LogEventStatus.SUCCESS
                        ResponseStatus.CANCELLED -> LogEventStatus.CANCELLED
                        else -> LogEventStatus.FAILED
                    }, response.latencyMs ?: 0L, fragmentCount)
                emitProviderResult(request, response)
                val correlated = response.copy(operationId = request.operationId)
                results[index] = correlated
                onResponseReady(correlated)
            }
        }
        try { jobs.forEach { it.join() } }
        catch (e: CancellationException) {
            withContext(NonCancellable) {
                requests.forEachIndexed { index, request ->
                    if (results[index] == null) {
                        val cancelled = LLMResponse(request.requestId, request.providerId, request.modelId,
                            ResponseStatus.CANCELLED, errorCode = ErrorCode.CANCELLED, operationId = request.operationId)
                        emitStreamEvent(request, "provider.stream.cancelled", LogEventStatus.CANCELLED, 0L)
                        emitProviderResult(request, cancelled)
                        results[index] = cancelled
                        onResponseReady(cancelled)
                    }
                }
            }
            throw e
        }
        @Suppress("UNCHECKED_CAST")
        results.toList() as List<LLMResponse>
    }

    override suspend fun execute(
        requests: List<LLMRequest>,
        onResponseReady: suspend (LLMResponse) -> Unit
    ): List<LLMResponse> = coroutineScope {
        requireCorrelatedRequests(requests)
        val semaphore = Semaphore(maxConcurrent)
        // null, пока задача не завершена — используется и для финальной агрегации,
        // и чтобы при внешней отмене понять, какие задачи остались незавершёнными.
        val results = arrayOfNulls<LLMResponse>(requests.size)

        val jobs = requests.mapIndexed { index, request ->
            launch {
                // Semaphore.withPermit НЕ входит в latencyMs: latencyMs измеряется
                // внутри sendRequest от начала HTTP-отправки (§22) — ожидание слота
                // параллелизма сюда не попадает, что соответствует требованию §22.
                val response = semaphore.withPermit {
                    emitRequestStarted(request)
                    executeOne(request)
                }
                emitProviderResult(request, response)
                val correlated = response.copy(operationId = request.operationId)
                results[index] = correlated
                onResponseReady(correlated)
            }
        }

        try {
            jobs.forEach { it.join() }
        } catch (e: CancellationException) {
            // Внешняя отмена всей операции: завершённые результаты уже сохранены выше
            // по готовности; незавершённым назначаем CANCELLED (§12) в NonCancellable
            // контексте, чтобы успеть вызвать onResponseReady несмотря на отмену.
            withContext(NonCancellable) {
                requests.forEachIndexed { index, request ->
                    if (results[index] == null) {
                        val cancelled = LLMResponse(
                            requestId = request.requestId,
                            providerId = request.providerId,
                            modelId = request.modelId,
                            status = ResponseStatus.CANCELLED,
                            errorCode = ErrorCode.CANCELLED,
                            operationId = request.operationId
                        )
                        emitProviderResult(request, cancelled)
                        results[index] = cancelled
                        onResponseReady(cancelled)
                    }
                }
            }
            throw e // отмена передаётся дальше (§12)
        }

        @Suppress("UNCHECKED_CAST")
        results.toList() as List<LLMResponse>
    }

    private fun requireCorrelatedRequests(requests: List<LLMRequest>) {
        requests.forEach { request ->
            require(request.requestId.isNotBlank()) { "LLM request_id must not be blank" }
            require(request.operationId != null) {
                "LLM request ${request.requestId} has no operation_id; refusing uncorrelated execution"
            }
            OperationId.parse(request.operationId)
        }
    }

    private suspend fun executeOne(request: LLMRequest): LLMResponse {
        val provider = providerManager.get(request.providerId)
        if (provider == null) {
            log(request, ErrorCode.PROVIDER_UNAVAILABLE, "Провайдер ${request.providerId} не зарегистрирован")
            return LLMResponse(
                requestId = request.requestId,
                providerId = request.providerId,
                modelId = request.modelId,
                status = ResponseStatus.ERROR,
                errorCode = ErrorCode.PROVIDER_UNAVAILABLE
            )
        }

        return try {
            // Ошибка одного провайдера не должна останавливать всю систему (§29) —
            // перехватываем даже непредвиденные исключения адаптера, чтобы они не
            // отменили соседние coroutine-задачи в этом же coroutineScope.
            provider.sendRequest(request)
        } catch (e: CancellationException) {
            throw e // собственная отмена этой задачи (например, тайм-аут) — не маскируем
        } catch (e: Exception) {
            log(request, ErrorCode.UNKNOWN_ERROR, e.message)
            LLMResponse(
                requestId = request.requestId,
                providerId = request.providerId,
                modelId = request.modelId,
                status = ResponseStatus.ERROR,
                errorCode = ErrorCode.UNKNOWN_ERROR
            )
        }
    }

        private suspend fun emitRequestStarted(request: LLMRequest) {
        val operationId = OperationId.parse(requireNotNull(request.operationId) {
            "LLM request event requires the originating operation_id"
        })
        try {
            centralLoggingManager?.emit(LogEvent(
                operationId = operationId, requestId = request.requestId,
                level = LogLevel.INFO, category = LogEventCategory.PROVIDER,
                component = "LLMLogger", eventName = "provider.request.started",
                message = "Provider request started", status = LogEventStatus.STARTED,
                providerId = request.providerId, modelId = request.modelId
            ))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Diagnostics must not block provider execution. */ }
    }
    private suspend fun emitStreamEvent(
        request: LLMRequest, eventName: String, status: LogEventStatus, durationMs: Long,
        fragmentCount: Long? = null
    ) {
        val operationId = OperationId.parse(requireNotNull(request.operationId) {
            "Streaming event cannot be emitted without the originating operation_id"
        })
        try {
            centralLoggingManager?.emit(LogEvent(
                operationId = operationId, requestId = request.requestId,
                level = if (status == LogEventStatus.FAILED) LogLevel.ERROR else LogLevel.INFO,
                category = LogEventCategory.PROVIDER, component = "StreamingLogger",
                eventName = eventName, message = "Provider stream status: " + status.name.lowercase(),
                status = status, providerId = request.providerId, modelId = request.modelId,
                durationMs = durationMs, operationStage = "stream",
                attributes = fragmentCount?.let { mapOf("fragment_count" to it.toString()) } ?: emptyMap()
            ))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Streaming must not fail because diagnostics are unavailable. */ }
    }
    private suspend fun emitProviderResult(request: LLMRequest, response: LLMResponse) {
        val operationId = OperationId.parse(
            requireNotNull(request.operationId) { "LLM event cannot be emitted without the originating operation_id" }
        )
        val status = when (response.status) {
            ResponseStatus.SUCCESS -> LogEventStatus.SUCCESS
            ResponseStatus.CANCELLED -> LogEventStatus.CANCELLED
            else -> LogEventStatus.FAILED
        }
        val level = when (response.status) {
            ResponseStatus.SUCCESS -> LogLevel.INFO
            ResponseStatus.RATE_LIMITED -> LogLevel.WARNING
            ResponseStatus.CANCELLED -> LogLevel.WARNING
            ResponseStatus.TIMEOUT, ResponseStatus.ERROR -> LogLevel.ERROR
        }
        try {
            centralLoggingManager?.emit(
                LogEvent(
                    operationId = operationId,
                    requestId = request.requestId,
                    level = level,
                    category = LogEventCategory.PROVIDER,
                    component = "ParallelExecutor",
                    eventName = "provider.request.${response.status.name.lowercase()}",
                    message = response.errorCode?.name ?: "Provider request ${response.status.name.lowercase()}",
                    status = status,
                    providerId = request.providerId,
                    modelId = request.modelId,
                    durationMs = response.latencyMs,
                    errorCode = response.errorCode?.name,
                    attributes = buildMap {
                        response.inputTokens?.let { put("input_tokens", it.toString()) }
                        response.outputTokens?.let { put("output_tokens", it.toString()) }
                        put("token_usage_known", (response.inputTokens != null || response.outputTokens != null).toString())
                    }
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Provider execution must not fail because a non-critical event could not be stored.
        }
    }

    private fun log(request: LLMRequest, code: ErrorCode, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.ERROR,
                errorCode = code,
                component = "ParallelExecutor",
                providerId = request.providerId,
                modelId = request.modelId,
                requestId = request.requestId,
                message = code.name,
                sanitizedExceptionMessage = message?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}

