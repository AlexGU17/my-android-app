package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.ConfidenceLevel
import com.horchestra.domain.FallbackReason
import com.horchestra.domain.SemanticStatus
import com.horchestra.domain.Thresholds

data class HybridClassificationResult(
    val primaryCategory: Category,
    val additionalCategories: List<Category>,
    val hybridScoreByCategory: Map<Category, Double>, // H_c, хранится как hybrid_score для primary (§23)
    val confidence: ConfidenceLevel,
    /** true только при фактической замене lexical unknown/LOW на семантическую категорию (§9.5, §23). */
    val semanticOverride: Boolean,
    val classifiersDisagree: Boolean, // оба доступны и выбрали разные известные категории, либо один unknown (§23)
    val fallbackUsed: Boolean,
    val fallbackReason: FallbackReason?,
    val semanticAvailable: Boolean,
    val embeddingModelId: String?,
    val modelVersion: String?,
    val prototypeSetVersion: String?,
    val calibrationVersion: String?
)

/**
 * HybridRouter объединяет LexicalRouter (всегда выполняется, §28) и, если включено,
 * SemanticRouter. H_c=(α·L_c+β·S_cal_c)/(α+β); если семантика недоступна/калибровка не
 * завершена — H_c=L_c (сырой S_c напрямую НЕ подставляется, §9.6).
 */
