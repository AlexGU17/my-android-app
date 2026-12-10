package com.horchestra.routing

/**
 * Начальная (не калиброванная) реализация [ComplexityFeatureExtractor] (§8) —
 * признаки вычисляются механически (длина, число вопросов, союзы-признаки
 * многоэтапности, наличие чисел/терминов), веса — равные по умолчанию. Это
 * честнее, чем оставить интерфейс без реализации вовсе (DI не собрать), но
 * веса и признаки подлежат подбору на размеченном наборе (§31), как и
 * лексические веса LexicalRouter — см. [SimpleFeatureScorer].
 */
class SimpleComplexityFeatureExtractor : ComplexityFeatureExtractor {

    private val multiStepMarkers = listOf("затем", "после этого", "во-первых", "во-вторых", "сначала", "а потом")
    private val comparisonMarkers = listOf("сравни", "лучше", "хуже", "вместо", "или")
    private val calculationMarkers = Regex("\\d")

    override fun extract(query: String): Pair<Map<String, Double>, Map<String, Double>> {
        val lowered = query.lowercase()

        val lengthScore = (query.length / 500.0).coerceIn(0.0, 1.0) // >=500 симв. -> максимум
        val questionCount = query.count { it == '?' }.coerceAtMost(5) / 5.0
        val multiStep = if (multiStepMarkers.any { lowered.contains(it) }) 1.0 else 0.0
        val comparison = if (comparisonMarkers.any { lowered.contains(it) }) 1.0 else 0.0
        val hasNumbers = if (calculationMarkers.containsMatchIn(query)) 1.0 else 0.0

        val features = mapOf(
            "length" to lengthScore,
            "question_count" to questionCount,
            "multi_step" to multiStep,
            "comparison" to comparison,
            "has_numbers" to hasNumbers
        )
        // Равные веса по умолчанию — начальное значение (§8: "веса неотрицательные, сумма > 0").
        val weights = features.keys.associateWith { 1.0 }

        return features to weights
    }
}
