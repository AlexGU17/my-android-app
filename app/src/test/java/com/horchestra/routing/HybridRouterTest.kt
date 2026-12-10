package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.ConfidenceLevel
import com.horchestra.domain.SemanticStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridRouterTest {

    private val router = HybridRouter(alpha = 1.0, beta = 1.0)

    private fun lexical(
        primary: Category,
        confidence: ConfidenceLevel,
        scores: Map<Category, Double> = mapOf(primary to 0.7)
    ) = LexicalClassificationResult(
        primaryCategory = primary,
        additionalCategories = emptyList(),
        scoresByCategory = scores,
        matchedFeatures = emptyList(),
        confidence = confidence,
        explanation = "test"
    )

    private fun semantic(
        primary: Category?,
        confidence: ConfidenceLevel,
        calibrated: Map<Category, Double> = primary?.let { mapOf(it to 0.8) } ?: emptyMap(),
        status: SemanticStatus = SemanticStatus.OK,
        calibrationVersion: String? = "v1"
    ) = SemanticClassificationResult(
        status = status,
        primaryCategory = primary,
        rawScoreByCategory = primary?.let { mapOf(it to 0.75) } ?: emptyMap(),
        calibratedScoreByCategory = calibrated,
        confidence = confidence,
        embeddingModelId = "test-model",
        modelVersion = "1.0",
        prototypeSetVersion = "v1",
        calibrationVersion = calibrationVersion
    )

    @Test
    fun `без семантики H_c равен лексическому баллу (§9_6)`() {
        val lex = lexical(Category.PROGRAMMING, ConfidenceLevel.HIGH, scores = mapOf(Category.PROGRAMMING to 0.8))

        val result = router.combine(lex, semantic = null)

        assertEquals(Category.PROGRAMMING, result.primaryCategory)
        assertEquals(0.8, result.hybridScoreByCategory[Category.PROGRAMMING]!!, 1e-9)
        assertFalse(result.semanticAvailable)
        assertFalse(result.semanticOverride)
    }

    @Test
    fun `правило спасения unknown -- lexical unknown + semantic HIGH даёт semantic_override (§9_5)`() {
        val lex = lexical(Category.UNKNOWN, ConfidenceLevel.LOW, scores = emptyMap())
        val sem = semantic(Category.LEGAL, ConfidenceLevel.HIGH)

        val result = router.combine(lex, sem)

        assertEquals(Category.LEGAL, result.primaryCategory)
        assertTrue(result.semanticOverride)
        assertEquals(ConfidenceLevel.HIGH, result.confidence)
    }

    @Test
    fun `semantic MEDIUM не запускает semantic_override -- только HIGH может (§9_5)`() {
        val lex = lexical(Category.UNKNOWN, ConfidenceLevel.LOW, scores = emptyMap())
        val sem = semantic(Category.FINANCE, ConfidenceLevel.MEDIUM)

        val result = router.combine(lex, sem)

        // §9.5: override — это именно отдельный явный механизм (замена unknown/LOW
        // на семантическую категорию при HIGH), а не любое совпадение итогового
        // primaryCategory с semantic-категорией. При MEDIUM этот механизм не
        // срабатывает, даже если по формуле H_c та же категория всё равно
        // окажется первой (вырожденный случай: у lexical нет ни одного балла).
        assertFalse(result.semanticOverride)
    }

    @Test
    fun `без завершённой калибровки семантика не используется -- H_c=L_c (§9_2)`() {
        val lex = lexical(Category.SCIENCE, ConfidenceLevel.HIGH, scores = mapOf(Category.SCIENCE to 0.7))
        val sem = semantic(Category.SCIENCE, ConfidenceLevel.HIGH, calibrationVersion = null) // калибровка не завершена

        val result = router.combine(lex, sem)

        assertEquals(0.7, result.hybridScoreByCategory[Category.SCIENCE]!!, 1e-9)
        assertFalse(result.semanticAvailable)
    }

    @Test
    fun `H_c считается как среднее при alpha=beta=1`() {
        val lex = lexical(Category.FINANCE, ConfidenceLevel.MEDIUM, scores = mapOf(Category.FINANCE to 0.6))
        val sem = semantic(Category.FINANCE, ConfidenceLevel.MEDIUM, calibrated = mapOf(Category.FINANCE to 0.8))

        val result = router.combine(lex, sem)

        // H_c = (1*0.6 + 1*0.8) / 2 = 0.7
        assertEquals(0.7, result.hybridScoreByCategory[Category.FINANCE]!!, 1e-9)
    }

    @Test
    fun `classifiersDisagree -- оба известны и разные категории`() {
        val lex = lexical(Category.FINANCE, ConfidenceLevel.MEDIUM, scores = mapOf(Category.FINANCE to 0.6))
        val sem = semantic(Category.LEGAL, ConfidenceLevel.MEDIUM, calibrated = mapOf(Category.LEGAL to 0.6))

        val result = router.combine(lex, sem)

        assertTrue(result.classifiersDisagree)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `веса HYBRID не могут быть оба нулевыми (§26)`() {
        HybridRouter(alpha = 0.0, beta = 0.0)
    }
}
