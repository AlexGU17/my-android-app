package com.horchestra.providers.openai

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
 * Адаптер OpenAI (§4). API-ключ передаётся через заголовок Authorization — сам ключ
 * извлекается из защищённого хранилища вызывающей стороной и передаётся как accessToken
 * через [AuthenticationManager] ИЛИ напрямую через конструктор для провайдеров без OAuth
 * (OpenAI использует статический API-ключ, а не OAuth2 — поэтому authenticationManager
 * здесь не участвует в refresh-потоке §12). apiKeyProvider собирается через
 * `ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.OPENAI_API_KEY)`.
 */
class OpenAIProvider(
    config: ProviderConfig,
    httpClient: OkHttpClient,
    errorLogManager: ErrorLogManager,
    exceptionSanitizer: ExceptionSanitizer,
    appVersion: String,
    private val apiKeyProvider: suspend () -> String
) : BaseHttpLLMProvider(
    providerId = config.providerId,
    config = config,
    httpClient = httpClient,
    authenticationManager = null, // статический ключ, не OAuth2 — 401 здесь не восстановим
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
            .url("${config.endpoint}/v1/chat/completions")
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
        /** Диапазоны параметров OpenAI Chat Completions, используемые для валидации (§4). */
        fun defaultParameterRanges() = SupportedParameterRanges(
            temperatureRange = 0.0..2.0,
            topPRange = 0.0..1.0,
            maxOutputTokensRange = 1..128_000,
            supportsStopSequences = true
        )
    }
}
