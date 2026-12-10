package com.horchestra.application

import com.horchestra.domain.Category
import com.horchestra.domain.RouteMode
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ResponseStatus
import com.horchestra.routing.ComplexityResult
import com.horchestra.routing.HybridClassificationResult
import com.horchestra.routing.RouteSelection

/**
 * Продолжение конвейера §6 после ParallelExecutor: ResponseNormalizer -> ClaimExtractor
 * -> SemanticSimilarityAnalyzer -> ConsensusAnalyzer -> NumericConsistencyChecker ->
 * ConflictDetector -> JudgeValidator (при необходимости) -> QualityReportGenerator.
 *
 * Orchestrator зависит только от этого интерфейса (см. [DefaultAnalysisPipeline] для
 * реальной реализации, [NoOpAnalysisPipeline] — для тестов/раннего каркаса).
 */
interface AnalysisPipeline {
    suspend fun process(
        context: OrchestrationContext,
        hybrid: HybridClassificationResult,
        complexity: ComplexityResult,
        route: RouteSelection,
        responses: List<LLMResponse>
    ): QualityReportDraft
}

/**
 * Черновик отчёта о качестве (§32). Отчёт содержит запрос, режим, категории,
 * сложность, модели, статусы, ответы, время, доступные токены, совпадения,
 * противоречия, числовые расхождения, вывод арбитра, итоговый ответ и сведения
 * об эмбеддингах. Для воспроизводимости решения отчёт также показывает
 * embedding_model_id/version, prototype_set_version, calibration_version, если
 * они применялись. Если семантический анализ не выполнялся — это явно указывается;
 * отсутствующие оценки/версии НЕ отображаются как нулевые или фиктивные значения —
 * поэтому все соответствующие поля здесь nullable, а не со значением по умолчанию "".
 */
data class QualityReportDraft(
    val requestId: String,
    val finalResponse: String?,
    val note: String,
    val routingMode: RouteMode? = null,
    val primaryCategory: Category? = null,
    val complexityScore: Double? = null,
    val modelStatuses: List<ModelStatusEntry> = emptyList(),
    val commonConclusionsCount: Int = 0,
    val uniqueClaimsCount: Int = 0,
    val conflictsCount: Int = 0,
    val possibleConflictsCount: Int = 0,
    val numericDiscrepanciesCount: Int = 0,
    /** Вывод арбитра (§20) — не является доказательством истины. */
    val judgeVerdict: String? = null,
    val judgeMatchesParticipant: Boolean = false,
    val semanticAnalysisPerformed: Boolean = false,
    val embeddingModelId: String? = null,
    val embeddingModelVersion: String? = null,
    val prototypeSetVersion: String? = null,
    val calibrationVersion: String? = null
)

data class ModelStatusEntry(
    val providerId: String,
    val modelId: String,
    val status: ResponseStatus,
    val latencyMs: Long?,
    val inputTokens: Int?, // null — неизвестно (§22), НЕ 0
    val outputTokens: Int?
)

/** Заглушка — используется, пока DefaultAnalysisPipeline не подключена (тесты/ранний каркас). */
class NoOpAnalysisPipeline : AnalysisPipeline {
    override suspend fun process(
        context: OrchestrationContext,
        hybrid: HybridClassificationResult,
        complexity: ComplexityResult,
        route: RouteSelection,
        responses: List<LLMResponse>
    ): QualityReportDraft {
        val firstSuccess = responses.firstOrNull { it.status == ResponseStatus.SUCCESS }
        return QualityReportDraft(
            requestId = context.requestId,
            finalResponse = firstSuccess?.rawText,
            note = "Анализ ответов не выполнялся (NoOpAnalysisPipeline)",
            routingMode = route.mode,
            primaryCategory = hybrid.primaryCategory,
            complexityScore = complexity.score
        )
    }
}
