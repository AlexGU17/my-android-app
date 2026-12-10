package com.horchestra.routing

/** Versioned multi-signal complexity model. Weights are bootstrap heuristics, not probabilities. */
class StructuredComplexityFeatureExtractor(
    private val weights: Map<String, Double> = DEFAULT_WEIGHTS
) : ComplexityFeatureExtractor {
    init {
        require(weights.isNotEmpty() && weights.values.all { it.isFinite() && it >= 0.0 })
        require(weights.values.sum() > 0.0)
    }

    override fun extract(query: String): Pair<Map<String, Double>, Map<String, Double>> {
        val text = query.lowercase().replace('ё', 'е')
        val tokens = Regex("[\\\\p{L}\\\\p{N}_]+").findAll(text).count()
        fun count(markers: List<String>) = markers.sumOf { marker -> Regex(Regex.escape(marker)).findAll(text).count() }
        val clauses = Regex("[;\\\\n]|\\\\b(и|а также|одновременно|при этом|если|иначе|когда|который|которая)\\\\b").findAll(text).count()
        val numbers = Regex("\\\\d+(?:[.,]\\\\d+)?").findAll(text).count()
        val formulas = Regex("[=<>±×÷√∑∫^]").findAll(text).count()
        val features = linkedMapOf(
            "length" to (tokens / 220.0).coerceIn(0.0, 1.0),
            "clauses" to (clauses / 8.0).coerceIn(0.0, 1.0),
            "question_count" to (text.count { it == '?' } / 4.0).coerceIn(0.0, 1.0),
            "multi_step" to (count(listOf("сначала", "затем", "после этого", "в конце", "этап", "шаг")) / 4.0).coerceIn(0.0, 1.0),
            "comparison" to (count(listOf("сравни", "сопостав", "отлич", "преимуществ", "недостат", "вариант", "лучше")) / 4.0).coerceIn(0.0, 1.0),
            "numeric_reasoning" to ((numbers + formulas * 2) / 8.0).coerceIn(0.0, 1.0),
            "code_or_configuration" to (listOf("```", "class ", "fun ", "def ", "function ", "stacktrace", "лог", "конфигурац").count { text.contains(it) } / 5.0).coerceIn(0.0, 1.0),
            "constraints" to (count(listOf("обязательно", "только", "нельзя", "без ", "должен", "требуется", "совместим")) / 5.0).coerceIn(0.0, 1.0),
            "ambiguity" to (count(listOf("возможно", "неоднознач", "предполож", "если", "в зависимости", "исключение")) / 4.0).coerceIn(0.0, 1.0),
            "domain_terminology" to (listOf("архитектур", "интеграц", "миграц", "безопасност", "производительност", "оптимизац", "калибров", "классификатор", "алгоритм", "модель").count { text.contains(it) } / 5.0).coerceIn(0.0, 1.0)
        )
        return features to weights.filterKeys { it in features }
    }

    companion object {
        const val MODEL_VERSION = "complexity-bootstrap-2.0"
        val DEFAULT_WEIGHTS = linkedMapOf(
            "length" to 0.7, "clauses" to 1.2, "question_count" to 0.5,
            "multi_step" to 1.3, "comparison" to 0.9, "numeric_reasoning" to 1.1,
            "code_or_configuration" to 0.8, "constraints" to 1.2,
            "ambiguity" to 0.8, "domain_terminology" to 0.6
        )
    }
}