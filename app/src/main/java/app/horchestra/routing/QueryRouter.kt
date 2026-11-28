package app.horchestra.routing

import app.horchestra.core.Mode
import app.horchestra.core.ProviderId
import app.horchestra.core.TaskType

data class Classification(val taskType: TaskType, val complexity: Double)

data class Selection(val providers: List<ProviderId>, val skipped: Map<ProviderId, String>)

/**
 * Лёгкий on-device роутер (без эмбеддингов и без внешних вызовов): тип задачи по лексике,
 * «сложность» 0..1 по длине, числу ограничений и вопросов. Пороги матрицы маршрутизации взяты
 * из спецификации и подлежат калибровке на размеченном наборе запросов.
 * Для замены на модель с эмбеддингами достаточно реализовать те же две функции.
 */
object QueryRouter {
    private val nonWord = Regex("[^\\p{L}\\p{N}]+")
    private val constraintRe = Regex("с учётом|с учетом|при условии|ровно|не более|не менее|в формате|согласно|учитывая|кроме|без ")

    private val codeStems = listOf(
        "функци", "python", "kotlin", "java", "алгоритм", "скрипт", "компил",
        "исключени", "regex", "программ", "```", "рекурсив",
    )
    private val codeWords = listOf(
        "код", "кода", "коде", "коду", "кодом", "api", "json", "sql", "баг", "бага", "багов", "html", "css", "git",
    )
    private val creativeStems = listOf("стих", "рассказ", "эссе", "сочини", "придумай", "сценари", "слоган", "сказк", "песн")
    private val analysisStems = listOf(
        "сравни", "проанализ", "анализ", "риск", "последств", "юридич", "налог", "финанс",
        "оцени", "плюсы и минусы", "архитектур", "стратег", "обоснуй", "закон", "договор",
    )
    private val factStems = listOf("столиц", "рецепт", "погод", "что такое", "в каком году", "кто такой", "сколько стоит")
    private val factWords = listOf("кто", "когда", "где", "сколько")

    private fun score(lower: String, padded: String, stems: List<String>, words: List<String>): Int =
        stems.count { lower.contains(it) } + words.count { padded.contains(" $it ") }

    fun classify(prompt: String): Classification {
        val lower = prompt.lowercase()
        val padded = " " + lower.replace(nonWord, " ").trim() + " "

        val scores = linkedMapOf(
            TaskType.CODE to score(lower, padded, codeStems, codeWords),
            TaskType.CREATIVE to score(lower, padded, creativeStems, emptyList()),
            TaskType.ANALYSIS to score(lower, padded, analysisStems, emptyList()),
            TaskType.FACTS to score(lower, padded, factStems, factWords),
        )
        val best = scores.maxByOrNull { it.value }
        val type = if (best == null || best.value == 0) {
            if (prompt.length > 200) TaskType.ANALYSIS else TaskType.FACTS
        } else best.key

        val len = minOf(prompt.length / 500.0, 1.0)
        val sentences = prompt.count { it == '.' || it == '?' || it == '!' }
        val questions = prompt.count { it == '?' }
        val constraints = constraintRe.findAll(lower).count()

        var complexity = 0.35 * len +
            0.15 * minOf(sentences / 5.0, 1.0) +
            0.35 * minOf(constraints / 3.0, 1.0) +
            0.15 * minOf(questions / 3.0, 1.0)
        if (type == TaskType.ANALYSIS) complexity += 0.15
        if (lower.contains("```")) complexity += 0.10
        return Classification(type, complexity.coerceIn(0.0, 1.0))
    }

    /** Матрица маршрутизации из спецификации + режим + доступность провайдеров. */
    fun select(c: Classification, mode: Mode, available: List<ProviderId>): Selection {
        if (available.isEmpty()) return Selection(emptyList(), emptyMap())

        val wanted = LinkedHashSet<ProviderId>()
        when (c.taskType) {
            TaskType.FACTS -> {
                wanted += ProviderId.YANDEX
                if (c.complexity >= 0.4) wanted += ProviderId.GIGACHAT
            }
            TaskType.CODE -> {
                wanted += ProviderId.DEEPSEEK
                if (c.complexity > 0.5) wanted += ProviderId.QWEN
            }
            TaskType.ANALYSIS -> {
                wanted += ProviderId.GIGACHAT
                wanted += ProviderId.YANDEX
                if (c.complexity >= 0.6) wanted += ProviderId.DEEPSEEK
            }
            TaskType.CREATIVE -> {
                wanted += ProviderId.GIGACHAT
                if (c.complexity >= 0.5) wanted += ProviderId.YANDEX
            }
        }
        if (c.complexity > 0.8) wanted.addAll(ProviderId.entries)

        val chosen: List<ProviderId> = when (mode) {
            Mode.EXPERT -> available
            Mode.FAST -> listOf(wanted.firstOrNull { it in available } ?: available.first())
            Mode.AUTO -> wanted.filter { it in available }.ifEmpty { listOf(available.first()) }
        }
        val skipped = if (mode == Mode.AUTO) {
            wanted.filter { it !in available }
                .associateWith { "не настроен, выключен или исключён режимом «только РФ»" }
        } else emptyMap()
        return Selection(chosen, skipped)
    }
}
