package com.horchestra.analysis

import com.horchestra.analysis.numeric.MathParser
import com.horchestra.analysis.numeric.Rational
import com.horchestra.analysis.numeric.RationalExpressionEvaluator
import com.horchestra.domain.NumericStatus
import com.horchestra.domain.Thresholds
import kotlin.math.abs
import kotlin.math.floor

data class NumericCheckResult(
    val claimAId: String,
    val claimBId: String,
    val status: NumericStatus,
    val relativeDiff: Double?
)

/**
 * NumericConsistencyChecker (§19): D=|A-B|/max(|A|,|B|). Если оба значения нулевые —
 * MATCH. Допуски: 1% для целых, 2% для округлённых значений, epsilon_abs=1e-9.
 * CONVERTIBLE зарезервирован на будущее и НЕ формируется в коде версии 2.7 (§33) —
 * несопоставимые единицы дают AMBIGUOUS, а не CONFLICT. Юнит-конвертация
 * сознательно НЕ добавлена сюда даже несмотря на доступный точный вычислитель
 * ниже — §33 прямо запрещает CONVERTIBLE для версии 2.7.
 *
 * Алгоритм сопоставления КОНКРЕТНЫХ чисел внутри произвольного текста claim'ов не
 * специфицирован ТЗ (специфицирована только формула сравнения уже сопоставленной
 * пары значений, §19) — здесь используется эвристика: наибольшее по модулю число
 * в каждом claim'е как представительное значение, с одним усилением: если в
 * тексте найдена арифметическая запись ("200*0.15", "1/3"), она ВЫЧИСЛЯЕТСЯ точно
 * (com.horchestra.analysis.numeric, адаптировано из присланного архива — только
 * парсер+точные дроби, без Petri/гиперкомплексных чисел/ML), а не берётся как
 * один из входящих в неё "сырых" чисел. При неудаче парсинга — тихий откат к
 * прежнему поведению (простой разбор отдельных чисел), т.е. строго не хуже.
 */
interface NumericConsistencyChecker {
    /** NOT_CHECKED, если хотя бы в одном claim'е чисел не найдено — сравнение не запускалось по существу. */
    fun check(claimA: ModelClaim, claimB: ModelClaim): NumericCheckResult
}

