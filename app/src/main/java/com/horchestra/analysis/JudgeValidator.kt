package com.horchestra.analysis

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import com.horchestra.providers.LLMRequest
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ModelInfo
import com.horchestra.providers.ProviderManager
import com.horchestra.providers.ResponseStatus
import java.util.UUID

/**
 * Вывод арбитра (§20). matchesParticipant=true, если арбитр совпадает с одной из
 * моделей-участников — это лишь ПРЕДУПРЕЖДЕНИЕ (§20: "совпадение арбитра с
 * участником отмечается предупреждением"), не ошибка и не повод исключить вердикт.
 * verdict=null при сбое вызова модели-арбитра — отсутствие вердикта фиксируется
 * errorCode, а не пустой строкой (§32: "отсутствующие оценки... не отображаются
 * как... фиктивные значения").
 */
data class JudgeVerdict(
    val verdict: String?,
    val matchesParticipant: Boolean,
    val errorCode: ErrorCode?
)

/**
 * JudgeValidator (§20): анализирует исходный запрос, ответы, утверждения,
 * совпадения, противоречия и числовые расхождения; оценивает полноту, логическую
 * согласованность, расхождения, обоснованность и неоднозначность. По возможности
 * независим от моделей-участников. Вывод арбитра НЕ является доказательством истины.
 *
 * Реализация делает ОБЫЧНЫЙ вызов LLM через [ProviderManager] с промптом,
 * содержащим контекст анализа — ТЗ не specifицирует формат промпта арбитра,
 * ниже — разумная по умолчанию структура на русском языке.
 */
class JudgeValidator(
    private val providerManager: ProviderManager,
    private val errorLogManager: ErrorLogManager,
    private val appVersion: String,
    private val judgeTimeoutMs: Long = 30_000
) {
    suspend fun evaluate(
        requestId: String,
        originalQuery: String,
        judgeModel: ModelInfo,
        participantModels: List<ModelInfo>,
        normalizedResponses: List<NormalizedResponse>,
        conflicts: List<ClaimConflict>,
        numericChecks: List<NumericCheckResult>
    ): JudgeVerdict {
        val matchesParticipant = participantModels.any {
            it.providerId == judgeModel.providerId && it.modelId == judgeModel.modelId
        }

        val provider = providerManager.get(judgeModel.providerId)
        if (provider == null) {
            log(requestId, ErrorCode.PROVIDER_UNAVAILABLE, "Арбитр ${judgeModel.providerId} не зарегистрирован")
            return JudgeVerdict(null, matchesParticipant, ErrorCode.PROVIDER_UNAVAILABLE)
        }

        val prompt = buildPrompt(originalQuery, normalizedResponses, conflicts, numericChecks)
        val request = LLMRequest(
            requestId = requestId,
            providerId = judgeModel.providerId,
            modelId = judgeModel.modelId,
            prompt = prompt,
            timeoutMs = judgeTimeoutMs
        )

        val response: LLMResponse = try {
            provider.sendRequest(request)
        } catch (e: Exception) {
            log(requestId, ErrorCode.UNKNOWN_ERROR, e.message)
            return JudgeVerdict(null, matchesParticipant, ErrorCode.UNKNOWN_ERROR)
        }

        return if (response.status == ResponseStatus.SUCCESS && response.rawText != null) {
            JudgeVerdict(response.rawText, matchesParticipant, null)
        } else {
            JudgeVerdict(null, matchesParticipant, response.errorCode ?: ErrorCode.UNKNOWN_ERROR)
        }
    }

    private fun buildPrompt(
        query: String,
        responses: List<NormalizedResponse>,
        conflicts: List<ClaimConflict>,
        numericChecks: List<NumericCheckResult>
    ): String = buildString {
        appendLine("Ты выступаешь независимым арбитром при сравнении ответов нескольких языковых моделей.")
        appendLine("Оцени полноту, логическую согласованность, обоснованность и явные расхождения между ответами.")
        appendLine("Не утверждай окончательную истинность — только укажи, какой ответ (или комбинация) выглядит надёжнее и почему.")
        appendLine()
        appendLine("Исходный запрос пользователя:")
        appendLine(query)
        appendLine()
        appendLine("Ответы моделей:")
        responses.forEachIndexed { idx, r ->
            appendLine("--- Ответ ${idx + 1} (${r.providerId}/${r.modelId}) ---")
            appendLine(r.normalizedText)
        }
        if (conflicts.any { it.status.name == "CONFLICT" || it.status.name == "POSSIBLE_CONFLICT" }) {
            appendLine()
            appendLine("Автоматически обнаруженные возможные противоречия между утверждениями: ${conflicts.count { it.status.name == "CONFLICT" }} точных, ${conflicts.count { it.status.name == "POSSIBLE_CONFLICT" }} вероятных.")
        }
        if (numericChecks.any { it.status.name == "CONFLICT" }) {
            appendLine("Обнаружены числовые расхождения между ответами: ${numericChecks.count { it.status.name == "CONFLICT" }}.")
        }
    }

    private fun log(requestId: String, code: ErrorCode, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.WARNING,
                errorCode = code,
                component = "JudgeValidator",
                requestId = requestId,
                message = code.name,
                sanitizedExceptionMessage = message,
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}
