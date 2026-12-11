package com.horchestra.providers.yandexgpt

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
 * Адаптер YandexGPT (§4) — Yandex Cloud Foundation Models API.
 * Формат тела запроса/ответа отличается от OpenAI-подобного: modelUri вместо model,
 * completionOptions вместо temperature/max_tokens на верхнем уровне, usage-поля — строки.
 * Авторизация — статический API-ключ ("Api-Key <key>") либо IAM-токен ("Bearer <token>");
 * здесь используется API-ключ (без OAuth-обновления, как в OpenAI-адаптере) —
 * IAM-токен подключается через отдельный AuthenticationManager по аналогии с GigaChat,
 * если потребуется сервисный аккаунт вместо статического ключа.
 */
class YandexGptProvider(
    config: ProviderConfig,
    httpClient: OkHttpClient,
    errorLogManager: ErrorLogManager,
    exceptionSanitizer: ExceptionSanitizer,
    appVersion: String,
    private val folderId: String,
    /** Собирается через `ProviderSecrets.apiKeyProvider(securityManager, ProviderSecrets.YANDEXGPT_API_KEY)`. */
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
        if (folderId.isBlank()) {
            throw AuthException(
                com.horchestra.domain.ErrorCode.INVALID_REQUEST,
                "YandexGPT folder ID is not configured",
                stage = "provider_configuration"
            )
        }
        val apiKey = apiKeyProvider()
        if (apiKey.isBlank()) {
            throw AuthException(
                com.horchestra.domain.ErrorCode.AUTH_ERROR,
                "YandexGPT API key is empty",
                stage = "provider_credentials"
            )
        }

        val bodyJson = buildJsonObject {
            put("modelUri", "gpt://$folderId/${request.modelId}")
            putJsonObject("completionOptions") {
                put("stream", streaming)
                put("temperature", request.temperature ?: 0.6)
                request.maxOutputTokens?.let { put("maxTokens", it.toString()) }
            }
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("text", request.prompt)
                }
            }
        }

        return Request.Builder()
            .url("${config.endpoint}/foundationModels/v1/completion")
            .addHeader("Authorization", "Api-Key $apiKey")
            .addHeader("x-folder-id", folderId)
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    override fun extractStreamDelta(data: String): String? {
        return runCatching {
            val root = Json.parseToJsonElement(data).jsonObject
            root["result"]?.jsonObject?.get("alternatives")?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("message")?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
        }.getOrNull()
    }

    override fun parseResponseBody(rawBody: String): ParsedBody {
        val root = Json.parseToJsonElement(rawBody).jsonObject
        val result = root["result"]?.jsonObject
        val text = result?.get("alternatives")?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("message")?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
        val usage = result?.get("usage")?.jsonObject
        return ParsedBody(
            text = text,
            // usage-поля у Yandex приходят строками — парсим безопасно.
            inputTokens = usage?.get("inputTextTokens")?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
            outputTokens = usage?.get("completionTokens")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        )
    }

    companion object {
        /** topP у YandexGPT API не поддерживается на момент ТЗ — не передаётся (§4). */
        fun defaultParameterRanges() = SupportedParameterRanges(
            temperatureRange = 0.0..1.0,
            topPRange = null,
            maxOutputTokensRange = 1..8000,
            supportsStopSequences = false
        )
    }
}
