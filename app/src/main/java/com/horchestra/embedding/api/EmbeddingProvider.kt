package com.horchestra.embedding.api

import com.horchestra.domain.SemanticStatus
import com.horchestra.logging.OperationContext

/**
 * Единый интерфейс провайдера эмбеддингов — локального и удалённого (§9.6).
 */
interface EmbeddingProvider {

    suspend fun generateEmbedding(text: String): EmbeddingResult

    /** Correlated variant for Core operations; adapters may override to emit subsystem telemetry. */
    suspend fun generateEmbedding(text: String, operationContext: OperationContext): EmbeddingResult =
        generateEmbedding(text)

    suspend fun generateEmbeddings(texts: List<String>): List<EmbeddingResult>

    suspend fun testConnection(): EmbeddingConnectionResult

    suspend fun getModelInfo(): EmbeddingModelDescriptor
}

/**
 * EmbeddingResult (§9.6). Проверяется на размерность, конечность значений (NaN/Infinity),
 * нормализацию и совместимость моделей перед использованием.
 *
 * Нормализация (§9.7): provider обязан вернуть L2-нормализованный вектор единичной нормы.
 * Если runtime/API вернул ненормированный вектор — провайдер сам выполняет L2-нормализацию
 * и ставит normalized=true. Если норма нулевая или нечисловая (NaN/Infinity) — результат
 * отклоняется со статусом INVALID_VECTOR (см. status).
 */
data class EmbeddingResult(
    val vector: FloatArray?,
    val modelId: String,
    val modelVersion: String,
    val dimensions: Int,
    val normalized: Boolean,
    val processingTimeMs: Long,
    val status: SemanticStatus = SemanticStatus.OK
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddingResult) return false
        return vector.contentEquals(other.vector) &&
            modelId == other.modelId &&
            modelVersion == other.modelVersion &&
            dimensions == other.dimensions &&
            normalized == other.normalized &&
            status == other.status
    }

    override fun hashCode(): Int {
        var result = vector?.contentHashCode() ?: 0
        result = 31 * result + modelId.hashCode()
        result = 31 * result + modelVersion.hashCode()
        result = 31 * result + dimensions
        result = 31 * result + normalized.hashCode()
        result = 31 * result + status.hashCode()
        return result
    }
}

data class EmbeddingConnectionResult(
    val success: Boolean,
    val status: SemanticStatus,
    val message: String? = null
)

/**
 * Идентичность модели эмбеддингов — ключ совместимости для сравнения векторов (§16):
 * сравнение разрешено только при ПОЛНОМ совпадении пары (embeddingModelId, modelVersion).
 */
data class EmbeddingModelDescriptor(
    val embeddingModelId: String,
    val modelVersion: String,
    val dimensions: Int,
    val maxInputTokens: Int
)

/**
 * Конфигурация режима эмбеддингов, хранимая в DataStore (§26).
 */
data class EmbeddingConfig(
    val enabled: Boolean,
    val mode: com.horchestra.domain.EmbeddingMode,
    val localModelId: String?,
    val remoteProviderId: String?,
    val remoteModelId: String?,
    val hybridLexicalWeight: Double = com.horchestra.domain.Thresholds.Hybrid.DEFAULT_ALPHA,
    val hybridSemanticWeight: Double = com.horchestra.domain.Thresholds.Hybrid.DEFAULT_BETA,
    /** Передача текста наружу разрешается только при явном согласии пользователя (§9.6, §25). */
    val allowRemoteTextProcessing: Boolean = false
)
