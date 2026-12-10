package com.horchestra.analysis.numeric

import java.math.BigInteger

/**
 * Точная рациональная арифметика (BigInteger-дроби, автоматическое сокращение
 * по НОД) и AST арифметических выражений — адаптировано из присланного архива
 * (math/domain/MathExpression.kt) по узкому назначению: усилить
 * [NumericConsistencyChecker] (§19) точным сравнением числовых утверждений из
 * ответов моделей вместо грубого regex-парсинга первого числа с плавающей
 * точкой. Сети Петри, гиперкомплексные числа, ML-движок и остальная
 * математика из архива сюда НЕ переносились — вне рамок §19 и всего ТЗ.
 */
sealed interface MathExpression {
    data class Number(val value: Rational) : MathExpression
    data class Variable(val name: String) : MathExpression
    data class Sum(val terms: List<MathExpression>) : MathExpression
    data class Product(val factors: List<MathExpression>) : MathExpression
    data class Power(val base: MathExpression, val exponent: Int) : MathExpression
    data class Quotient(val numerator: MathExpression, val denominator: MathExpression) : MathExpression
    data class Function(val name: String, val argument: MathExpression) : MathExpression
}

data class Rational private constructor(val numerator: BigInteger, val denominator: BigInteger) {
    operator fun plus(other: Rational) = of(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator)
    operator fun minus(other: Rational) = of(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator)
    operator fun times(other: Rational) = of(numerator * other.numerator, denominator * other.denominator)
    operator fun div(other: Rational): Rational {
        require(other.numerator != BigInteger.ZERO) { "DIVISION_BY_ZERO" }
        return of(numerator * other.denominator, denominator * other.numerator)
    }
    operator fun unaryMinus() = of(numerator.negate(), denominator)
    fun pow(power: Int): Rational {
        require(power >= 0 || numerator != BigInteger.ZERO) { "ZERO_NEGATIVE_POWER" }
        return if (power >= 0) of(numerator.pow(power), denominator.pow(power))
        else of(denominator.pow(-power), numerator.pow(-power))
    }
    override fun toString(): String = if (denominator == BigInteger.ONE) numerator.toString() else "$numerator/$denominator"
    companion object {
        val ZERO = of(BigInteger.ZERO, BigInteger.ONE)
        val ONE = of(BigInteger.ONE, BigInteger.ONE)
        fun of(n: BigInteger, d: BigInteger): Rational {
            require(d != BigInteger.ZERO) { "DIVISION_BY_ZERO" }
            val sign = if (d.signum() < 0) BigInteger.valueOf(-1) else BigInteger.ONE
            val nn = n * sign; val dd = d * sign
            val gcd = nn.gcd(dd)
            return Rational(nn / gcd, dd / gcd)
        }
        fun of(value: Long) = of(BigInteger.valueOf(value), BigInteger.ONE)
        fun parse(text: String): Rational {
            val s = text.trim()
            if ('/' in s) {
                val parts = s.split('/')
                require(parts.size == 2)
                return of(BigInteger(parts[0]), BigInteger(parts[1]))
            }
            if ('.' in s) {
                val negative = s.startsWith("-")
                val unsigned = s.removePrefix("-")
                val parts = unsigned.split('.')
                require(parts.size == 2 && parts.all { it.isNotEmpty() || it == "" })
                val scale = BigInteger.TEN.pow(parts[1].length)
                val n = BigInteger((parts[0].ifEmpty { "0" }) + parts[1])
                return of(if (negative) n.negate() else n, scale)
            }
            return of(BigInteger(s), BigInteger.ONE)
        }
    }
}
