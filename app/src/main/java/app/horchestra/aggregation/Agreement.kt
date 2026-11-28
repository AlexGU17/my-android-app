package app.horchestra.aggregation

/**
 * Дешёвые эвристики согласия ответов (без эмбеддингов). Это НЕ проверка фактов:
 * они лишь страхуют от случая, когда арбитр завысил согласованность при расходящихся числах.
 */
object Agreement {
    // десятичные числа или целые из двух и более цифр (одиночные цифры — чаще маркеры списков)
    private val numberRe = Regex("\\d+[.,]\\d+|\\d{2,}")
    private val splitRe = Regex("[^\\p{L}]+")

    fun numbers(text: String): Set<String> =
        numberRe.findAll(text).map { it.value.replace(',', '.') }.toSet()

    /** true, если у какой-либо пары ответов, содержащих числа, пересечение чисел меньше половины. */
    fun numberConflict(texts: List<String>): Boolean {
        val sets = texts.map { numbers(it) }.filter { it.isNotEmpty() }
        if (sets.size < 2) return false
        for (i in sets.indices) {
            for (j in i + 1 until sets.size) {
                val inter = sets[i].intersect(sets[j]).size
                val minSize = minOf(sets[i].size, sets[j].size)
                if (inter.toDouble() / minSize < 0.5) return true
            }
        }
        return false
    }

    private fun terms(text: String): Set<String> =
        text.lowercase().split(splitRe).filter { it.length >= 4 }.map { it.take(5) }.toSet()

    /** Среднее попарное сходство Жаккара по «основам» слов. Только для отображения. */
    fun lexicalSimilarity(texts: List<String>): Double {
        val sets = texts.map { terms(it) }.filter { it.isNotEmpty() }
        if (sets.size < 2) return 0.0
        var sum = 0.0
        var n = 0
        for (i in sets.indices) {
            for (j in i + 1 until sets.size) {
                val inter = sets[i].intersect(sets[j]).size
                val union = sets[i].union(sets[j]).size
                sum += if (union == 0) 0.0 else inter.toDouble() / union
                n++
            }
        }
        return if (n == 0) 0.0 else sum / n
    }
}
