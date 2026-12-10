package com.horchestra.routing

import com.horchestra.domain.Category

/**
 * Deterministic, versioned lexical signal model.
 *
 * The rules are deliberately exposed as a model artifact so that a corpus-trained
 * replacement can be loaded without changing LexicalRouter. Until a labelled
 * Russian validation corpus is supplied this model is a bootstrap model, not a
 * calibrated probability estimator.
 */
data class LexicalSignal(val phrase: String, val weight: Double)

data class LexicalSignalModel(
    val version: String,
    val signalsByCategory: Map<Category, List<LexicalSignal>>
) {
    init {
        require(version.isNotBlank())
        require(signalsByCategory.values.flatten().all { it.phrase.isNotBlank() && it.weight > 0.0 && it.weight.isFinite() })
    }
}

class VersionedFeatureScorer(
    private val model: LexicalSignalModel = BootstrapLexicalModel.model
) : FeatureScorer {

    val modelVersion: String get() = model.version

    override fun score(query: String): ScoredFeatures {
        val normalized = normalize(query)
        if (normalized.isBlank()) return ScoredFeatures(
            scoresByCategory = model.signalsByCategory.keys.associateWith { 0.0 },
            matchedFeatures = emptyList()
        )

        val matched = linkedSetOf<String>()
        val scores = model.signalsByCategory.mapValues { (_, signals) ->
            val evidence = signals.sumOf { signal ->
                val phrase = normalize(signal.phrase)
                val found = if (phrase.contains(' ')) {
                    Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(phrase) + "(?![\\p{L}\\p{N}])")
                        .containsMatchIn(normalized)
                } else {
                    phrase in normalized.split(' ')
                }
                if (found) matched += signal.phrase
                if (found) signal.weight else 0.0
            }
            // Monotonic saturation into [0,1]; this is a ranking score, not a probability.
            1.0 - kotlin.math.exp(-evidence)
        }
        return ScoredFeatures(scoresByCategory = scores, matchedFeatures = matched.toList())
    }

    private fun normalize(value: String): String =
        value.lowercase()
            .replace('ё', 'е')
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
}

/** Bootstrap vocabulary, versioned and replaceable by corpus-trained signal data. */
private object BootstrapLexicalModel {
    private fun signals(vararg values: Pair<String, Double>) =
        values.map { LexicalSignal(it.first, it.second) }

    val model = LexicalSignalModel(
        version = "ru-bootstrap-2.0",
        signalsByCategory = mapOf(
            Category.TECHNICAL to signals(
                "сервер" to 1.2, "база данных" to 1.5, "api" to 1.0, "протокол" to 1.0,
                "сеть" to 0.9, "конфигурация" to 1.0, "инфраструктура" to 1.1,
                "linux" to 0.8, "zabbix" to 1.2, "snmp" to 1.2, "docker" to 0.8
            ),
            Category.PROGRAMMING to signals(
                "код" to 0.9, "функция" to 1.0, "класс" to 0.8, "массив" to 0.9,
                "компилятор" to 1.2, "ошибка компиляции" to 1.4, "алгоритм" to 1.0,
                "kotlin" to 1.2, "java" to 1.0, "python" to 1.0, "git" to 0.6,
                "рефакторинг" to 1.2, "unit test" to 1.2
            ),
            Category.SCIENCE to signals(
                "эксперимент" to 1.2, "гипотеза" to 1.2, "теория" to 0.9,
                "физика" to 1.2, "химия" to 1.2, "биология" to 1.2,
                "исследование" to 0.8, "измерение" to 0.8, "научная статья" to 1.2
            ),
            Category.LEGAL to signals(
                "закон" to 1.0, "договор" to 1.2, "суд" to 1.0, "право" to 0.8,
                "истец" to 1.2, "ответчик" to 1.2, "кодекс" to 1.0,
                "нормативный акт" to 1.3, "юридический" to 1.0
            ),
            Category.FINANCE to signals(
                "деньги" to 0.8, "бюджет" to 1.0, "инвестиции" to 1.2,
                "налог" to 1.0, "кредит" to 1.0, "акция" to 0.8,
                "банк" to 0.8, "доходность" to 1.2, "денежный поток" to 1.2
            ),
            Category.CREATIVE to signals(
                "стихотворение" to 1.3, "рассказ" to 1.0, "сюжет" to 1.0,
                "персонаж" to 0.9, "сценарий" to 0.9, "литературный стиль" to 1.2,
                "напиши историю" to 1.2, "диалог персонажей" to 1.1
            ),
            Category.ANALYTICAL to signals(
                "сравни" to 0.8, "проанализируй" to 1.1, "оцени" to 0.8,
                "плюсы и минусы" to 1.2, "причины и следствия" to 1.2,
                "сделай вывод" to 0.9, "рассчитай сценарии" to 1.0
            ),
            Category.GENERAL to signals(
                "расскажи" to 0.5, "объясни" to 0.5, "что такое" to 0.5,
                "как работает" to 0.5, "дай определение" to 0.6
            )
        )
    )
}
