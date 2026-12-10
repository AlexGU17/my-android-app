package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.ConfidenceLevel
import com.horchestra.domain.Thresholds

/**
 * Результат лексической классификации (§7).
 * Баллы НЕ являются вероятностями правильности.
 */
data class LexicalClassificationResult(
    val primaryCategory: Category,
    val additionalCategories: List<Category>,
    val scoresByCategory: Map<Category, Double>,
    val matchedFeatures: List<String>,
    val confidence: ConfidenceLevel,
    val explanation: String
)

/**
 * LexicalRouter работает без эмбеддингов (§30, Приложение Б) и обязателен в рабочем
 * приложении (§9.6): SEMANTIC_ONLY используется только в тестовом стенде.
 */
interface LexicalRouter {
    fun classify(query: String): LexicalClassificationResult
}

/**
 * Базовая реализация. Фактические лексические признаки/веса по категориям —
 * версионируемый ресурс, подключается через [FeatureScorer]; здесь — только
 * применение пороговой логики §7 к уже посчитанным сырым баллам.
 */
class DefaultLexicalRouter(
    private val featureScorer: FeatureScorer
) : LexicalRouter {

    override fun classify(query: String): LexicalClassificationResult {
        val scored: ScoredFeatures = featureScorer.score(query)
        val scores = scored.scoresByCategory

        val ranked = scores.entries.sortedByDescending { it.value }
        val top = ranked.firstOrNull()

        if (top == null || top.value < Thresholds.Lexical.MIN_PRIMARY_SCORE) {
            return LexicalClassificationResult(
                primaryCategory = Category.UNKNOWN,
                additionalCategories = emptyList(),
                scoresByCategory = scores,
                matchedFeatures = scored.matchedFeatures,
                confidence = ConfidenceLevel.LOW,
                explanation = "Максимальный балл ниже порога ${Thresholds.Lexical.MIN_PRIMARY_SCORE}"
            )
        }

        val second = ranked.getOrNull(1)
        val gap = top.value - (second?.value ?: 0.0)

        val confidence = when {
            top.value >= Thresholds.Lexical.HIGH && gap >= Thresholds.Lexical.MIN_GAP_UNAMBIGUOUS ->
                ConfidenceLevel.HIGH
            top.value >= Thresholds.Lexical.MEDIUM -> ConfidenceLevel.MEDIUM
            else -> ConfidenceLevel.LOW
        }

        // Конкурирующие категории: разница не более MAX_GAP_COMPETING (§7).
        val competing = ranked.drop(1).filter { top.value - it.value <= Thresholds.Lexical.MAX_GAP_COMPETING }
            .map { it.key }

        return LexicalClassificationResult(
            primaryCategory = top.key,
            additionalCategories = competing,
            scoresByCategory = scores,
            matchedFeatures = scored.matchedFeatures,
            confidence = confidence,
            explanation = buildString {
                append("primary=${top.key} score=${top.value}")
                if (second != null) append(", gap_to_second=${"%.3f".format(gap)}")
            }
        )
    }
}

data class ScoredFeatures(
    val scoresByCategory: Map<Category, Double>,
    val matchedFeatures: List<String>
)

/** Версионируемый ресурс лексических признаков/весов по категориям — вне рамок этого скелета. */
interface FeatureScorer {
    fun score(query: String): ScoredFeatures
}
