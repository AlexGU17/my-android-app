package com.horchestra.application

import com.horchestra.analysis.ClaimExtractor
import com.horchestra.analysis.ConsensusAnalyzer
import com.horchestra.analysis.JudgeValidator
import com.horchestra.analysis.ModelClaim
import com.horchestra.analysis.NormalizedResponse
import com.horchestra.analysis.NumericConsistencyChecker
import com.horchestra.analysis.ResponseNormalizer
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.embedding.analysis.ClaimGroup
import com.horchestra.embedding.analysis.SemanticSimilarityAnalyzer
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.providers.LLMResponse
import com.horchestra.reporting.QualityReportGenerator
import com.horchestra.routing.ComplexityResult
import com.horchestra.routing.HybridClassificationResult
import com.horchestra.routing.RouteSelection
import com.horchestra.analysis.ConflictDetector as AnalysisConflictDetector
import java.util.UUID

/**
 * Реальная реализация [AnalysisPipeline] (§6, §14-§20, §32): связывает уже
 * существующие модули (ResponseNormalizer, ClaimExtractor,
 * SemanticSimilarityAnalyzer, ConsensusAnalyzer, NumericConsistencyChecker,
 * ConflictDetector, JudgeValidator) и собирает итоговый отчёт через
 * [QualityReportGenerator]. Каждый шаг обёрнут так, чтобы сбой ОДНОГО модуля
 * не останавливал весь конвейер (§29) — при ошибке соответствующий шаг
 * трактуется как "не выполнялся", а не как фатальная ошибка всей операции.
 */
