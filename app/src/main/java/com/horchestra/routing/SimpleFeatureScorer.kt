package com.horchestra.routing

import com.horchestra.domain.Category

/**
 * ЗАГЛУШКА, не калиброванный ресурс. §7 требует версионируемый набор лексических
 * признаков/весов по категориям, подобранный на размеченном русскоязычном
 * наборе (§31/§36 — отдельная поставка разработчика). Этого набора ещё нет —
 * без какой-либо реализации [FeatureScorer] граф DI не собрать и приложение
 * не запустить, поэтому здесь — минимальный честный placeholder на простом
 * совпадении ключевых слов, ПОДЛЕЖАЩИЙ замене реальными откалиброванными
 * данными до реального тестирования по §31.
 */
class SimpleFeatureScorer : FeatureScorer {

    private val keywordsByCategory: Map<Category, List<String>> = mapOf(
        Category.TECHNICAL to listOf("сервер", "база данных", "api", "протокол", "сеть", "конфигурация"),
        Category.PROGRAMMING to listOf("код", "функция", "класс", "массив", "компилятор", "баг", "kotlin", "java", "python"),
        Category.SCIENCE to listOf("эксперимент", "гипотеза", "теория", "физика", "химия", "биология", "исследование"),
        Category.LEGAL to listOf("закон", "договор", "суд", "право", "истец", "ответчик", "кодекс"),
        Category.FINANCE to listOf("деньги", "бюджет", "инвестиции", "налог", "кредит", "акция", "банк"),
        Category.CREATIVE to listOf("стихотворение", "рассказ", "сюжет", "персонаж", "сценарий", "стиль"),
        Category.ANALYTICAL to listOf("сравни", "проанализируй", "оцени", "плюсы и минусы", "почему"),
        Category.GENERAL to listOf("расскажи", "объясни", "что такое", "как")
    )

    override fun score(query: String): ScoredFeatures {
        val lowered = query.lowercase()
        val matched = mutableListOf<String>()
        val scores = keywordsByCategory.mapValues { (_, keywords) ->
            val hits = keywords.count { lowered.contains(it) }
            if (hits > 0) matched += keywords.filter { lowered.contains(it) }
            // Нормировка: одно совпадение -> 0.4, каждое следующее добавляет 0.15, потолок 0.9.
            if (hits == 0) 0.0 else (0.4 + 0.15 * (hits - 1)).coerceAtMost(0.9)
        }
        return ScoredFeatures(scoresByCategory = scores, matchedFeatures = matched.distinct())
    }
}
