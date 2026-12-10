package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.ConfidenceLevel
import com.horchestra.domain.SemanticStatus
import com.horchestra.domain.Thresholds
import com.horchestra.embedding.processing.SimilarityStatus
import com.horchestra.embedding.processing.VectorSimilarity

/**
 * Эталонное описание категории (§9.1). Для unknown эталоны не создаются.
 */
data class CategoryPrototype(
    val categoryId: Category,
    val prototypeId: String,
    val text: String,
    val prototypeSetVersion: String,
    val vector: FloatArray
)

/**
 * Результат семантической классификации (§9.1-9.3).
 * semantic_confidence НЕ является вероятностью правильности.
 */
data class SemanticClassificationResult(
    val status: SemanticStatus,
    val primaryCategory: Category?,
    /** Сырой S_c основной категории, ∈ [-1,1]. Линейное преобразование к [0,1] НЕ применяется (§9.2). */
    val rawScoreByCategory: Map<Category, Double>,
    /** Калиброванная S_cal_c, ∈ [0,1]. Пусто, если калибровка недоступна. */
    val calibratedScoreByCategory: Map<Category, Double>,
    val confidence: ConfidenceLevel,
    val embeddingModelId: String?,
    val modelVersion: String?,
    val prototypeSetVersion: String?,
    val calibrationVersion: String?
)

/**
 * Калибровочная функция S_c -> S_cal_c, привязанная к (embeddingModelId, modelVersion,
 * prototypeSetVersion) (§9.2). Обучается/подбирается только на train, конфигурация — по
 * validation, test — один раз для итоговой независимой оценки (§31). Не редактируется
 * пользователем, не хранится в DataStore (§26) — поставляется как версионируемый ресурс.
 */
interface CalibrationFunction {
    val calibrationVersion: String
    val embeddingModelId: String
    val modelVersion: String
    val prototypeSetVersion: String

    fun calibrate(rawScore: Double): Double // -> [0,1]
}

/** Поставщик эталонов и (опционально) совместимой калибровки для текущей модели эмбеддингов. */
interface PrototypeRepository {
    /** Полнота проверяется при сборке/инициализации: должны быть все категории, кроме UNKNOWN (§9.4). */
    fun loadPrototypes(embeddingModelId: String, modelVersion: String): Map<Category, List<CategoryPrototype>>?

    fun loadCalibration(embeddingModelId: String, modelVersion: String, prototypeSetVersion: String): CalibrationFunction?
}

class SemanticRouter(
    private val prototypeRepository: PrototypeRepository,
    private val embeddingModelId: String,
    private val embeddingModelVersion: String
) {

    /** [queryVector] — уже L2-нормализованный вектор запроса (см. EmbeddingProvider §9.7). */
    fun classify(queryVector: FloatArray): SemanticClassificationResult {
        val prototypesByCategory = prototypeRepository.loadPrototypes(embeddingModelId, embeddingModelVersion)

        // §9.4: если эталонов нет ни для одной категории либо набор не загружен/несовместим -> UNAVAILABLE.
        if (prototypesByCategory.isNullOrEmpty()) {
            return unavailable()
        }

        val rawScores = mutableMapOf<Category, Double>()
        for ((category, prototypes) in prototypesByCategory) {
            if (prototypes.isEmpty()) continue // категория без эталонов исключается, НЕ получает 0 (§9.4)
            val result = VectorSimilarity.maxSimilarity(queryVector, prototypes.map { it.vector })
            if (result.status == SimilarityStatus.OK && result.value != null) {
                rawScores[category] = result.value
            }
        }

        if (rawScores.isEmpty()) {
            return unavailable()
        }

        val prototypeSetVersion = prototypesByCategory.values.firstOrNull()?.firstOrNull()?.prototypeSetVersion
        val calibration = prototypeSetVersion?.let {
            prototypeRepository.loadCalibration(embeddingModelId, embeddingModelVersion, it)
        }

        val ranked = rawScores.entries.sortedByDescending { it.value }
        val top = ranked.first()
        val second = ranked.getOrNull(1)

        // Без совместимой калибровки HYBRID не использует семантический вклад (§9.2);
        // SemanticRouter тем не менее возвращает статус OK с сырыми баллами, калибровка — null.
        val calibratedScores = if (calibration != null) {
            rawScores.mapValues { calibration.calibrate(it.value) }
        } else {
            emptyMap()
        }

        val confidence = computeConfidence(top.value, top.value - (second?.value ?: Double.NEGATIVE_INFINITY))

        return SemanticClassificationResult(
            status = SemanticStatus.OK,
            primaryCategory = top.key,
            rawScoreByCategory = rawScores,
            calibratedScoreByCategory = calibratedScores,
            confidence = confidence,
            embeddingModelId = embeddingModelId,
            modelVersion = embeddingModelVersion,
            prototypeSetVersion = prototypeSetVersion,
            calibrationVersion = calibration?.calibrationVersion
        )
    }

    /** Уровни уверенности по сырому S_c до калибровки (§9.3, до калибровки используются эти же пороги). */
    private fun computeConfidence(topScore: Double, gap: Double): ConfidenceLevel {
        return when {
            topScore >= Thresholds.Semantic.HIGH_S_C && gap >= Thresholds.Semantic.HIGH_GAP -> ConfidenceLevel.HIGH
            topScore >= Thresholds.Semantic.ACCEPT_S_C && gap >= Thresholds.Semantic.MEDIUM_GAP -> ConfidenceLevel.MEDIUM
            topScore >= Thresholds.Semantic.ACCEPT_S_C -> ConfidenceLevel.MEDIUM // неоднозначность с max S_c >= 0.50 -> MEDIUM (§9.3)
            else -> ConfidenceLevel.LOW
        }
    }

    private fun unavailable() = SemanticClassificationResult(
        status = SemanticStatus.UNAVAILABLE,
        primaryCategory = null,
        rawScoreByCategory = emptyMap(),
        calibratedScoreByCategory = emptyMap(),
        confidence = ConfidenceLevel.LOW,
        embeddingModelId = embeddingModelId,
        modelVersion = embeddingModelVersion,
        prototypeSetVersion = null,
        calibrationVersion = null
    )
}
