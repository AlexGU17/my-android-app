package com.horchestra.providers.gigachat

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
 * Адаптер GigaChat (Сбер, §4). Использует [GigaChatAuthenticationManager] для OAuth2:
 * accessToken передаётся базовым классом из getCachedAccessToken/refreshAccessToken (§12).
 *
 * Примечание по сети: прод-эндпоинт GigaChat в ряде конфигураций требует доверия к
 * корневому сертификату Минцифры России — [httpClient] для этого класса следует
 * создавать через [GigaChatHttpClientFactory.create], а не
 * [BaseHttpLLMProvider.defaultHttpClient] (см. KDoc фабрики).
 */
class GigaChatProvider(
    config: ProviderConfig,
    httpClient: OkHttpClient,
    authenticationManager: GigaChatAuthenticationManager,
    errorLogManager: ErrorLogManager,
    exceptionSanitizer: ExceptionSanitizer,
    appVersion: String
) : BaseHttpLLMProvider(
    providerId = config.providerId,
    config = config,
    httpClient = httpClient,
    authenticationManager = authenticationManager,
    errorLogManager = errorLogManager,
    exceptionSanitizer = exceptionSanitizer,
    appVersion = appVersion
) {
    override suspend fun getModels(): List<ModelInfo> =
        config.supportedModelIds.map { ModelInfo(providerId, it, it) }

    override suspend fun buildHttpRequest(request: LLMRequest, accessToken: String?, streaming: Boolean): Request {
        val token = accessToken
            ?: (authenticationManager as GigaChatAuthenticationManager).refreshAccessToken(providerId)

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
        }

        return Request.Builder()
            .url("${config.endpoint}/v1/chat/completions")
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Content-Type", "application/json")
            .addHeader("User-Agent", "H-Orchestra-Android")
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
        /** GigaChat не поддерживает stopSequences в API — документированное правило адаптера (§4). */
        fun defaultParameterRanges() = SupportedParameterRanges(
            temperatureRange = 0.0..2.0,
            topPRange = 0.0..1.0,
            maxOutputTokensRange = 1..8192,
            supportsStopSequences = false
        )
    }
}
