package com.horchestra.application

import com.horchestra.analysis.ClaimConflict
import com.horchestra.analysis.JudgeVerdict
import com.horchestra.analysis.ModelClaim
import com.horchestra.analysis.NumericCheckResult
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ModelInfo
import com.horchestra.routing.HybridClassificationResult
import com.horchestra.routing.RouteSelection

/**
 * Персистентность результатов одной операции Orchestrator'а (§11, §23).
 * Реализация на Room DAO — следующий этап (§35, пункт "Room DAO + миграции");
 * здесь — только контракт, которым пользуется Orchestrator.
 */
interface OrchestrationRepository {
    suspend fun saveRequest(requestId: String, conversationId: String, query: String, createdAt: Long)

    /** classification_results (§23) — лексика + семантика + hybrid_score + classifiers_disagree. */
    suspend fun saveClassification(requestId: String, hybrid: HybridClassificationResult, lexicalPrimaryScore: Double?)

    /** complexity_scores (§23). */
    suspend fun saveComplexity(requestId: String, score: Double, usesExtendedRoute: Boolean)

    /** routing_decisions (§23) — включая semantic_override, fallback_reason. */
    suspend fun saveRoutingDecision(requestId: String, route: RouteSelection, hybrid: HybridClassificationResult)

    /**
     * model_responses (§23). Вызывается немедленно по готовности каждого ответа
     * (ParallelExecutor.onResponseReady) — "уже завершённые ответы сохраняются в
     * Room сразу после получения" (§12).
     */
    suspend fun saveModelResponse(requestId: String, response: LLMResponse)

    /** quality_reports (§23, §32) — после завершения AnalysisPipeline. */
    suspend fun saveQualityReport(requestId: String, finalResponse: String, createdAt: Long)

    /**
     * conversation_messages — отображаемая история чата (добавлено по явному
     * запросу пользователя: отдельные чаты с архивацией и экспортом в
     * Word/Excel, см. export.ChatExportService). role: "user" | "assistant".
     * Вызывается дважды за операцию: сразу после saveRequest (role="user",
     * содержимое — query) и после готовности report.finalResponse
     * (role="assistant") — если финальный ответ так и не сформировался,
     * второе сообщение не добавляется, а не добавляется как пустое.
     */
    suspend fun appendMessage(conversationId: String, requestId: String?, role: String, content: String, createdAt: Long)

    /**
     * model_claims (§23, §15). Раньше DefaultAnalysisPipeline считал claim'ы и
     * выбрасывал их после формирования отчёта — теперь сохраняются, т.к. это
     * отдельная обязательная таблица по §23, а не промежуточное значение.
     */
    suspend fun saveClaims(claims: List<ModelClaim>)

    /** claim_conflicts (§23, §18). */
    suspend fun saveConflicts(conflicts: List<ClaimConflict>)

    /** numeric_checks (§23, §19). */
    suspend fun saveNumericChecks(checks: List<NumericCheckResult>)

    /** judge_results (§23, §20) — только если JudgeValidator реально вызывался (route.judgeModel задан). */
    suspend fun saveJudgeResult(requestId: String, judgeModel: ModelInfo, verdict: JudgeVerdict)
}

