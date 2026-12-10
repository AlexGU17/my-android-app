package com.horchestra.providers.qwen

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
 * Адаптер Qwen (§4) — через OpenAI-совместимый режим DashScope
 * (dashscope.aliyuncs.com/compatible-mode/v1/chat/completions).
 */
class QwenProvider(
    config: ProviderConfig,
    httpClient: OkHttpClient,
    errorLogManager: ErrorLogManager,
    exceptionSanitizer: ExceptionSanitizer,
    appVersion: String,
    /** Собирается через `ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.QWEN_API_KEY)`. */
    private val apiKeyProvider: suspend () -> String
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
        val apiKey = apiKeyProvider()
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

        return Request.Builder()
            .url(
                if (config.endpoint.trimEnd('/').endsWith("/compatible-mode/v1")) {
                    "${config.endpoint.trimEnd('/')}/chat/completions"
                } else {
                    "${config.endpoint.trimEnd('/')}/compatible-mode/v1/chat/completions"
                }
            )
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()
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

    companion object {
        fun defaultParameterRanges() = SupportedParameterRanges(
            temperatureRange = 0.0..2.0,
            topPRange = 0.0..1.0,
            maxOutputTokensRange = 1..8192,
            supportsStopSequences = true
        )
    }
}
