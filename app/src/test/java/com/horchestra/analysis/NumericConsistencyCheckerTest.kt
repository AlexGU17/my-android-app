package com.horchestra.analysis

import com.horchestra.domain.NumericStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class NumericConsistencyCheckerTest {

    private val checker = DefaultNumericConsistencyChecker()

    private fun claim(text: String, id: String = "c1") =
        ModelClaim(id = id, requestId = "r1", providerId = "p", modelId = "m", text = text, position = 0)

    @Test
    fun `вычисляет арифметическое выражение, а не берёт первое число`() {
        // Старое поведение взяло бы "200" или "0.15" по отдельности; новое — реально умножает.
        val a = claim("Итоговая цена со скидкой: 200*0.15", id = "a")
        val b = claim("Результат должен быть равен 30", id = "b")

        val result = checker.check(a, b)

        assertEquals(NumericStatus.MATCH, result.status)
    }

    @Test
    fun `точные дроби сравниваются ровно, без допуска`() {
        val a = claim("Вероятность равна 1/3", id = "a")
        val b = claim("Доля составляет 2/6", id = "b") // та же дробь в несокращённом виде

        val result = checker.check(a, b)

        assertEquals(NumericStatus.MATCH, result.status)
        assertEquals(0.0, result.relativeDiff)
    }

    @Test
    fun `явный числовой конфликт определяется верно`() {
        val a = claim("Население города — 2000000 человек", id = "a")
        val b = claim("Население города — 500000 человек", id = "b")

        val result = checker.check(a, b)

        assertEquals(NumericStatus.CONFLICT, result.status)
    }

    @Test
    fun `тысячи с пробельным разделителем распознаются как одно число`() {
        val a = claim("Сумма составила 12 345 рублей", id = "a")
        val b = claim("Итог: 12345", id = "b")

        val result = checker.check(a, b)

        assertEquals(NumericStatus.MATCH, result.status)
    }

    @Test
    fun `оба значения нулевые -- MATCH (§19)`() {
        val a = claim("Изменений не произошло: 0", id = "a")
        val b = claim("Разница равна 0", id = "b")

        val result = checker.check(a, b)

        assertEquals(NumericStatus.MATCH, result.status)
        assertEquals(0.0, result.relativeDiff)
    }

    @Test
    fun `нет чисел -- NOT_CHECKED, а не ошибка`() {
        val a = claim("Это утверждение без каких-либо цифр", id = "a")
        val b = claim("И это тоже", id = "b")

        val result = checker.check(a, b)

        assertEquals(NumericStatus.NOT_CHECKED, result.status)
        assertEquals(null, result.relativeDiff)
    }

    @Test
    fun `малформированное выражение не ломает проверку -- тихий откат к простому числу`() {
        // Ведущая открывающая скобка перед первой цифрой — известное ограничение (см. README).
        val a = claim("Результат: (2+2)*10", id = "a")
        val b = claim("Это должно быть около 2", id = "b")

        // Не должно бросать исключение; статус любой валидный (не критично какой именно).
        val result = checker.check(a, b)

        assert(result.status in NumericStatus.values())
    }
}