class HybridRouter(
    private val alpha: Double = Thresholds.Hybrid.DEFAULT_ALPHA,
    private val beta: Double = Thresholds.Hybrid.DEFAULT_BETA
) {
    init {
        require(alpha >= 0.0 && beta >= 0.0 && alpha + beta > 0.0) {
            "Веса HYBRID должны быть неотрицательны, сумма > 0 (§26)"
        }
    }

    fun combine(
        lexical: LexicalClassificationResult,
        semantic: SemanticClassificationResult?
    ): HybridClassificationResult {
        val semanticUsable = semantic != null &&
            semantic.status == SemanticStatus.OK &&
            semantic.calibrationVersion != null // калибровка обязательна для вклада в HYBRID (§9.2)

        // classifiers_disagree (§23): оба доступны и выбрали разные известные категории,
        // либо один unknown, а другой — известная категория. Если оба unknown или один
        // недоступен -> false.
        val classifiersDisagree = if (semantic != null && semantic.status == SemanticStatus.OK && semantic.primaryCategory != null) {
            val lexKnown = lexical.primaryCategory != Category.UNKNOWN
            val semKnown = semantic.primaryCategory != Category.UNKNOWN
            when {
                lexKnown && semKnown -> lexical.primaryCategory != semantic.primaryCategory
                lexKnown != semKnown -> true // один unknown, другой известная
                else -> false // оба unknown
            }
        } else false

        // §9.5: правило спасения unknown/LOW лексической категории.
        if (semanticUsable &&
            (lexical.primaryCategory == Category.UNKNOWN || lexical.confidence == ConfidenceLevel.LOW) &&
            semantic!!.confidence == ConfidenceLevel.HIGH &&
            semantic.primaryCategory != null
        ) {
            val hScores = buildHybridScores(lexical, semantic)
            return HybridClassificationResult(
                primaryCategory = semantic.primaryCategory,
                additionalCategories = emptyList(),
                hybridScoreByCategory = hScores,
                confidence = ConfidenceLevel.HIGH,
                semanticOverride = true,
                classifiersDisagree = classifiersDisagree,
                fallbackUsed = false,
                fallbackReason = null,
                semanticAvailable = true,
                embeddingModelId = semantic.embeddingModelId,
                modelVersion = semantic.modelVersion,
                prototypeSetVersion = semantic.prototypeSetVersion,
                calibrationVersion = semantic.calibrationVersion
            )
        }

        // MEDIUM: категория добавляется как дополнительная, замена НЕ выполняется (§9.5).
        val additionalFromSemanticMedium =
            if (semanticUsable && semantic!!.confidence == ConfidenceLevel.MEDIUM && semantic.primaryCategory != null) {
                listOf(semantic.primaryCategory)
            } else emptyList()

        val hScores = if (semanticUsable) buildHybridScores(lexical, semantic!!) else
            lexical.scoresByCategory // H_c = L_c, если семантика недоступна (§9.6)

        val ranked = hScores.entries.sortedByDescending { it.value }
        val top = ranked.firstOrNull()
        val second = ranked.getOrNull(1)

        if (top == null || top.value < Thresholds.Hybrid.MIN_PRIMARY_SCORE) {
            return result(
                primary = Category.UNKNOWN,
                additional = additionalFromSemanticMedium,
                scores = hScores,
                confidence = ConfidenceLevel.LOW,
                override = false,
                disagree = classifiersDisagree,
                semantic = semantic,
                semanticUsable = semanticUsable
            )
        }

        val gap = top.value - (second?.value ?: 0.0)
        val confidence = when {
            top.value >= Thresholds.Hybrid.HIGH && gap >= Thresholds.Hybrid.MIN_GAP_UNAMBIGUOUS -> ConfidenceLevel.HIGH
            top.value >= Thresholds.Hybrid.MEDIUM -> ConfidenceLevel.MEDIUM
            else -> ConfidenceLevel.LOW
        }

        val competing = ranked.drop(1)
            .filter { top.value - it.value <= Thresholds.Hybrid.MAX_GAP_COMPETING }
            .map { it.key }

        // При конфликте двух уверенных разных категорий — расширенный маршрут выбирает RouteManager;
        // здесь фиксируем расхождение через additionalCategories/classifiersDisagree.
        return result(
            primary = top.key,
            additional = (competing + additionalFromSemanticMedium).distinct(),
            scores = hScores,
            confidence = confidence,
            override = false,
            disagree = classifiersDisagree,
            semantic = semantic,
            semanticUsable = semanticUsable
        )
    }

    private fun buildHybridScores(
        lexical: LexicalClassificationResult,
        semantic: SemanticClassificationResult
    ): Map<Category, Double> {
        val categories = lexical.scoresByCategory.keys + semantic.calibratedScoreByCategory.keys
        return categories.associateWith { c ->
            val l = lexical.scoresByCategory[c] ?: 0.0
            val s = semantic.calibratedScoreByCategory[c] ?: 0.0
            (alpha * l + beta * s) / (alpha + beta)
        }
    }

    private fun result(
        primary: Category,
        additional: List<Category>,
        scores: Map<Category, Double>,
        confidence: ConfidenceLevel,
        override: Boolean,
        disagree: Boolean,
        semantic: SemanticClassificationResult?,
        semanticUsable: Boolean
    ): HybridClassificationResult {
        val fallbackReason = if (!semanticUsable) {
            when (semantic?.status) {
                null -> FallbackReason.EMBEDDINGS_DISABLED
                SemanticStatus.UNAVAILABLE -> FallbackReason.EMPTY_PROTOTYPE_SET
                SemanticStatus.OK -> null // OK, но калибровка не завершена
                else -> fallbackReasonFromSemanticStatus(semantic.status)
            }
        } else null

        return HybridClassificationResult(
            primaryCategory = primary,
            additionalCategories = additional,
            hybridScoreByCategory = scores,
            confidence = confidence,
            semanticOverride = override,
            classifiersDisagree = disagree,
            fallbackUsed = !semanticUsable && semantic != null,
            fallbackReason = fallbackReason,
            semanticAvailable = semanticUsable,
            embeddingModelId = semantic?.embeddingModelId,
            modelVersion = semantic?.modelVersion,
            prototypeSetVersion = semantic?.prototypeSetVersion,
            calibrationVersion = semantic?.calibrationVersion
        )
    }

    private fun fallbackReasonFromSemanticStatus(status: SemanticStatus): FallbackReason = when (status) {
        SemanticStatus.MODEL_NOT_FOUND, SemanticStatus.MODEL_LOAD_ERROR -> FallbackReason.LOCAL_MODEL_LOAD_FAILED
        SemanticStatus.MODEL_INCOMPATIBLE -> FallbackReason.MODEL_INCOMPATIBLE
        SemanticStatus.INVALID_VECTOR -> FallbackReason.INVALID_VECTOR
        SemanticStatus.TIMEOUT -> FallbackReason.TIMEOUT
        SemanticStatus.RATE_LIMITED -> FallbackReason.RATE_LIMITED
        SemanticStatus.AUTH_ERROR -> FallbackReason.AUTH_ERROR
        SemanticStatus.CANCELLED, SemanticStatus.ERROR -> FallbackReason.STORAGE_OR_RUNTIME_ERROR
        SemanticStatus.DISABLED -> FallbackReason.EMBEDDINGS_DISABLED
        SemanticStatus.UNAVAILABLE -> FallbackReason.EMPTY_PROTOTYPE_SET
        SemanticStatus.OK -> FallbackReason.LOW_SEMANTIC_CONFIDENCE
    }
}
