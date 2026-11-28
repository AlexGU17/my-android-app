package app.horchestra

import app.horchestra.aggregation.ArbiterPrompt
import app.horchestra.core.AdapterResult
import app.horchestra.core.ProviderId
import app.horchestra.security.PromptGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArbiterPromptTest {
    @Test
    fun parsesJsonInsideCodeFence() {
        val raw = """
            Вот результат:
            ```json
            {"agreed":["a"],"conflicts":[],"agreement":"HIGH","answer":"Итог"}
            ```
        """.trimIndent()
        val out = ArbiterPrompt.parse(raw).getOrNull()
        assertEquals("Итог", out?.answer)
        assertEquals(listOf("a"), out?.agreed)
    }

    @Test
    fun rejectsUnknownAgreementValue() {
        val raw = """{"agreed":[],"conflicts":[],"agreement":"great","answer":"x"}"""
        assertTrue(ArbiterPrompt.parse(raw).isFailure)
    }

    @Test
    fun rejectsMissingAnswer() {
        assertTrue(ArbiterPrompt.parse("""{"agreement":"low"}""").isFailure)
    }

    @Test
    fun rejectsBlankAnswerAndNoJson() {
        assertTrue(ArbiterPrompt.parse("""{"agreement":"low","answer":"  "}""").isFailure)
        assertTrue(ArbiterPrompt.parse("просто текст").isFailure)
    }

    @Test
    fun userPromptIsolatesDataWithSameNonce() {
        val answers = listOf(
            AdapterResult(ProviderId.GIGACHAT, true, "ответ 1"),
            AdapterResult(ProviderId.YANDEX, true, "ответ 2"),
        )
        val text = ArbiterPrompt.user("запрос", answers)
        val markers = Regex("<<<(?:[^:>]+):([0-9a-f]{16})>>>").findAll(text).map { it.groupValues[1] }.toSet()
        assertEquals(1, markers.size)
        assertTrue(text.contains("МОДЕЛЬ_GIGACHAT"))
        assertTrue(text.contains("МОДЕЛЬ_YANDEX"))
    }

    @Test
    fun systemPromptCarriesCanary() {
        assertTrue(ArbiterPrompt.system().contains(PromptGuard.canary))
    }
}
