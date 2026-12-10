package com.horchestra.analysis

import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ResponseStatus

/**
 * Нормализованный ответ (§14). Исходный ответ хранится ОТДЕЛЬНО от нормализованного —
 * оба поля сохраняются (model_responses.raw_text / normalized_text, §23).
 */
data class NormalizedResponse(
    val requestId: String,
    val providerId: String,
    val modelId: String,
    val rawText: String,
    val normalizedText: String
)

/**
 * ResponseNormalizer (§14): нормализация пробелов, переносов строк и технических
 * артефактов, выделение структурированных фрагментов. Нормализация НЕ должна
 * изменять смысл утверждений или удалять значимые числовые значения.
 */
interface ResponseNormalizer {
    /** null — ответ не SUCCESS или без текста, нормализовать нечего. */
    fun normalize(response: LLMResponse): NormalizedResponse?
}

class DefaultResponseNormalizer : ResponseNormalizer {

    override fun normalize(response: LLMResponse): NormalizedResponse? {
        if (response.status != ResponseStatus.SUCCESS) return null
        val raw = response.rawText ?: return null

        return NormalizedResponse(
            requestId = response.requestId,
            providerId = response.providerId,
            modelId = response.modelId,
            rawText = raw,
            normalizedText = normalizeText(raw)
        )
    }

    /**
     * Схлопывание пробелов/переносов строк и удаление markdown-разметки кода/
     * zero-width символов — НИЧЕГО не меняем в числах, единицах измерения или
     * формулировках, чтобы не исказить смысл (§14).
     */
    private fun normalizeText(raw: String): String {
        var t = raw.replace("\r\n", "\n")
        t = t.replace(Regex("`{1,3}"), "")
        t = t.replace(Regex("[\\u200B\\u200C\\u200D\\uFEFF]"), "")
        t = t.replace(Regex("[ \\t]+"), " ")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }
}
