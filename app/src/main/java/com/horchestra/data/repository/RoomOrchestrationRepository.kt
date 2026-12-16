package com.horchestra.data.repository

import com.horchestra.analysis.ClaimConflict
import com.horchestra.analysis.JudgeVerdict
import com.horchestra.analysis.ModelClaim
import com.horchestra.analysis.NumericCheckResult
import com.horchestra.application.OrchestrationRepository
import com.horchestra.data.ClaimConflictEntity
import com.horchestra.data.ClassificationResultEntity
import com.horchestra.data.ComplexityScoreEntity
import com.horchestra.data.JudgeResultEntity
import com.horchestra.data.ModelClaimEntity
import com.horchestra.data.ModelResponseEntity
import com.horchestra.data.NumericCheckEntity
import com.horchestra.data.QualityReportEntity
import com.horchestra.data.RequestEntity
import com.horchestra.data.RoutingDecisionEntity
import com.horchestra.data.UsageRecordEntity
import com.horchestra.data.dao.ClaimConflictDao
import com.horchestra.data.dao.ClassificationResultDao
import com.horchestra.data.dao.ComplexityScoreDao
import com.horchestra.data.dao.ConversationMessageDao
import com.horchestra.data.dao.JudgeResultDao
import com.horchestra.data.dao.ModelClaimDao
import com.horchestra.data.dao.ModelResponseDao
import com.horchestra.data.dao.NumericCheckDao
import com.horchestra.data.dao.QualityReportDao
import com.horchestra.data.dao.RequestDao
import com.horchestra.data.dao.RoutingDecisionDao
import com.horchestra.data.dao.UsageRecordDao
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ModelInfo
import com.horchestra.routing.HybridClassificationResult
import com.horchestra.routing.RouteSelection
import java.util.UUID

/**
 * Реализация [OrchestrationRepository] на Room (§23, §35 "Room DAO + миграции").
 * Каждый save-метод отвечает ровно за одну таблицу (кроме [saveModelResponse],
 * который дополнительно пишет usage_records — см. его KDoc) — без побочной
 * бизнес-логики, она вся уже посчитана вызывающим кодом (Orchestrator/
 * DefaultAnalysisPipeline).
 */
