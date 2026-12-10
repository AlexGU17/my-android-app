package com.horchestra.analysis.numeric


class MathParseException(message: String, val position: Int) : IllegalArgumentException("$message at $position")

class MathParser(private val maxTokens: Int = 2048, private val maxDepth: Int = 128) {
    private data class Token(val text: String, val position: Int)
    private lateinit var tokens: List<Token>
    private var index = 0
    fun parse(source: String): MathExpression {
        require(source.length <= 16_384) { "EXPRESSION_TOO_LONG" }
        tokens = tokenize(source)
        require(tokens.size <= maxTokens) { "TOO_MANY_TOKENS" }
        index = 0
        val result = expression(0)
        if (peek().text != "<EOF>") throw MathParseException("Unexpected token '${peek().text}'", peek().position)
        return result
    }
    private fun tokenize(s: String): List<Token> {
        val out = mutableListOf<Token>(); var i = 0
        while (i < s.length) {
            if (s[i].isWhitespace()) { i++; continue }
            val start = i
            when {
                s[i].isDigit() || (s[i] == '.' && i + 1 < s.length && s[i+1].isDigit()) -> {
                    i++; while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                }
                s[i].isLetter() || s[i] == '_' -> {
                    i++; while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                }
                s[i] in "+-*/^()" -> i++
                else -> throw MathParseException("Unsupported character '${s[i]}'", i)
            }
            out += Token(s.substring(start, i), start)
        }
        out += Token("<EOF>", s.length); return out
    }
    private fun expression(depth: Int): MathExpression {
        checkDepth(depth)
        var left = term(depth + 1)
        while (peek().text == "+" || peek().text == "-") {
            val op = take().text; val right = term(depth + 1)
            left = if (op == "+") MathExpression.Sum(listOf(left, right))
                   else MathExpression.Sum(listOf(left, MathExpression.Product(listOf(MathExpression.Number(Rational.of(-1)), right))))
        }
        return left
    }
    private fun term(depth: Int): MathExpression {
        var left = unary(depth + 1)
        while (peek().text == "*" || peek().text == "/") {
            val op = take().text; val right = unary(depth + 1)
            left = if (op == "*") MathExpression.Product(listOf(left, right)) else MathExpression.Quotient(left, right)
        }
        return left
    }
    private fun unary(depth: Int): MathExpression {
        if (peek().text == "+") { take(); return unary(depth + 1) }
        if (peek().text == "-") { take(); return MathExpression.Product(listOf(MathExpression.Number(Rational.of(-1)), unary(depth + 1))) }
        return power(depth + 1)
    }
    private fun power(depth: Int): MathExpression {
        var base = primary(depth + 1)
        if (peek().text == "^") {
            take()
            val sign = if (peek().text == "-") { take(); -1 } else 1
            val token = take()
            val exp = token.text.toIntOrNull() ?: throw MathParseException("Integer exponent expected", token.position)
            if (exp > 1000) throw MathParseException("Exponent limit exceeded", token.position)
            base = MathExpression.Power(base, sign * exp)
        }
        return base
    }
    private fun primary(depth: Int): MathExpression {
        checkDepth(depth)
        val t = take()
        return when {
            t.text == "(" -> {
                val value = expression(depth + 1)
                if (take().text != ")") throw MathParseException("')' expected", t.position)
                value
            }
            t.text.firstOrNull()?.isDigit() == true || t.text.startsWith(".") -> MathExpression.Number(Rational.parse(t.text))
            t.text.firstOrNull()?.isLetter() == true || t.text.startsWith("_") -> {
                if (peek().text == "(") {
                    take(); val arg = expression(depth + 1)
                    if (take().text != ")") throw MathParseException("')' expected", t.position)
                    MathExpression.Function(t.text.lowercase(), arg)
                } else MathExpression.Variable(t.text)
            }
            else -> throw MathParseException("Expression expected", t.position)
        }
    }
    private fun checkDepth(depth: Int) { if (depth > maxDepth) throw MathParseException("Nesting limit exceeded", peek().position) }
    private fun peek() = tokens[index]
    private fun take() = tokens[index++]
}
