package com.horchestra.embedding.local

/**
 * Абстракция конкретного on-device inference runtime.
 */
interface EmbeddingRuntime {
    suspend fun embed(text: String): FloatArray
    fun dimensions(): Int
    fun modelId(): String
    fun modelVersion(): String
    fun maxInputTokens(): Int
    suspend fun warmUp()
    fun cancel()
    fun release()
}

/**
 * Manifest версионируемого пакета локальной модели.
 *
 * Для ONNX-пакетов контракт обязателен: обе контрольные суммы, имя выхода,
 * pooling и тип токенизатора должны быть заданы явно.
 */
data class LocalModelManifest(
    val embeddingModelId: String,
    val modelVersion: String,
    val dimensions: Int,
    val maxInputTokens: Int,
    val sha256: String,
    val minApiLevel: Int,
    val license: String?,
    val preparedAtIso8601: String?,
    val vocabSha256: String,
    val outputName: String,
    val pooling: String,
    val tokenizer: String
)

sealed class LocalModelValidationResult {
    data class Valid(val manifest: LocalModelManifest) : LocalModelValidationResult()
    data class Invalid(val reason: String) : LocalModelValidationResult()
}
