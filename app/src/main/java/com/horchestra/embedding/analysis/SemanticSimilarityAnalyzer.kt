package com.horchestra.embedding.analysis

import com.horchestra.analysis.ModelClaim
import com.horchestra.domain.Thresholds
import com.horchestra.embedding.api.EmbeddingProvider
import kotlinx.coroutines.CancellationException
import com.horchestra.embedding.processing.SimilarityStatus
import com.horchestra.embedding.processing.VectorSimilarity

enum class ClaimSimilarityStatus { OK, AMBIGUOUS, NOT_CHECKED }

data class ClaimSimilarity(
    val claimAId: String,
    val claimBId: String,
    val similarity: Double?,
    val status: ClaimSimilarityStatus
)

data class ClaimGroup(val claimIds: List<String>)

data class SimilarityAnalysisResult(
    val groups: List<ClaimGroup>,
    val pairwise: List<ClaimSimilarity>
)

/**
 * SemanticSimilarityAnalyzer (§16): сравнивает смысловую близость claim'ов,
 * группирует близкие фрагменты. cosine similarity, порог группировки — 0.87
 * (стартовый, калибруется отдельно на пару (embeddingModelId, modelVersion), §16).
 * Сравнение разрешено ТОЛЬКО при полном совпадении этой пары.
 *
 * Семантическая близость НЕ доказывает согласие/противоречие и не заменяет
 * проверку чисел и контекста (§16, §38) — используется только как источник
 * КАНДИДАТОВ для ConflictDetector/ConsensusAnalyzer.
 */
interface SemanticSimilarityAnalyzer {
    /**
     * null, если сравнение вообще НЕ запускалось (эмбеддинги недоступны) — это
     * отличается от AMBIGUOUS (сравнение запущено, но норма вектора нулевая) и от
     * пустого списка групп (§16: "NOT_CHECKED используется только тогда, когда
     * сравнение не запускалось").
     */
    suspend fun analyze(claims: List<ModelClaim>): SimilarityAnalysisResult?
}

class DefaultSemanticSimilarityAnalyzer(
    private val embeddingProvider: EmbeddingProvider?,
    private val groupingThreshold: Double = Thresholds.Similarity.GROUPING_COSINE_THRESHOLD
) : SemanticSimilarityAnalyzer {

    override suspend fun analyze(claims: List<ModelClaim>): SimilarityAnalysisResult? {
        val provider = embeddingProvider ?: return null // эмбеддинги недоступны — сравнение не запускалось (§16)
        if (claims.size < 2) {
            return SimilarityAnalysisResult(groups = claims.map { ClaimGroup(listOf(it.id)) }, pairwise = emptyList())
        }

        // Каждый claim обрабатывается отдельно (§37) — один эмбеддинг на claim, без объединения.
        val embeddings = claims.associate { claim ->
            claim.id to try {
                provider.generateEmbedding(claim.text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

        val validEmbeddings = embeddings.filterValues { it?.vector != null && it.normalized }.mapValues { it.value!! }
        if (validEmbeddings.size < 2) {
            return SimilarityAnalysisResult(groups = claims.map { ClaimGroup(listOf(it.id)) }, pairwise = emptyList())
        }

        // Сравнение разрешено только при полном совпадении (embeddingModelId, modelVersion) (§16) —
        // берём самую частую пару как "референсную" и сравниваем только claim'ы, совместимые с ней.
        val modelPairCounts = validEmbeddings.values.groupingBy { it.modelId to it.modelVersion }.eachCount()
        val referenceModelPair = modelPairCounts.maxByOrNull { it.value }!!.key
        val compatibleIds = validEmbeddings.filter { (_, e) -> (e.modelId to e.modelVersion) == referenceModelPair }.keys.toList()

        val pairwise = mutableListOf<ClaimSimilarity>()
        // Union-Find для группировки по порогу (§16).
        val parent = compatibleIds.associateWith { it }.toMutableMap()
        fun find(x: String): String {
            var r = x
            while (parent[r] != r) r = parent.getValue(r)
            return r
        }
        fun union(a: String, b: String) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }

        for (i in compatibleIds.indices) {
            for (j in i + 1 until compatibleIds.size) {
                val idA = compatibleIds[i]
                val idB = compatibleIds[j]
                val vecA = validEmbeddings.getValue(idA).vector!!
                val vecB = validEmbeddings.getValue(idB).vector!!
                val sim = VectorSimilarity.cosineSimilarity(vecA, vecB)
                val status = when (sim.status) {
                    SimilarityStatus.OK -> ClaimSimilarityStatus.OK
                    SimilarityStatus.AMBIGUOUS -> ClaimSimilarityStatus.AMBIGUOUS
                    SimilarityStatus.NOT_CHECKED -> ClaimSimilarityStatus.NOT_CHECKED
                }
                pairwise.add(ClaimSimilarity(idA, idB, sim.value, status))
                if (status == ClaimSimilarityStatus.OK && sim.value != null && sim.value >= groupingThreshold) {
                    union(idA, idB)
                }
            }
        }

        val groups = compatibleIds.groupBy { find(it) }.values.map { ClaimGroup(it) } +
            claims.filter { it.id !in compatibleIds }.map { ClaimGroup(listOf(it.id)) } // несовместимые claim'ы — каждый в своей группе

        return SimilarityAnalysisResult(groups = groups, pairwise = pairwise)
    }
}
