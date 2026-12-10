package com.horchestra.embedding.remote

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.domain.SemanticStatus
import com.horchestra.domain.Thresholds
import com.horchestra.embedding.api.EmbeddingConnectionResult
import com.horchestra.embedding.api.EmbeddingModelDescriptor
import com.horchestra.embedding.api.EmbeddingProvider
import com.horchestra.embedding.api.EmbeddingResult
import com.horchestra.embedding.processing.EmbeddingPreprocessor
import com.horchestra.embedding.processing.VectorSimilarity
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.LogEntry
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import kotlin.math.min
import kotlin.math.pow

/**
 * REMOTE-режим эмбеддингов (§9.6): OpenAI-совместимый embedding API, настраиваемые
 * endpoint/модель, защищённое хранение ключа (через SecurityManager/ProviderSecrets
 * — см. пакет security.*). Передача текста наружу разрешается ТОЛЬКО при явном
 * согласии пользователя — проверяется ДВАЖДЫ: Orchestrator не вызывает этот класс
 * вовсе при отсутствии согласия (см. Orchestrator.tryClassifySemantic), а сам класс
 * проверяет [consentProvider] ещё раз перед каждой отправкой — defense in depth,
 * на случай использования этого провайдера из другого места в будущем.
 *
 * Сетевые параметры по ТЗ (§9.6): timeout=15с; не более ОДНОГО повтора для
 * временных сетевых ошибок/HTTP 5xx, backoff 1–2с; HTTP 429 учитывает Retry-After,
 * не более одного повтора в пределах общего тайм-аута; 400/401/403/404/422 — без
 * повтора; 401 -> AUTH_ERROR.
 */
