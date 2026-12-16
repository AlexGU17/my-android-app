package com.horchestra.analysis

import com.horchestra.embedding.analysis.ClaimGroup

data class ConsensusResult(
    /** Группы claim'ов, подтверждённые НЕСКОЛЬКИМИ разными моделями — общие выводы (§17). */
    val commonConclusions: List<ClaimGroup>,
    /** Claim встречается только у одной модели — уникальные/неподтверждённые. */
    val uniqueClaims: List<ModelClaim>
)

/**
 * ConsensusAnalyzer (§17): анализирует совпадения между утверждениями, используя
 * семантические группы при их наличии. Согласие НЕСКОЛЬКИХ моделей НЕ считается
 * доказательством истины (§17, §38). При отключённых эмбеддингах используются
 * базовые правила сопоставления (точное совпадение нормализованного текста).
 */
interface ConsensusAnalyzer {
    /** [groups] — от SemanticSimilarityAnalyzer; null, если семантический анализ не выполнялся. */
    fun analyze(claims: List<ModelClaim>, groups: List<ClaimGroup>?): ConsensusResult
}

class DefaultConsensusAnalyzer : ConsensusAnalyzer {

    override fun analyze(claims: List<ModelClaim>, groups: List<ClaimGroup>?): ConsensusResult {
        val claimsById = claims.associateBy { it.id }

        // Базовые правила сопоставления при отключённых эмбеддингах (§17): точное
        // совпадение нормализованного (trim + lowercase) текста claim'а.
        val effectiveGroups = groups ?: claims
            .groupBy { it.text.trim().lowercase() }
            .values
            .map { group -> ClaimGroup(group.map { it.id }) }

        val commonConclusions = mutableListOf<ClaimGroup>()
        val uniqueClaims = mutableListOf<ModelClaim>()

        for (group in effectiveGroups) {
            val groupClaims = group.claimIds.mapNotNull { claimsById[it] }
            val distinctModels = groupClaims.map { it.providerId to it.modelId }.distinct()
            if (distinctModels.size >= 2) {
                commonConclusions.add(group) // согласие НЕСКОЛЬКИХ моделей (§17)
            } else {
                uniqueClaims.addAll(groupClaims)
            }
        }

        return ConsensusResult(commonConclusions = commonConclusions, uniqueClaims = uniqueClaims)
    }
}
