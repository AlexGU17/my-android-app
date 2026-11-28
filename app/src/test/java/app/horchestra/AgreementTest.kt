package app.horchestra

import app.horchestra.aggregation.Agreement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgreementTest {
    @Test
    fun detectsNumberConflict() {
        assertTrue(Agreement.numberConflict(listOf("Ставка 6% и срок 12 месяцев", "Ставка 20%, срок 36 месяцев")))
    }

    @Test
    fun noConflictWhenNumbersMatchIncludingCommaDecimals() {
        assertFalse(Agreement.numberConflict(listOf("Срок 12 месяцев, ставка 15.5%", "Ставка 15,5%, срок 12 месяцев")))
    }

    @Test
    fun noConflictWithoutNumbersOrWithOneSet() {
        assertFalse(Agreement.numberConflict(listOf("без чисел", "тоже без чисел")))
        assertFalse(Agreement.numberConflict(listOf("срок 12 месяцев", "без чисел")))
    }

    @Test
    fun lexicalSimilarityBounds() {
        assertEquals(1.0, Agreement.lexicalSimilarity(listOf("договор аренды квартиры", "договор аренды квартиры")), 1e-9)
        assertEquals(0.0, Agreement.lexicalSimilarity(listOf("договор аренды квартиры", "стихотворение про осень")), 1e-9)
        assertEquals(0.0, Agreement.lexicalSimilarity(listOf("один текст")), 1e-9)
    }
}
