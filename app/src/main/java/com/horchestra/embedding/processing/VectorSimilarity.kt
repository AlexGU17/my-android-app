package com.horchestra.embedding.processing

/** Результат сравнения двух векторов (§16): AMBIGUOUS если норма хотя бы одного вектора нулевая. */
enum class SimilarityStatus { OK, AMBIGUOUS, NOT_CHECKED }

data class SimilarityResult(val value: Double?, val status: SimilarityStatus)

object VectorSimilarity {

    /**
     * L2-нормализация вектора. Возвращает null, если норма равна нулю или не является
     * конечным числом (NaN/Infinity) — вызывающий код должен трактовать это как
     * SemanticStatus.INVALID_VECTOR (§9.7).
     */
    fun l2Normalize(vector: FloatArray): FloatArray? {
        var sumSquares = 0.0
        for (x in vector) {
            if (!x.isFinite()) return null
            sumSquares += x.toDouble() * x.toDouble()
        }
        val norm = kotlin.math.sqrt(sumSquares)
        if (norm == 0.0 || !norm.isFinite()) return null
        return FloatArray(vector.size) { i -> (vector[i] / norm).toFloat() }
    }

    fun isFiniteNonZeroNorm(vector: FloatArray): Boolean {
        var sumSquares = 0.0
        for (x in vector) {
            if (!x.isFinite()) return false
            sumSquares += x.toDouble() * x.toDouble()
        }
        return sumSquares.isFinite() && sumSquares > 0.0
    }

    /**
     * cosine(A,B) = (A·B) / (||A||·||B||) (§16).
     * Если норма хотя бы одного вектора равна нулю — результат AMBIGUOUS, не выбрасывает исключение.
     */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): SimilarityResult {
        require(a.size == b.size) { "Размерности векторов не совпадают: ${a.size} vs ${b.size}" }

        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            if (!a[i].isFinite() || !b[i].isFinite()) {
                return SimilarityResult(null, SimilarityStatus.AMBIGUOUS)
            }
            dot += a[i].toDouble() * b[i].toDouble()
            normA += a[i].toDouble() * a[i].toDouble()
            normB += b[i].toDouble() * b[i].toDouble()
        }
        if (normA == 0.0 || normB == 0.0) {
            return SimilarityResult(null, SimilarityStatus.AMBIGUOUS)
        }
        val sim = dot / (kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB))
        // Защита от погрешностей округления: ограничиваем диапазоном [-1, 1].
        val clamped = sim.coerceIn(-1.0, 1.0)
        return SimilarityResult(clamped, SimilarityStatus.OK)
    }

    /** Максимум сырого S_c = max(sim(q,p)) по всем эталонам категории (§9.2). */
    fun maxSimilarity(query: FloatArray, prototypes: List<FloatArray>): SimilarityResult {
        if (prototypes.isEmpty()) return SimilarityResult(null, SimilarityStatus.NOT_CHECKED)
        var best: Double? = null
        for (p in prototypes) {
            val r = cosineSimilarity(query, p)
            if (r.status == SimilarityStatus.OK && r.value != null) {
                if (best == null || r.value > best) best = r.value
            }
        }
        return if (best != null) SimilarityResult(best, SimilarityStatus.OK)
        else SimilarityResult(null, SimilarityStatus.AMBIGUOUS)
    }

    /**
     * Усредняет эмбеддинги фрагментов покомпонентно и L2-нормализует результат.
     * Возвращает null для пустого списка, несовпадающих размерностей,
     * нечисловых значений или нулевой итоговой нормы.
     */
    fun meanNormalizeChunks(chunks: List<FloatArray>): FloatArray? {
        if (chunks.isEmpty()) return null
        val dimensions = chunks.first().size
        if (dimensions == 0 || chunks.any { it.size != dimensions }) return null

        val mean = DoubleArray(dimensions)
        for (vector in chunks) {
            for (i in vector.indices) {
                val value = vector[i]
                if (!value.isFinite()) return null
                mean[i] += value.toDouble()
            }
        }
        val count = chunks.size.toDouble()
        val averaged = FloatArray(dimensions) { i -> (mean[i] / count).toFloat() }
        return l2Normalize(averaged)
    }

}
