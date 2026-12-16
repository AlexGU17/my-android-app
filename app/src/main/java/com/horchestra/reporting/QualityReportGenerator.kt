package com.horchestra.reporting

import com.horchestra.analysis.ClaimConflict
import com.horchestra.analysis.ConsensusResult
import com.horchestra.analysis.JudgeVerdict
import com.horchestra.analysis.ModelClaim
import com.horchestra.analysis.NumericCheckResult
import com.horchestra.application.ModelStatusEntry
import com.horchestra.application.QualityReportDraft
import com.horchestra.domain.ConflictStatus
import com.horchestra.domain.NumericStatus
import com.horchestra.providers.LLMResponse
import com.horchestra.routing.ComplexityResult
import com.horchestra.routing.HybridClassificationResult
import com.horchestra.routing.RouteSelection

/**
 * QualityReportGenerator (§32): чистая сборка [QualityReportDraft] из уже
 * посчитанных результатов предыдущих этапов (§6) — сам ничего не вычисляет и не
 * обращается к сети/базе, только агрегирует. "Запрос, режим, категории,
 * сложность, модели, статусы, ответы, время, доступные токены, совпадения,
 * противоречия, числовые расхождения, вывод арбитра, итоговый ответ, сведения
 * об эмбеддингах" — всё перечисленное собирается здесь в одном месте.
 */
object QualityReportGenerator {

    fun generate(
        requestId: String,
        hybrid: HybridClassificationResult,
        complexity: ComplexityResult,
        route: RouteSelection,
        responses: List<LLMResponse>,
        consensus: ConsensusResult,
        conflicts: List<ClaimConflict>,
        numericChecks: List<NumericCheckResult>,
        judgeVerdict: JudgeVerdict?,
        semanticAnalysisPerformed: Boolean,
        finalResponse: String?
    ): QualityReportDraft {
        val modelStatuses = responses.map {
            ModelStatusEntry(
                providerId = it.providerId,
                modelId = it.modelId,
                status = it.status,
                latencyMs = it.latencyMs,
                inputTokens = it.inputTokens, // null остаётся null (§22, §32) — не 0
                outputTokens = it.outputTokens
            )
        }

        val conflictsCount = conflicts.count { it.status == ConflictStatus.CONFLICT }
        val possibleConflictsCount = conflicts.count { it.status == ConflictStatus.POSSIBLE_CONFLICT }
        val numericDiscrepancies = numericChecks.count { it.status == NumericStatus.CONFLICT }

        return QualityReportDraft(
            requestId = requestId,
            finalResponse = finalResponse,
            note = buildNote(semanticAnalysisPerformed, judgeVerdict),
            routingMode = route.mode,
            primaryCategory = hybrid.primaryCategory,
            complexityScore = complexity.score,
            modelStatuses = modelStatuses,
            commonConclusionsCount = consensus.commonConclusions.size,
            uniqueClaimsCount = consensus.uniqueClaims.size,
            conflictsCount = conflictsCount,
            possibleConflictsCount = possibleConflictsCount,
            numericDiscrepanciesCount = numericDiscrepancies,
            judgeVerdict = judgeVerdict?.verdict,
            judgeMatchesParticipant = judgeVerdict?.matchesParticipant ?: false,
            semanticAnalysisPerformed = semanticAnalysisPerformed,
            // Сведения об эмбеддингах — с уровня КЛАССИФИКАЦИИ запроса (HybridRouter),
            // как того требует §32 ("для воспроизводимости решения"); NULL, если
            // семантическая классификация не выполнялась/калибровка не применялась (§9.2, §23).
            embeddingModelId = hybrid.embeddingModelId,
            embeddingModelVersion = hybrid.modelVersion,
            prototypeSetVersion = hybrid.prototypeSetVersion,
            calibrationVersion = hybrid.calibrationVersion
        )
    }

    /**
     * §21: отчёт должен указывать, что анализ основан на ответах подключённых
     * моделей и внутренних алгоритмах — внешний поиск и независимая проверка
     * фактов НЕ выполняются. §17/§38: согласие моделей — не доказательство истины.
     * §20: вывод арбитра — тоже не доказательство истины.
     */
    private fun buildNote(semanticAnalysisPerformed: Boolean, judgeVerdict: JudgeVerdict?): String = buildString {
        append("Анализ основан на ответах подключённых моделей и внутренних алгоритмах; ")
        append("внешний поиск и независимая проверка фактов не выполняются (§21). ")
        append("Согласие нескольких моделей не считается доказательством истины (§17, §38). ")
        if (!semanticAnalysisPerformed) {
            append("Семантический анализ не выполнялся — сравнение утверждений основано на базовых правилах (§17). ")
        }
        if (judgeVerdict != null) {
            append("Вывод арбитра не является доказательством истины (§20).")
            if (judgeVerdict.matchesParticipant) {
                append(" Внимание: модель-арбитр совпадает с одной из моделей-участников (§20).")
            }
        }
    }
}
