package com.horchestra.routing

import com.horchestra.domain.Thresholds

/**
 * Результат оценки сложности (§8). C — эвристическая оценка, не истинная вероятность.
 */
data class ComplexityResult(
    val score: Double, // C = Σ(wᵢxᵢ) / Σwᵢ
    val featureValues: Map<String, Double>, // xᵢ ∈ [0,1]
    val usesExtendedRoute: Boolean // true если score >= EXTENDED_ROUTE_THRESHOLD (включительно)
)

/**
 * Признаки учитываются (§8): длина запроса, количество вопросов и условий, терминология,
 * расчёты, сопоставление вариантов, многоэтапность и неоднозначность.
 */
interface ComplexityFeatureExtractor {
    /** Возвращает нормированные признаки 0..1 и неотрицательные веса, сумма весов > 0. */
    fun extract(query: String): Pair<Map<String, Double>, Map<String, Double>>
}

class ComplexityEstimator(
    private val featureExtractor: ComplexityFeatureExtractor
) {
    fun estimate(query: String): ComplexityResult {
        val (features, weights) = featureExtractor.extract(query)
        require(weights.values.all { it >= 0.0 }) { "Веса не должны быть отрицательными" }
        val weightSum = weights.values.sum()
        require(weightSum > 0.0) { "Сумма весов должна быть больше нуля" }

        var weightedSum = 0.0
        for ((key, x) in features) {
            val w = weights[key] ?: 0.0
            weightedSum += w * x.coerceIn(0.0, 1.0)
        }
        val c = weightedSum / weightSum

        return ComplexityResult(
            score = c,
            featureValues = features,
            // Значение ровно 0.60 включает расширенный маршрут (§8) -> >=
            usesExtendedRoute = c >= Thresholds.Complexity.EXTENDED_ROUTE_THRESHOLD
        )
    }
}