class RemoteEmbeddingProvider(
    private val httpClient: OkHttpClient,
    private val endpoint: String, // например https://api.openai.com
    private val modelId: String,
    private val maxInputTokens: Int,
    private val apiKeyProvider: suspend () -> String,
    /** Проверяется перед КАЖДОЙ отправкой — см. KDoc класса. */
    private val consentProvider: () -> Boolean,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String
) : EmbeddingProvider {

    // OpenAI-совместимые embedding API обычно не публикуют отдельную "версию" модели,
    // кроме её имени — используем modelId как modelVersion для совместимости (§16:
    // сравнение требует точного совпадения пары (embeddingModelId, modelVersion)).
    private val modelVersion = "remote"

    override suspend fun generateEmbedding(text: String): EmbeddingResult = generateEmbeddings(listOf(text)).first()

    override suspend fun generateEmbeddings(texts: List<String>): List<EmbeddingResult> {
        if (texts.isEmpty()) return emptyList()

        if (!consentProvider()) {
            log(ErrorCode.AUTH_ERROR, LogLevel.WARNING, "Отправка текста наружу запрещена — нет согласия пользователя (§9.6, §25)")
            return texts.map { disabledResult() }
        }

        return texts.map { generateOne(it) }
    }

    private suspend fun generateOne(text: String): EmbeddingResult {
        if (text.isBlank()) return invalidResult("Пустой запрос") // проверка пустого ввода (§37)

        val preprocessed = EmbeddingPreprocessor.preprocess(text, maxInputTokens)
        if (preprocessed.chunks.isEmpty()) return invalidResult("Нормализованный текст пуст")

        val start = System.currentTimeMillis()
        var attempt = 0

        while (true) {
            val outcome = try {
                withTimeout(Thresholds.RemoteEmbedding.TIMEOUT_SECONDS * 1000) {
                    callEmbeddingApi(preprocessed.chunks.map { it.text })
                }
            } catch (e: TimeoutCancellationException) {
                EmbeddingAttemptOutcome.TimedOut
            } catch (e: IOException) {
                EmbeddingAttemptOutcome.Retryable(SemanticStatus.ERROR, null)
            }

            when (outcome) {
                is EmbeddingAttemptOutcome.Success -> {
                    val aggregated = VectorSimilarity.meanNormalizeChunks(outcome.vectors)
                        ?: return invalidResult("Нулевая/нечисловая норма при агрегации чанков")
                    return EmbeddingResult(
                        vector = aggregated,
                        modelId = modelId,
                        modelVersion = modelVersion,
                        dimensions = aggregated.size,
                        normalized = true,
                        processingTimeMs = System.currentTimeMillis() - start,
                        status = SemanticStatus.OK
                    )
                }

                EmbeddingAttemptOutcome.TimedOut -> {
                    log(ErrorCode.TIMEOUT, LogLevel.WARNING, "Тайм-аут эмбеддинга ${Thresholds.RemoteEmbedding.TIMEOUT_SECONDS}с")
                    return statusResult(SemanticStatus.TIMEOUT)
                }

                is EmbeddingAttemptOutcome.Retryable -> {
                    if (attempt >= Thresholds.RemoteEmbedding.MAX_RETRIES) {
                        log(ErrorCode.NETWORK_ERROR, LogLevel.ERROR, "Повтор исчерпан (embedding)")
                        return statusResult(outcome.status)
                    }
                    val backoffSeconds = outcome.retryAfterSeconds?.toDouble()
                        ?: min(
                            Thresholds.RemoteEmbedding.BACKOFF_MIN_SECONDS.toDouble() * 2.0.pow(attempt),
                            Thresholds.RemoteEmbedding.BACKOFF_MAX_SECONDS.toDouble()
                        )
                    delay((backoffSeconds * 1000).toLong())
                    attempt += 1
                    continue
                }

                is EmbeddingAttemptOutcome.NonRetryable -> {
                    log(ErrorCode.INVALID_REQUEST, LogLevel.WARNING, "HTTP non-retryable: ${outcome.status}")
                    return statusResult(outcome.status)
                }
            }
        }
    }

    private suspend fun callEmbeddingApi(chunkTexts: List<String>): EmbeddingAttemptOutcome {
        val apiKey = try {
            apiKeyProvider()
        } catch (e: Exception) {
            return EmbeddingAttemptOutcome.NonRetryable(SemanticStatus.AUTH_ERROR)
        }

        val bodyJson = buildJsonObject {
            put("model", modelId)
            putJsonArray("input") { chunkTexts.forEach { add(it) } }
        }

        val request = Request.Builder()
            .url("$endpoint/v1/embeddings")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string().orEmpty()
                    val vectors = parseEmbeddingsResponse(body)
                    EmbeddingAttemptOutcome.Success(vectors)
                } else {
                    val retryAfter = response.header("Retry-After")?.toLongOrNull()
                    when (response.code) {
                        401 -> EmbeddingAttemptOutcome.NonRetryable(SemanticStatus.AUTH_ERROR)
                        429 -> EmbeddingAttemptOutcome.Retryable(SemanticStatus.RATE_LIMITED, retryAfter)
                        in 500..599 -> EmbeddingAttemptOutcome.Retryable(SemanticStatus.ERROR, null)
                        // 400/403/404/422 и прочие 4xx — без повтора (§9.6).
                        else -> EmbeddingAttemptOutcome.NonRetryable(SemanticStatus.ERROR)
                    }
                }
            }
        } catch (e: IOException) {
            EmbeddingAttemptOutcome.Retryable(SemanticStatus.ERROR, null)
        }
    }

    private fun parseEmbeddingsResponse(rawBody: String): List<FloatArray> {
        val root = Json.parseToJsonElement(rawBody).jsonObject
        val data = root["data"]?.jsonArray ?: return emptyList()
        // Сортировка по "index" — OpenAI-совместимый API может вернуть элементы не по порядку.
        return data.sortedBy { it.jsonObject["index"]?.jsonPrimitive?.intOrNull ?: 0 }
            .map { item ->
                val arr = item.jsonObject["embedding"]!!.jsonArray
                FloatArray(arr.size) { i -> arr[i].jsonPrimitive.content.toFloat() }
            }
    }

    override suspend fun testConnection(): EmbeddingConnectionResult {
        if (!consentProvider()) {
            return EmbeddingConnectionResult(success = false, status = SemanticStatus.ERROR, message = "Нет согласия на отправку текста наружу")
        }
        return try {
            val result = generateOne("ping")
            if (result.status == SemanticStatus.OK) {
                EmbeddingConnectionResult(success = true, status = SemanticStatus.OK)
            } else {
                EmbeddingConnectionResult(success = false, status = result.status, message = "Провайдер вернул ${result.status}")
            }
        } catch (e: Exception) {
            EmbeddingConnectionResult(success = false, status = SemanticStatus.ERROR, message = "Провайдер недоступен")
        }
    }

    override suspend fun getModelInfo(): EmbeddingModelDescriptor =
        EmbeddingModelDescriptor(
            embeddingModelId = modelId,
            modelVersion = modelVersion,
            dimensions = 0, // неизвестна до первого успешного вызова API — не кэшируется заранее
            maxInputTokens = maxInputTokens
        )

    private fun statusResult(status: SemanticStatus) = EmbeddingResult(
        vector = null, modelId = modelId, modelVersion = modelVersion, dimensions = 0,
        normalized = false, processingTimeMs = 0, status = status
    )

    private fun invalidResult(reason: String): EmbeddingResult {
        log(ErrorCode.INVALID_VECTOR, LogLevel.WARNING, reason)
        return statusResult(SemanticStatus.INVALID_VECTOR)
    }

    private fun disabledResult() = statusResult(SemanticStatus.DISABLED)

    private fun log(code: ErrorCode, level: LogLevel, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = level,
                errorCode = code,
                component = "RemoteEmbeddingProvider",
                message = code.name,
                sanitizedExceptionMessage = message?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = false
            )
        )
    }
}

private sealed class EmbeddingAttemptOutcome {
    data class Success(val vectors: List<FloatArray>) : EmbeddingAttemptOutcome()
    data class Retryable(val status: SemanticStatus, val retryAfterSeconds: Long?) : EmbeddingAttemptOutcome()
    data class NonRetryable(val status: SemanticStatus) : EmbeddingAttemptOutcome()
    object TimedOut : EmbeddingAttemptOutcome()
}
