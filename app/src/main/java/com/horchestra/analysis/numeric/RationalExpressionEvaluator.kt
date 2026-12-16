package com.horchestra.analysis.numeric

/**
 * Редукция [MathExpression] к точному значению [Rational]. В присланном архиве
 * не было отдельного "вычислителя" — только MathParser (AST) и
 * math/verification/SymbolicCalculus (матаппарат для интегралов/пределов
 * многочленов, избыточный для простой числовой проверки). Этот файл написан
 * заново специально под узкую задачу §19: вычислить числовое значение
 * арифметического выражения без переменных (claim из ответа модели не должен
 * содержать свободных переменных — если содержит, это не числовое
 * утверждение, и [evaluate] должен бросить исключение, а не угадывать).
 */
object RationalExpressionEvaluator {

    class UnboundVariableException(val name: String) : IllegalArgumentException("Свободная переменная: $name")
    class UnsupportedFunctionException(val name: String) : IllegalArgumentException("Функция не поддерживается: $name")

    fun evaluate(expr: MathExpression): Rational = when (expr) {
        is MathExpression.Number -> expr.value
        is MathExpression.Variable -> throw UnboundVariableException(expr.name)
        is MathExpression.Sum -> expr.terms.fold(Rational.ZERO) { acc, term -> acc + evaluate(term) }
        is MathExpression.Product -> expr.factors.fold(Rational.ONE) { acc, factor -> acc * evaluate(factor) }
        is MathExpression.Quotient -> evaluate(expr.numerator) / evaluate(expr.denominator)
        is MathExpression.Power -> evaluate(expr.base).pow(expr.exponent)
        is MathExpression.Function -> throw UnsupportedFunctionException(expr.name)
    }

    /** Удобный вход: распарсить и сразу вычислить; null при любой ошибке (парсинг/свободная переменная/деление на ноль). */
    fun evaluateOrNull(source: String, parser: MathParser = MathParser()): Rational? = try {
        evaluate(parser.parse(source))
    } catch (e: Exception) {
        null
    }
}
