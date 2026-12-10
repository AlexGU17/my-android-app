package com.horchestra.providers.openaicompatible

import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.providers.*
import com.horchestra.providers.common.BaseHttpLLMProvider
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Обобщённый адаптер для произвольных OpenAI-совместимых API (§4), которые
 * пользователь подключает сам (указывает endpoint, ключ, список моделей через
 * ProviderManager/ModelManager) — например, локальные inference-серверы или
 * сторонние прокси с идентичным форматом Chat Completions.
 *
 * Отличие от [com.horchestra.providers.openai.OpenAIProvider] — endpoint и путь
 * запроса полностью настраиваемые, а не фиксированные на api.openai.com.
 */
class OpenAICompatibleProvider(
    config: ProviderConfig,
    httpClient: OkHttpClient,
    errorLogManager: ErrorLogManager,
    exceptionSanitizer: ExceptionSanitizer,
    appVersion: String,
    /**
     * null, если сервер без авторизации. Иначе собирается через
     * `ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.openAiCompatibleSecretId(config.providerId))`
     * — у каждого подключённого OpenAI-совместимого сервера свой секрет.
     */
    private val apiKeyProvider: (suspend () -> String)?,
    /** Путь относительно endpoint, по умолчанию "/v1/chat/completions". */
    private val chatCompletionsPath: String = "/v1/chat/completions"
) : BaseHttpLLMProvider(
    providerId = config.providerId,
    config = config,
    httpClient = httpClient,
    authenticationManager = null,
    errorLogManager = errorLogManager,
    exceptionSanitizer = exceptionSanitizer,
    appVersion = appVersion
) {
    override suspend fun getModels(): List<ModelInfo> =
        config.supportedModelIds.map { ModelInfo(providerId, it, it) }

    override suspend fun buildHttpRequest(request: LLMRequest, accessToken: String?, streaming: Boolean): Request {
        val bodyJson = buildJsonObject {
            put("stream", streaming)
            put("model", request.modelId)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("content", request.prompt)
                }
            }
            request.temperature?.let { put("temperature", it) }
            request.topP?.let { put("top_p", it) }
            request.maxOutputTokens?.let { put("max_tokens", it) }
            request.stopSequences?.let { stops ->
                putJsonArray("stop") { stops.forEach { add(it) } }
            }
        }

        val builder = Request.Builder()
            .url("${config.endpoint}$chatCompletionsPath")
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))

        apiKeyProvider?.let { builder.addHeader("Authorization", "Bearer ${it()}") }
        return builder.build()
    }

    override fun parseResponseBody(rawBody: String): ParsedBody {
        val root = Json.parseToJsonElement(rawBody).jsonObject
        val text = root["choices"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
        val usage = root["usage"]?.jsonObject
        return ParsedBody(
            text = text,
            inputTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull,
            outputTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull
        )
    }
}
