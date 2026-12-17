package com.horchestra.embedding.local

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.domain.SemanticStatus
import com.horchestra.embedding.api.EmbeddingConnectionResult
import com.horchestra.embedding.api.EmbeddingModelDescriptor
import com.horchestra.embedding.api.EmbeddingProvider
import com.horchestra.embedding.api.EmbeddingResult
import com.horchestra.embedding.processing.EmbeddingPreprocessor
import com.horchestra.embedding.processing.VectorSimilarity
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * LOCAL-режим эмбеддингов (§9.6): строит векторы на устройстве, работает без
 * интернета, не передаёт текст наружу. Отмена и освобождение ресурсов делегируются
 * текущему [EmbeddingRuntime].
 *
 * Runtime можно горячо менять через [switchRuntime] — используется
 * [DefaultEmbeddingModelManager] ПОСЛЕ успешной валидации нового пакета (§36):
 * предыдущий runtime освобождается только когда новый уже готов к работе, чтобы не
 * оставить провайдер без модели в промежутке.
 */
class LocalEmbeddingProvider(
    initialRuntime: EmbeddingRuntime? = null,
    private val errorLogManager: ErrorLogManager? = null,
    private val appVersion: String = "unknown",
    private val centralLoggingManager: CentralLoggingManager? = null
) : EmbeddingProvider {

    private val mutex = Mutex() // защищает runtime от гонки switchRuntime() vs generateEmbedding()
    private var runtime: EmbeddingRuntime? = initialRuntime

    override suspend fun generateEmbedding(text: String): EmbeddingResult {
        mutex.lock()
        try {
            val rt = runtime ?: return unavailable()
            if (text.isBlank()) return invalid(rt, "Пустой запрос")
            val preprocessed = EmbeddingPreprocessor.preprocess(text, rt.maxInputTokens())
            if (preprocessed.chunks.isEmpty()) return invalid(rt, "Нормализованный текст пуст")
            val start = System.currentTimeMillis()
            return try {
                val chunkVectors = preprocessed.chunks.map { chunk -> rt.embed(chunk.text) }
                val aggregated = VectorSimilarity.meanNormalizeChunks(chunkVectors)
                    ?: return invalid(rt, "Нулевая/нечисловая норма при агрегации чанков")
                EmbeddingResult(
                    vector = aggregated, modelId = rt.modelId(), modelVersion = rt.modelVersion(),
                    dimensions = aggregated.size, normalized = true,
                    processingTimeMs = System.currentTimeMillis() - start, status = SemanticStatus.OK
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(ErrorCode.MODEL_LOAD_ERROR, "Ошибка вычисления локального эмбеддинга: ${e.javaClass.simpleName}")
                EmbeddingResult(
                    vector = null, modelId = rt.modelId(), modelVersion = rt.modelVersion(),
                    dimensions = rt.dimensions(), normalized = false,
                    processingTimeMs = System.currentTimeMillis() - start, status = SemanticStatus.MODEL_LOAD_ERROR
                )
            }
        } finally {
            mutex.unlock()
        }
    }
    override suspend fun generateEmbedding(text: String, operationContext: OperationContext): EmbeddingResult {
        val startedAt = System.currentTimeMillis()
        emitEmbeddingEvent(operationContext, "embedding.inference.started", LogEventStatus.STARTED)
        val result = try { generateEmbedding(text) } catch (cancelled: CancellationException) {
            emitEmbeddingEvent(operationContext, "embedding.inference.cancelled", LogEventStatus.CANCELLED,
                System.currentTimeMillis() - startedAt)
            throw cancelled
        }
        emitEmbeddingEvent(
            operationContext,
            if (result.status == SemanticStatus.OK) "embedding.inference.completed" else "embedding.inference.failed",
            if (result.status == SemanticStatus.OK) LogEventStatus.SUCCESS else LogEventStatus.FAILED,
            System.currentTimeMillis() - startedAt,
            mapOf("model_id" to result.modelId.take(96), "model_version" to result.modelVersion.take(96),
                "dimensions" to result.dimensions.toString(), "result_status" to result.status.name)
        )
        return result
    }

    private suspend fun emitEmbeddingEvent(
        context: OperationContext, eventName: String, status: LogEventStatus, durationMs: Long? = null,
        attributes: Map<String, String> = emptyMap()
    ) {
        try {
            centralLoggingManager?.emit(LogEvent(
                operationId = context.operationId, parentOperationId = context.parentOperationId,
                traceId = context.traceId, requestId = context.requestId, conversationId = context.conversationId,
                projectId = context.projectId, taskId = context.taskId,
                level = if (status == LogEventStatus.FAILED) LogLevel.WARNING else LogLevel.INFO,
                category = LogEventCategory.EMBEDDING, component = "LocalEmbeddingProvider",
                eventName = eventName, message = "Local embedding inference: ${status.name.lowercase()}",
                status = status, durationMs = durationMs, attributes = attributes
            ))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Logging failure must not change inference outcome. */ }
    }
    private fun log(code: ErrorCode, message: String) {
        errorLogManager?.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.WARNING,
                errorCode = code,
                component = "LocalEmbeddingProvider",
                message = code.name,
                sanitizedExceptionMessage = message, // текст сообщения не содержит текста запроса (§39.3)
                appVersion = appVersion,
                relatedToUserOperation = false
            )
        )
    }

    override suspend fun generateEmbeddings(texts: List<String>): List<EmbeddingResult> =
        texts.map { generateEmbedding(it) }

    override suspend fun testConnection(): EmbeddingConnectionResult {
        val rt = mutex.withLock { runtime }
        return if (rt != null) {
            EmbeddingConnectionResult(success = true, status = SemanticStatus.OK)
        } else {
            EmbeddingConnectionResult(success = false, status = SemanticStatus.MODEL_NOT_FOUND, message = "Локальная модель не установлена")
        }
    }

    override suspend fun getModelInfo(): EmbeddingModelDescriptor {
        val rt = mutex.withLock { runtime } ?: throw IllegalStateException("Локальная модель не установлена")
        return EmbeddingModelDescriptor(
            embeddingModelId = rt.modelId(),
            modelVersion = rt.modelVersion(),
            dimensions = rt.dimensions(),
            maxInputTokens = rt.maxInputTokens()
        )
    }

    /** Фоновый прогрев при запуске (§9.1) — вызывать из фоновой корутины, не блокируя главный экран. */
    suspend fun warmUp() {
        mutex.withLock { runtime }?.warmUp()
    }

    fun cancelCurrent() {
        runtime?.cancel()
    }

    /**
     * Переключение runtime ПОСЛЕ успешной проверки нового пакета (§36). Старый
     * runtime освобождается только после того, как новый уже установлен как
     * текущий — провайдер не остаётся без модели ни на одном шаге.
     */
    suspend fun switchRuntime(newRuntime: EmbeddingRuntime) {
        val old = mutex.withLock {
            val previous = runtime
            runtime = newRuntime
            previous
        }
        old?.release()
    }

    private fun unavailable() = EmbeddingResult(
        vector = null, modelId = "", modelVersion = "", dimensions = 0,
        normalized = false, processingTimeMs = 0, status = SemanticStatus.MODEL_NOT_FOUND
    )

    private fun invalid(rt: EmbeddingRuntime, reason: String): EmbeddingResult {
        log(ErrorCode.INVALID_VECTOR, reason)
        return EmbeddingResult(
            vector = null, modelId = rt.modelId(), modelVersion = rt.modelVersion(), dimensions = rt.dimensions(),
            normalized = false, processingTimeMs = 0, status = SemanticStatus.INVALID_VECTOR
        )
    }
}
