package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.ConfidenceLevel
import com.horchestra.domain.SemanticStatus
import com.horchestra.domain.Thresholds
import com.horchestra.embedding.processing.SimilarityStatus
import com.horchestra.embedding.processing.VectorSimilarity

data class CategoryPrototype(
    val categoryId: Category,
    val prototypeId: String,
    val text: String,
    val prototypeSetVersion: String,
    val vector: FloatArray
)

data class SemanticClassificationResult(
    val status: SemanticStatus,
    val primaryCategory: Category?,
    val rawScoreByCategory: Map<Category, Double>,
    val calibratedScoreByCategory: Map<Category, Double>,
    val confidence: ConfidenceLevel,
    val embeddingModelId: String?,
    val modelVersion: String?,
    val prototypeSetVersion: String?,
    val calibrationVersion: String?
)

interface CalibrationFunction {
    val calibrationVersion: String
    val embeddingModelId: String
    val modelVersion: String
    val prototypeSetVersion: String
    fun calibrate(rawScore: Double): Double
}

interface PrototypeRepository {
    fun loadPrototypes(embeddingModelId: String, modelVersion: String): Map<Category, List<CategoryPrototype>>?
    fun loadCalibration(embeddingModelId: String, modelVersion: String, prototypeSetVersion: String): CalibrationFunction?
}

class SemanticRouter(
    private val prototypeRepository: PrototypeRepository,
    private val embeddingModelId: String,
    private val embeddingModelVersion: String
) {
    init {
        require(embeddingModelId.isNotBlank()) { "embeddingModelId не может быть пустым" }
        require(embeddingModelVersion.isNotBlank()) { "modelVersion не может быть пустой" }
    }

    /** Входной вектор обязан быть конечным, ненулевым и L2-нормализованным. */
    fun classify(queryVector: FloatArray): SemanticClassificationResult {
        if (queryVector.isEmpty() || !VectorSimilarity.isFiniteNonZeroNorm(queryVector)) {
            return invalidVector()
        }
        val norm = kotlin.math.sqrt(queryVector.sumOf { it.toDouble() * it.toDouble() })
        if (kotlin.math.abs(norm - 1.0) > NORMALIZATION_TOLERANCE) return invalidVector()

        val prototypesByCategory = try {
            prototypeRepository.loadPrototypes(embeddingModelId, embeddingModelVersion)
        } catch (_: Exception) {
            return unavailable(SemanticStatus.UNAVAILABLE)
        } ?: return unavailable(SemanticStatus.UNAVAILABLE)

        if (prototypesByCategory.isEmpty()) return unavailable(SemanticStatus.UNAVAILABLE)

        val all = prototypesByCategory.values.flatten()
        if (all.isEmpty()) return unavailable(SemanticStatus.UNAVAILABLE)
        val dimensions = queryVector.size
        val setVersions = all.map { it.prototypeSetVersion }.toSet()
        if (setVersions.size != 1 || setVersions.single().isBlank()) {
            return unavailable(SemanticStatus.MODEL_INCOMPATIBLE)
        }
        if (all.any {
                it.vector.size != dimensions ||
                    !VectorSimilarity.isFiniteNonZeroNorm(it.vector) ||
                    it.prototypeSetVersion != setVersions.single() ||
                    it.prototypeId.isBlank()
            }) {
            return unavailable(SemanticStatus.MODEL_INCOMPATIBLE)
        }

        // Prototypes must be normalized at the repository boundary; normalize defensively
        // to protect cosine scoring from malformed but finite vectors.
        val rawScores = linkedMapOf<Category, Double>()
        for ((category, prototypes) in prototypesByCategory) {
            if (category == Category.UNKNOWN || prototypes.isEmpty()) continue
            val vectors = prototypes.mapNotNull { VectorSimilarity.l2Normalize(it.vector) }
            if (vectors.size != prototypes.size) return unavailable(SemanticStatus.INVALID_VECTOR)
            val score = VectorSimilarity.maxSimilarity(queryVector, vectors)
            if (score.status == SimilarityStatus.OK && score.value != null) {
                rawScores[category] = score.value
            }
        }
        if (rawScores.isEmpty()) return unavailable(SemanticStatus.UNAVAILABLE)

        val prototypeSetVersion = setVersions.single()
        val calibration = try {
            prototypeRepository.loadCalibration(embeddingModelId, embeddingModelVersion, prototypeSetVersion)
        } catch (_: Exception) {
            null
        }?.takeIf {
            it.embeddingModelId == embeddingModelId &&
                it.modelVersion == embeddingModelVersion &&
                it.prototypeSetVersion == prototypeSetVersion &&
                it.calibrationVersion.isNotBlank()
        }

        val calibrated = if (calibration == null) emptyMap() else try {
            rawScores.mapValues { (_, score) ->
                calibration.calibrate(score).also { require(it.isFinite() && it in 0.0..1.0) }
            }
        } catch (_: Exception) {
            emptyMap()
        }

        val ranked = rawScores.entries.sortedByDescending { it.value }
        val top = ranked.first()
        val secondScore = ranked.getOrNull(1)?.value ?: -1.0
        val confidence = computeConfidence(top.value, top.value - secondScore)

        return SemanticClassificationResult(
            status = SemanticStatus.OK,
            primaryCategory = top.key,
            rawScoreByCategory = rawScores,
            calibratedScoreByCategory = calibrated,
            confidence = confidence,
            embeddingModelId = embeddingModelId,
            modelVersion = embeddingModelVersion,
            prototypeSetVersion = prototypeSetVersion,
            calibrationVersion = calibration?.calibrationVersion?.takeIf { calibrated.isNotEmpty() }
        )
    }

    private fun computeConfidence(topScore: Double, gap: Double): ConfidenceLevel = when {
        topScore >= Thresholds.Semantic.HIGH_S_C && gap >= Thresholds.Semantic.HIGH_GAP -> ConfidenceLevel.HIGH
        topScore >= Thresholds.Semantic.ACCEPT_S_C && gap >= Thresholds.Semantic.MEDIUM_GAP -> ConfidenceLevel.MEDIUM
        topScore >= Thresholds.Semantic.ACCEPT_S_C -> ConfidenceLevel.MEDIUM
        else -> ConfidenceLevel.LOW
    }

    private fun invalidVector() = unavailable(SemanticStatus.INVALID_VECTOR)

    private fun unavailable(status: SemanticStatus) = SemanticClassificationResult(
        status = status,
        primaryCategory = null,
        rawScoreByCategory = emptyMap(),
        calibratedScoreByCategory = emptyMap(),
        confidence = ConfidenceLevel.LOW,
        embeddingModelId = embeddingModelId,
        modelVersion = embeddingModelVersion,
        prototypeSetVersion = null,
        calibrationVersion = null
    )

    companion object {
        private const val NORMALIZATION_TOLERANCE = 0.02
    }
}
