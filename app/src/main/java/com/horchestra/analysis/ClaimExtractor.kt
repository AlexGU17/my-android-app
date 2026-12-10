package com.horchestra.analysis

import com.horchestra.domain.Category
import java.util.UUID

/**
 * Атомарное утверждение (§15): id, requestId, providerId, modelId, текст, позиция
 * в исходном ответе, категория, метаданные.
 */
data class ModelClaim(
    val id: String,
    val requestId: String,
    val providerId: String,
    val modelId: String,
    val text: String,
    val position: Int,
    /** Категория запроса (из HybridRouter) — ClaimExtractor её не определяет, проставляется вызывающим кодом. */
    val category: Category? = null
)

/**
 * ClaimExtractor (§15): выделяет атомарные утверждения из ответов. Выделение МОЖЕТ
 * быть эвристическим и НЕ гарантируется как безошибочное — ТЗ прямо это допускает.
 */
interface ClaimExtractor {
    fun extract(normalized: NormalizedResponse): List<ModelClaim>
}

/**
 * Эвристика: сперва делим по пунктам списка (строки, начинающиеся с "-", "*", "•"
 * или "N." / "N)"), остальной текст — по границам предложений (. ! ?), с защитой от
 * разрыва на десятичных дробях ("3.14") за счёт требования заглавной буквы/цифры
 * после разделителя.
 */
class HeuristicClaimExtractor : ClaimExtractor {

    private val bulletRegex = Regex("^\\s*([-*•]|\\d+[.)])\\s+")
    private val sentenceBoundaryRegex = Regex("(?<=[.!?])\\s+(?=[А-ЯA-ZЁ0-9])")

    override fun extract(normalized: NormalizedResponse): List<ModelClaim> {
        val segments = splitIntoSegments(normalized.normalizedText)
        return segments.map { segment ->
            ModelClaim(
                id = UUID.randomUUID().toString(),
                requestId = normalized.requestId,
                providerId = normalized.providerId,
                modelId = normalized.modelId,
                text = segment.text,
                position = segment.startOffset
            )
        }
    }

    private data class Segment(val text: String, val startOffset: Int)

    private fun splitIntoSegments(text: String): List<Segment> {
        if (text.isBlank()) return emptyList()

        val segments = mutableListOf<Segment>()
        val lines = text.split("\n")
        var offset = 0
        val buffer = StringBuilder()
        var bufferStart = 0

        fun flushBuffer() {
            val chunk = buffer.toString().trim()
            if (chunk.isNotEmpty()) segments.addAll(splitSentences(chunk, bufferStart))
            buffer.clear()
        }

        for (line in lines) {
            val trimmedLine = line.trim()
            if (trimmedLine.isNotEmpty() && bulletRegex.containsMatchIn(line)) {
                flushBuffer()
                segments.add(Segment(trimmedLine, offset))
            } else {
                if (buffer.isEmpty()) bufferStart = offset
                buffer.append(line).append(' ')
            }
            offset += line.length + 1 // +1 за символ \n, убранный split'ом
        }
        flushBuffer()
        return segments
    }

    private fun splitSentences(text: String, baseOffset: Int): List<Segment> {
        val result = mutableListOf<Segment>()
        var start = 0
        for (match in sentenceBoundaryRegex.findAll(text)) {
            val end = match.range.first + 1
            val sentence = text.substring(start, end).trim()
            if (sentence.isNotEmpty()) result.add(Segment(sentence, baseOffset + start))
            start = match.range.last + 1
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) result.add(Segment(tail, baseOffset + start))
        return result
    }
}