class DefaultNumericConsistencyChecker(
    private val integerTolerance: Double = Thresholds.Numeric.INTEGER_TOLERANCE,
    private val roundedTolerance: Double = Thresholds.Numeric.ROUNDED_TOLERANCE,
    private val epsilonAbs: Double = Thresholds.Numeric.EPSILON_ABS,
    /** Эвристический порог "разный порядок величин -> вероятно разные единицы" (§19: "несопоставимые единицы не должны автоматически давать CONFLICT"). */
    private val incompatibleUnitsRatioThreshold: Double = 10.0
) : NumericConsistencyChecker {

    private val plainNumberRegex = Regex("-?\\d[\\d\\s]*(?:[.,]\\d+)?")

    /**
     * Шире, чем plainNumberRegex: цепочки чисел, соединённых +,-,*,/,^ и скобками
     * ("200*0.15", "1/3", "(2+2)*10"). Нужно, чтобы вместо сырых чисел из текста
     * claim'а сравнивалось РЕАЛЬНО ВЫЧИСЛЕННОЕ значение выражения (§19 саму
     * формулу сравнения не меняет — меняется только то, "что считать числом A/B"
     * в произвольном тексте, этот шаг ТЗ не специфицирует вовсе).
     */
    private val expressionRegex = Regex(
        "-?\\d[\\d\\s]*(?:[.,]\\d+)?(?:\\s*[()+\\-*/^]\\s*-?\\d?[\\d\\s]*(?:[.,]\\d+)?\\)?)*"
    )
    private val parser = MathParser()

    /** Представительное значение claim'а: Double для сравнения допуском, плюс точная
     * дробь, если она была получена через вычисление выражения (для безошибочного
     * сравнения "1/3" vs "0.3333333333" и т.п., а не сравнения через допуск). */
    private data class RepresentativeValue(val asDouble: Double, val exact: Rational?)

    override fun check(claimA: ModelClaim, claimB: ModelClaim): NumericCheckResult {
        val repA = representativeValue(claimA.text)
        val repB = representativeValue(claimB.text)

        if (repA == null || repB == null) {
            return NumericCheckResult(claimA.id, claimB.id, NumericStatus.NOT_CHECKED, null)
        }

        // Если оба значения получены точным вычислением выражения — сравниваем
        // дроби РОВНО, без допуска: "1/3" и "2/6" это одно и то же число, а не
        // "в пределах погрешности" (Rational уже хранится в сокращённом виде, §19
        // этого не запрещает — это усиление точности, а не смена семантики MATCH).
        if (repA.exact != null && repB.exact != null && repA.exact == repB.exact) {
            return NumericCheckResult(claimA.id, claimB.id, NumericStatus.MATCH, 0.0)
        }

        val a = repA.asDouble
        val b = repB.asDouble

        if (a == 0.0 && b == 0.0) {
            return NumericCheckResult(claimA.id, claimB.id, NumericStatus.MATCH, 0.0)
        }

        val diff = abs(a - b) / maxOf(abs(a), abs(b))
        val bothIntegers = a == floor(a) && b == floor(b)
        val tolerance = if (bothIntegers) integerTolerance else roundedTolerance

        if (diff <= tolerance || diff < epsilonAbs) {
            return NumericCheckResult(claimA.id, claimB.id, NumericStatus.MATCH, diff)
        }

        val smaller = minOf(abs(a), abs(b)).coerceAtLeast(epsilonAbs)
        val ratio = maxOf(abs(a), abs(b)) / smaller
        return if (ratio > incompatibleUnitsRatioThreshold) {
            // Вероятно разные единицы измерения — преобразование единиц в версии 2.7 не
            // реализуется (§33), поэтому AMBIGUOUS, а не CONFLICT.
            NumericCheckResult(claimA.id, claimB.id, NumericStatus.AMBIGUOUS, diff)
        } else {
            NumericCheckResult(claimA.id, claimB.id, NumericStatus.CONFLICT, diff)
        }
    }

    /**
     * Среди всех найденных в тексте "чисел" и "выражений" берём представительное
     * значение как наибольшее по модулю — та же эвристика, что и раньше (§19 сам
     * выбор представительного значения не специфицирует). Кандидаты-выражения
     * пробуем вычислить точно; при неудаче парсинга (естественный текст вокруг
     * операторов, не являющийся валидным выражением) тихо откатываемся к
     * простому разбору отдельных чисел — поведение строго не хуже прежнего.
     */
    private fun representativeValue(text: String): RepresentativeValue? {
        // Защитный лимит перед regex с потенциальным бэктрекингом на патологическом
        // вводе — MathParser сам ограничивает длину/токены/глубину (см. его код),
        // но это не защищает сам regex поиска кандидатов-выражений до парсинга.
        if (text.length > 2000) return representativeValueFromPlainNumbersOnly(text)

        val expressionCandidates = expressionRegex.findAll(text)
            .mapNotNull { match ->
                val cleaned = match.value.replace(" ", "").replace(",", ".")
                if (cleaned.none { it in "+-*/^" } ) return@mapNotNull null // без оператора — не "выражение", обработается ниже как обычное число
                RationalExpressionEvaluator.evaluateOrNull(cleaned, parser)?.let { exact ->
                    RepresentativeValue(exact.toDoubleValue(), exact)
                }
            }
            .toList()

        val plainNumberCandidates = plainNumberRegex.findAll(text)
            .mapNotNull { match ->
                match.value.replace(" ", "").replace(",", ".").toDoubleOrNull()?.let { RepresentativeValue(it, null) }
            }
            .toList()

        // Вычисленные выражения приоритетнее сырых чисел того же текста — это и
        // есть собственно усиление: "2*21" даёт 42, а не "2" или "21" по отдельности.
        val candidates = expressionCandidates.ifEmpty { plainNumberCandidates }
        return candidates.maxByOrNull { abs(it.asDouble) }
    }

    private fun representativeValueFromPlainNumbersOnly(text: String): RepresentativeValue? =
        plainNumberRegex.findAll(text)
            .mapNotNull { match -> match.value.replace(" ", "").replace(",", ".").toDoubleOrNull()?.let { RepresentativeValue(it, null) } }
            .toList()
            .maxByOrNull { abs(it.asDouble) }

    private fun Rational.toDoubleValue(): Double =
        numerator.toDouble() / denominator.toDouble()
}
