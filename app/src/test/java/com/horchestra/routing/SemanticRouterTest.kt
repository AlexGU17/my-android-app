package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.ConfidenceLevel
import com.horchestra.domain.SemanticStatus
import org.junit.Assert.*
import org.junit.Test

class SemanticRouterTest {
    private class Repo(
        private val prototypes: Map<Category, List<CategoryPrototype>>?,
        private val calibration: CalibrationFunction? = null
    ) : PrototypeRepository {
        override fun loadPrototypes(embeddingModelId: String, modelVersion: String) = prototypes
        override fun loadCalibration(embeddingModelId: String, modelVersion: String, prototypeSetVersion: String) = calibration
    }

    private fun prototype(category: Category, id: String, vector: FloatArray, version: String = "p1") =
        CategoryPrototype(category, id, id, version, vector)

    @Test fun `invalid zero vector is rejected`() {
        val router = SemanticRouter(Repo(mapOf(Category.PROGRAMMING to listOf(prototype(Category.PROGRAMMING, "p", floatArrayOf(1f, 0f))))), "m", "1")
        assertEquals(SemanticStatus.INVALID_VECTOR, router.classify(floatArrayOf(0f, 0f)).status)
    }

    @Test fun `missing prototypes returns unavailable`() {
        val router = SemanticRouter(Repo(null), "m", "1")
        assertEquals(SemanticStatus.UNAVAILABLE, router.classify(floatArrayOf(1f, 0f)).status)
    }

    @Test fun `best cosine prototype determines primary category`() {
        val repo = Repo(mapOf(
            Category.PROGRAMMING to listOf(prototype(Category.PROGRAMMING, "p1", floatArrayOf(1f, 0f))),
            Category.LEGAL to listOf(prototype(Category.LEGAL, "p2", floatArrayOf(0f, 1f)))
        ))
        val result = SemanticRouter(repo, "m", "1").classify(floatArrayOf(0.99f, 0.01f).let {
            val squaredNorm = it.fold(0.0) { acc, value -> acc + value.toDouble() * value.toDouble() }
            val norm = kotlin.math.sqrt(squaredNorm)
            FloatArray(it.size) { i -> (it[i].toDouble() / norm).toFloat() }
        })
        assertEquals(SemanticStatus.OK, result.status)
        assertEquals(Category.PROGRAMMING, result.primaryCategory)
        assertTrue(result.rawScoreByCategory.getValue(Category.PROGRAMMING) > result.rawScoreByCategory.getValue(Category.LEGAL))
        assertTrue(result.calibratedScoreByCategory.isEmpty())
    }

    @Test fun `mixed prototype set versions are rejected`() {
        val repo = Repo(mapOf(
            Category.PROGRAMMING to listOf(prototype(Category.PROGRAMMING, "p1", floatArrayOf(1f, 0f), "v1")),
            Category.LEGAL to listOf(prototype(Category.LEGAL, "p2", floatArrayOf(0f, 1f), "v2"))
        ))
        assertEquals(SemanticStatus.MODEL_INCOMPATIBLE, SemanticRouter(repo, "m", "1").classify(floatArrayOf(1f, 0f)).status)
    }

    @Test fun `calibration is applied only when its model identity matches`() {
        val calibration = object : CalibrationFunction {
            override val calibrationVersion = "cal1"
            override val embeddingModelId = "other-model"
            override val modelVersion = "1"
            override val prototypeSetVersion = "p1"
            override fun calibrate(rawScore: Double) = 0.9
        }
        val repo = Repo(mapOf(Category.PROGRAMMING to listOf(prototype(Category.PROGRAMMING, "p1", floatArrayOf(1f, 0f)))), calibration)
        val result = SemanticRouter(repo, "m", "1").classify(floatArrayOf(1f, 0f))
        assertTrue(result.calibratedScoreByCategory.isEmpty())
        assertNull(result.calibrationVersion)
    }
}