class RoomOrchestrationRepository(
    private val requestDao: RequestDao,
    private val classificationResultDao: ClassificationResultDao,
    private val complexityScoreDao: ComplexityScoreDao,
    private val routingDecisionDao: RoutingDecisionDao,
    private val modelResponseDao: ModelResponseDao,
    private val usageRecordDao: UsageRecordDao,
    private val qualityReportDao: QualityReportDao,
    private val conversationMessageDao: ConversationMessageDao,
    private val modelClaimDao: ModelClaimDao,
    private val claimConflictDao: ClaimConflictDao,
    private val numericCheckDao: NumericCheckDao,
    private val judgeResultDao: JudgeResultDao
) : OrchestrationRepository {

    override suspend fun saveRequest(requestId: String, conversationId: String, query: String, createdAt: Long) {
        requestDao.insert(RequestEntity(id = requestId, conversationId = conversationId, createdAt = createdAt, query = query))
    }

    override suspend fun saveClassification(requestId: String, hybrid: HybridClassificationResult, lexicalPrimaryScore: Double?) {
        classificationResultDao.insert(
            ClassificationResultEntity(
                id = UUID.randomUUID().toString(),
                requestId = requestId,
                primaryCategory = hybrid.primaryCategory.name,
                lexicalScore = lexicalPrimaryScore,
                // semantic_score хранит именно калиброванную S_cal_c основной категории (§23) —
                // берём её из hybridScoreByCategory НЕЛЬЗЯ (это H_c, не S_cal_c), а отдельного
                // поля калиброванного балла в HybridClassificationResult нет (только у
                // SemanticClassificationResult, которая сюда не доходит) — поэтому semantic_score
                // здесь оставлен null, если только сам hybrid не donёс его явно. См. README,
                // открытый пункт: нужно прокинуть calibratedScoreByCategory[primaryCategory] из
                // SemanticRouter через Orchestrator.tryClassifySemantic в HybridClassificationResult,
                // либо передавать его отдельным параметром в saveClassification.
                semanticScore = null,
                hybridScore = hybrid.hybridScoreByCategory[hybrid.primaryCategory],
                semanticConfidence = null,
                semanticStatus = if (hybrid.semanticAvailable) "OK" else null,
                embeddingModelId = hybrid.embeddingModelId,
                embeddingModelVersion = hybrid.modelVersion,
                prototypeSetVersion = hybrid.prototypeSetVersion,
                calibrationVersion = hybrid.calibrationVersion,
                classifiersDisagree = hybrid.classifiersDisagree
            )
        )
    }

    override suspend fun saveComplexity(requestId: String, score: Double, usesExtendedRoute: Boolean) {
        complexityScoreDao.insert(
            ComplexityScoreEntity(id = UUID.randomUUID().toString(), requestId = requestId, score = score, usesExtendedRoute = usesExtendedRoute)
        )
    }

    override suspend fun saveRoutingDecision(requestId: String, route: RouteSelection, hybrid: HybridClassificationResult) {
        routingDecisionDao.insert(
            RoutingDecisionEntity(
                id = UUID.randomUUID().toString(),
                requestId = requestId,
                routingMode = route.mode.name,
                lexicalAvailable = true, // LexicalRouter обязателен и выполняется всегда (§9.6, §28)
                semanticAvailable = hybrid.semanticAvailable,
                fallbackUsed = hybrid.fallbackUsed,
                fallbackReason = hybrid.fallbackReason?.name,
                semanticOverride = hybrid.semanticOverride
            )
        )
    }

    /**
     * Пишет И model_responses, И usage_records — это одна и та же исходная
     * информация (providerId/modelId/tokens/latency/status), но §23 держит их в
     * разных таблицах с разными сроками хранения (90 и 180 дней, §24), поэтому
     * обе строки создаются из одного LLMResponse за один вызов, а не два похожих
     * вызова из Orchestrator'а.
     */
    override suspend fun saveModelResponse(requestId: String, response: LLMResponse) {
        modelResponseDao.insert(
            ModelResponseEntity(
                id = UUID.randomUUID().toString(),
                requestId = requestId,
                providerId = response.providerId,
                modelId = response.modelId,
                status = response.status.name,
                rawText = response.rawText,
                normalizedText = null, // нормализация — отдельный шаг AnalysisPipeline, сюда ещё не доходит
                inputTokens = response.inputTokens,
                outputTokens = response.outputTokens,
                latencyMs = response.latencyMs
            )
        )
        usageRecordDao.insert(
            UsageRecordEntity(
                id = UUID.randomUUID().toString(),
                requestId = requestId,
                providerId = response.providerId,
                modelId = response.modelId,
                inputTokens = response.inputTokens,
                outputTokens = response.outputTokens,
                latencyMs = response.latencyMs,
                status = response.status.name
            )
        )
    }

    override suspend fun saveQualityReport(requestId: String, finalResponse: String, createdAt: Long) {
        qualityReportDao.insert(
            QualityReportEntity(id = UUID.randomUUID().toString(), requestId = requestId, finalResponse = finalResponse, createdAt = createdAt)
        )
    }

    override suspend fun appendMessage(conversationId: String, requestId: String?, role: String, content: String, createdAt: Long) {
        conversationMessageDao.insert(
            com.horchestra.data.ConversationMessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = conversationId,
                requestId = requestId,
                role = role,
                content = content,
                createdAt = createdAt
            )
        )
    }

    override suspend fun saveClaims(claims: List<ModelClaim>) {
        if (claims.isEmpty()) return
        modelClaimDao.insertAll(
            claims.map { claim ->
                ModelClaimEntity(
                    id = claim.id,
                    requestId = claim.requestId,
                    providerId = claim.providerId,
                    modelId = claim.modelId,
                    text = claim.text,
                    position = claim.position,
                    category = claim.category?.name
                )
            }
        )
    }

    override suspend fun saveConflicts(conflicts: List<ClaimConflict>) {
        if (conflicts.isEmpty()) return
        claimConflictDao.insertAll(
            conflicts.map { conflict ->
                ClaimConflictEntity(
                    id = UUID.randomUUID().toString(),
                    claimAId = conflict.claimAId,
                    claimBId = conflict.claimBId,
                    status = conflict.status.name
                )
            }
        )
    }

    override suspend fun saveNumericChecks(checks: List<NumericCheckResult>) {
        if (checks.isEmpty()) return
        numericCheckDao.insertAll(
            checks.map { check ->
                NumericCheckEntity(
                    id = UUID.randomUUID().toString(),
                    claimAId = check.claimAId,
                    claimBId = check.claimBId,
                    status = check.status.name,
                    relativeDiff = check.relativeDiff
                )
            }
        )
    }

    override suspend fun saveJudgeResult(requestId: String, judgeModel: ModelInfo, verdict: JudgeVerdict) {
        // Вердикт отсутствует (ошибка вызова арбитра, §20) — не формируем фиктивную
        // запись с пустой строкой (§32: "отсутствующие оценки... не отображаются как
        // фиктивные значения"), просто не сохраняем judge_results для этой операции.
        val text = verdict.verdict ?: return
        judgeResultDao.insert(
            JudgeResultEntity(
                id = UUID.randomUUID().toString(),
                requestId = requestId,
                judgeProviderId = judgeModel.providerId,
                judgeModelId = judgeModel.modelId,
                verdict = text,
                matchesParticipant = verdict.matchesParticipant
            )
        )
    }
}
