package com.horchestra.providers

import com.horchestra.domain.ErrorCode

/**
 * Единый контракт провайдера LLM (§4).
 * Архитектура должна позволять добавлять новые провайдеры без изменения Orchestrator —
 * поэтому Orchestrator/ParallelExecutor зависят только от этого интерфейса.
 */
interface LLMProvider {
    val providerId: String

    /**
     * Explicit opt-in capabilities. The empty default preserves source compatibility
     * for existing adapters and prevents unverified features being advertised.
     */
    val capabilities: ProviderCapabilities get() = ProviderCapabilities.NONE

    suspend fun getModels(): List<ModelInfo>

    /** Каждый запрос должен содержать индивидуальные providerId и modelId (§4). */
    suspend fun sendRequest(request: LLMRequest): LLMResponse

    /** Emits provider-native streaming deltas as they arrive. Non-streaming adapters retain a safe fallback. */
    suspend fun sendRequestStreaming(request: LLMRequest, onDelta: suspend (String) -> Unit): LLMResponse {
        val response = sendRequest(request)
        if (response.status == ResponseStatus.SUCCESS) response.rawText?.let { onDelta(it) }
        return response
    }

    suspend fun testConnection(): ConnectionResult
}

enum class AuthType { API_KEY, OAUTH2, NONE }

/**
 * Хранимая конфигурация провайдера (§4): идентификатор, endpoint, тип авторизации,
 * список моделей, состояние подключения, поддерживаемые параметры.
 * API-ключи/токены сюда не входят — они живут только в SecurityManager (§25).
 */
data class ProviderConfig(
    val providerId: String,
    val displayName: String,
    val endpoint: String,
    val authType: AuthType,
    val supportedModelIds: List<String>,
    val connectionState: ConnectionState,
    /** Диапазоны/ограничения параметров для валидации перед отправкой (§4). */
    val supportedParameterRanges: SupportedParameterRanges
)

enum class ConnectionState { UNKNOWN, CONNECTED, DISCONNECTED, ERROR }

data class SupportedParameterRanges(
    val temperatureRange: ClosedFloatingPointRange<Double>? = null,
    val topPRange: ClosedFloatingPointRange<Double>? = null,
    val maxOutputTokensRange: IntRange? = null,
    val supportsStopSequences: Boolean = true
)

data class ModelInfo(
    val providerId: String,
    val modelId: String,
    val displayName: String,
    val contextWindow: Int? = null
)

/**
 * Запрос к модели. Адаптер обязан валидировать temperature/topP/maxOutputTokens/stopSequences
 * по диапазонам провайдера ДО сетевого вызова (§4); неподдерживаемые параметры либо не
 * передаются, либо преобразуются только по документированным правилам адаптера.
 */
data class LLMRequest(
    val requestId: String,
    val providerId: String,
    val modelId: String,
    val prompt: String,
    val temperature: Double? = null,
    val topP: Double? = null,
    val maxOutputTokens: Int? = null,
    val stopSequences: List<String>? = null,
    /** Индивидуальный тайм-аут этой модели — не отменяет остальные (§12). */
    val timeoutMs: Long,
    /** Shared orchestration identifier; null preserves compatibility for direct adapter callers. */
    val operationId: String? = null
)

enum class ResponseStatus { SUCCESS, RATE_LIMITED, TIMEOUT, CANCELLED, ERROR }

data class LLMResponse(
    val requestId: String,
    val providerId: String,
    val modelId: String,
    val status: ResponseStatus,
    val rawText: String? = null,
    val errorCode: ErrorCode? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    /**
     * latencyMs: от начала отправки HTTP-запроса до полного чтения ответа;
     * подготовка маршрута и ожидание Semaphore НЕ включаются (§22).
     */
    val latencyMs: Long? = null,
    /** Correlates this model attempt with its parent orchestration operation. */
    val operationId: String? = null
)

data class ConnectionResult(
    val providerId: String,
    val success: Boolean,
    val errorCode: ErrorCode? = null,
    val message: String? = null
)