class DefaultAnalysisPipeline(
    private val responseNormalizer: ResponseNormalizer,
    private val claimExtractor: ClaimExtractor,
    private val similarityAnalyzer: SemanticSimilarityAnalyzer,
    private val consensusAnalyzer: ConsensusAnalyzer,
    private val numericConsistencyChecker: NumericConsistencyChecker,
    private val conflictDetector: AnalysisConflictDetector,
    /** null — арбитраж не настроен (нет доступного JudgeValidator); вызывается только если [RouteSelection.judgeModel] задан. */
    private val judgeValidator: JudgeValidator?,
    private val repository: OrchestrationRepository,
    private val errorLogManager: ErrorLogManager,
    private val appVersion: String
) : AnalysisPipeline {

    override suspend fun process(
        context: OrchestrationContext,
        hybrid: HybridClassificationResult,
        complexity: ComplexityResult,
        route: RouteSelection,
        responses: List<LLMResponse>
    ): QualityReportDraft {
        // §14: ResponseNormalizer — исходный ответ хранится отдельно от нормализованного.
        val normalized: List<NormalizedResponse> = responses.mapNotNull { responseNormalizer.normalize(it) }

        // §15: ClaimExtractor — на нормализованном тексте каждого ответа отдельно.
        val claims: List<ModelClaim> = normalized.flatMap { claimExtractor.extract(it) }
            .map { it.copy(category = hybrid.primaryCategory) }
        // model_claims (§23) — сохраняем сразу, т.к. дальнейшие шаги (conflicts/numericChecks)
        // ссылаются на claim.id как на внешний ключ в своих таблицах.
        try {
            repository.saveClaims(claims)
        } catch (e: Exception) {
            log(context.requestId, ErrorCode.STORAGE_ERROR, e.message)
        }

        // §16: SemanticSimilarityAnalyzer — null, если эмбеддинги недоступны (сравнение не запускалось).
        val similarityResult = try {
            similarityAnalyzer.analyze(claims)
        } catch (e: Exception) {
            log(context.requestId, ErrorCode.UNKNOWN_ERROR, e.message)
            null
        }
        val groups: List<ClaimGroup>? = similarityResult?.groups
        val semanticAnalysisPerformed = similarityResult != null

        // §17: ConsensusAnalyzer — при отсутствии групп использует базовые правила сам (groups=null).
        val consensus = consensusAnalyzer.analyze(claims, groups)

        // §19: NumericConsistencyChecker — по ВСЕМ парам claim'ов (ConflictDetector сам
        // отфильтрует межмодельные пары через кандидатов из similarity/numeric, см. его KDoc).
        val numericChecks = buildList {
            for (i in claims.indices) {
                for (j in i + 1 until claims.size) {
                    add(numericConsistencyChecker.check(claims[i], claims[j]))
                }
            }
        }
        try {
            repository.saveNumericChecks(numericChecks)
        } catch (e: Exception) {
            log(context.requestId, ErrorCode.STORAGE_ERROR, e.message)
        }

        // §18: ConflictDetector.
        val conflicts = try {
            conflictDetector.detect(claims, similarityResult?.pairwise, numericChecks)
        } catch (e: Exception) {
            log(context.requestId, ErrorCode.UNKNOWN_ERROR, e.message)
            emptyList()
        }
        try {
            repository.saveConflicts(conflicts)
        } catch (e: Exception) {
            log(context.requestId, ErrorCode.STORAGE_ERROR, e.message)
        }

        // §20: JudgeValidator — только для MULTI_MODEL_JUDGE/EXPERT_MODE (route.judgeModel задан).
        val judgeVerdict = if (route.judgeModel != null && judgeValidator != null) {
            try {
                judgeValidator.evaluate(
                    requestId = context.requestId,
                    originalQuery = context.query,
                    judgeModel = route.judgeModel,
                    participantModels = route.selectedModels,
                    normalizedResponses = normalized,
                    conflicts = conflicts,
                    numericChecks = numericChecks
                )
            } catch (e: Exception) {
                log(context.requestId, ErrorCode.UNKNOWN_ERROR, e.message)
                null
            }
        } else null

        if (judgeVerdict != null && route.judgeModel != null) {
            try {
                repository.saveJudgeResult(context.requestId, route.judgeModel, judgeVerdict)
            } catch (e: Exception) {
                log(context.requestId, ErrorCode.STORAGE_ERROR, e.message)
            }
        }

        val finalResponse = selectFinalResponse(normalized, claims, consensus)

        // §32: QualityReportGenerator — чистая сборка, без побочных эффектов.
        return QualityReportGenerator.generate(
            requestId = context.requestId,
            hybrid = hybrid,
            complexity = complexity,
            route = route,
            responses = responses,
            consensus = consensus,
            conflicts = conflicts,
            numericChecks = numericChecks,
            judgeVerdict = judgeVerdict,
            semanticAnalysisPerformed = semanticAnalysisPerformed,
            finalResponse = finalResponse
        )
    }

    /**
     * ТЗ НЕ специфицирует алгоритм синтеза единого "итогового ответа" из нескольких
     * ответов моделей (§11/§24 лишь говорят, что он "формируется"/"сохраняется").
     * Эвристика: предпочитаем ответ той модели, чьи утверждения чаще всего входят
     * в группы согласия (commonConclusions, §17) — как наиболее подтверждённый
     * другими моделями; при отсутствии групп — первый успешный ответ.
     */
    private fun selectFinalResponse(
        normalized: List<NormalizedResponse>,
        claims: List<ModelClaim>,
        consensus: com.horchestra.analysis.ConsensusResult
    ): String? {
        if (normalized.isEmpty()) return null

        val claimsById = claims.associateBy { it.id }
        val commonCountByModel = mutableMapOf<Pair<String, String>, Int>()
        for (group in consensus.commonConclusions) {
            for (claimId in group.claimIds) {
                val claim = claimsById[claimId] ?: continue
                val key = claim.providerId to claim.modelId
                commonCountByModel[key] = (commonCountByModel[key] ?: 0) + 1
            }
        }

        val bestModel = commonCountByModel.maxByOrNull { it.value }?.key
        val bestResponse = normalized.firstOrNull { (it.providerId to it.modelId) == bestModel }
        return (bestResponse ?: normalized.first()).normalizedText
    }

    private fun log(requestId: String, code: ErrorCode, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.WARNING,
                errorCode = code,
                component = "AnalysisPipeline",
                requestId = requestId,
                message = code.name,
                sanitizedExceptionMessage = message,
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}
