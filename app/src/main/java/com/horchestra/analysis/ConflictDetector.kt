package com.horchestra.analysis

import com.horchestra.domain.ConflictStatus
import com.horchestra.domain.NumericStatus
import com.horchestra.embedding.analysis.ClaimSimilarity
import com.horchestra.embedding.analysis.ClaimSimilarityStatus

data class ClaimConflict(
    val claimAId: String,
    val claimBId: String,
    val status: ConflictStatus
)

/**
 * ConflictDetector (§18): статусы CONFLICT/POSSIBLE_CONFLICT/NO_CONFLICT/AMBIGUOUS/
 * NOT_CHECKED. Семантическая близость используется для поиска КАНДИДАТОВ, но
 * окончательное решение учитывает смысл, контекст, числа и единицы измерения —
 * поэтому числовой результат (если есть) имеет приоритет над одной лишь семантикой.
 */
interface ConflictDetector {
    fun detect(
        claims: List<ModelClaim>,
        /** null — SemanticSimilarityAnalyzer не запускался (эмбеддинги недоступны). */
        pairwiseSimilarity: List<ClaimSimilarity>?,
        numericChecks: List<NumericCheckResult>
    ): List<ClaimConflict>
}

class DefaultConflictDetector(
    /** Эвристический порог "низкая смысловая близость при совпадении темы -> вероятное противоречие". */
    private val possibleConflictSimilarityThreshold: Double = 0.5
) : ConflictDetector {

    override fun detect(
        claims: List<ModelClaim>,
        pairwiseSimilarity: List<ClaimSimilarity>?,
        numericChecks: List<NumericCheckResult>
    ): List<ClaimConflict> {
        val claimsById = claims.associateBy { it.id }
        val numericByPair = numericChecks.associateBy { setOf(it.claimAId, it.claimBId) }

        // Кандидаты — пары claim'ов из РАЗНЫХ моделей. Без семантики (§17: "базовые правила
        // сопоставления") кандидатов берём из уже посчитанных numericChecks — другого
        // источника пар без эмбеддингов в этом каркасе нет.
        val candidatePairs: List<Pair<ModelClaim, ModelClaim>> = if (pairwiseSimilarity != null) {
            pairwiseSimilarity
                .filter { it.status == ClaimSimilarityStatus.OK && it.similarity != null }
                .mapNotNull { sim -> toDistinctModelPair(claimsById, sim.claimAId, sim.claimBId) }
        } else {
            numericChecks.mapNotNull { nc -> toDistinctModelPair(claimsById, nc.claimAId, nc.claimBId) }
        }

        return candidatePairs.map { (a, b) ->
            val numeric = numericByPair[setOf(a.id, b.id)]
            val similarity = pairwiseSimilarity?.find { setOf(it.claimAId, it.claimBId) == setOf(a.id, b.id) }

            val status = when {
                // Числовое расхождение — самый конкретный сигнал, приоритет над семантикой (§18).
                numeric?.status == NumericStatus.CONFLICT -> ConflictStatus.CONFLICT
                numeric?.status == NumericStatus.AMBIGUOUS -> ConflictStatus.AMBIGUOUS
                similarity == null -> ConflictStatus.NOT_CHECKED
                similarity.status == ClaimSimilarityStatus.AMBIGUOUS -> ConflictStatus.AMBIGUOUS
                similarity.similarity != null && similarity.similarity < possibleConflictSimilarityThreshold -> ConflictStatus.POSSIBLE_CONFLICT
                else -> ConflictStatus.NO_CONFLICT
            }

            ClaimConflict(a.id, b.id, status)
        }
    }

    private fun toDistinctModelPair(
        claimsById: Map<String, ModelClaim>,
        idA: String,
        idB: String
    ): Pair<ModelClaim, ModelClaim>? {
        val a = claimsById[idA] ?: return null
        val b = claimsById[idB] ?: return null
        if (a.providerId == b.providerId && a.modelId == b.modelId) return null // сравниваем только РАЗНЫЕ модели
        return a to b
    }
}
