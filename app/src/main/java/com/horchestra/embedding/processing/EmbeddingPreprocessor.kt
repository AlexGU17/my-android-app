package com.horchestra.embedding.processing

import com.horchestra.domain.Thresholds

/**
 * Один чанк исходного текста с сохранением порядка и смещений (§37: "перекрывающиеся
 * чанки с сохранением порядка и идентификаторов").
 */
data class TextChunk(
    val chunkId: Int,
    val text: String,
    val startOffset: Int,
    val endOffset: Int
)

/**
 * Результат препроцессинга (§37). Метаданные: preprocessingVersion, число чанков,
 * фактическая длина/токены (если доступны), стратегия агрегации и признак усечения —
 * "обрезка без фиксации запрещена".
 */
data class PreprocessedText(
    val normalizedText: String,
    val chunks: List<TextChunk>,
    val preprocessingVersion: String,
    val truncated: Boolean,
    val actualTokensIfAvailable: Int?
)

/**
 * Точный подсчёт токенов конкретной модели — если недоступен (нет токенизатора
 * runtime'а), [EmbeddingPreprocessor] использует консервативный лимит символов
 * адаптера (§37: "Если точный подсчёт токенов недоступен, используется
 * консервативный лимит символов адаптера и проверяется фактический ответ провайдера").
 */
interface TokenCounter {
    /** null, если точный подсчёт недоступен для данной модели/runtime. */
    fun exactTokenCount(text: String): Int?
}

/**
 * EmbeddingPreprocessor (§37): детерминированная подготовка текста — удаление
 * технических артефактов без изменения смысла, нормализация пробелов, проверка
 * пустого ввода, ограничение длины по лимиту модели. Для длинного текста —
 * перекрывающиеся чанки (256 токенов, overlap 32 по умолчанию).
 *
 * ВАЖНО: каждый атомарный claim обрабатывается отдельно — чанки НЕ должны
 * объединять разные утверждения (§37). Вызывающий код (ClaimExtractor →
 * SemanticSimilarityAnalyzer) обязан вызывать [preprocess] на тексте ОДНОГО claim'а,
 * а не на конкатенации нескольких.
 */
object EmbeddingPreprocessor {
    const val PREPROCESSING_VERSION = "1.0"

    /** Консервативная char-оценка токена — используется только когда [TokenCounter] недоступен. */
    private const val CHARS_PER_TOKEN_ESTIMATE = 3.0

    fun preprocess(
        rawText: String,
        maxInputTokens: Int,
        tokenCounter: TokenCounter? = null,
        chunkTokens: Int = Thresholds.Chunking.CHUNK_TOKENS,
        overlapTokens: Int = Thresholds.Chunking.OVERLAP_TOKENS
    ): PreprocessedText {
        require(chunkTokens > overlapTokens) { "overlap должен быть меньше размера чанка" }

        val normalized = normalizeWhitespaceAndArtifacts(rawText)

        // Проверка пустого ввода (§37).
        if (normalized.isBlank()) {
            return PreprocessedText(
                normalizedText = "",
                chunks = emptyList(),
                preprocessingVersion = PREPROCESSING_VERSION,
                truncated = false,
                actualTokensIfAvailable = 0
            )
        }

        val exactTokens = tokenCounter?.exactTokenCount(normalized)
        val maxCharsForModel = (maxInputTokens * CHARS_PER_TOKEN_ESTIMATE).toInt()
        val chunkCharSize = (chunkTokens * CHARS_PER_TOKEN_ESTIMATE).toInt()
        val overlapCharSize = (overlapTokens * CHARS_PER_TOKEN_ESTIMATE).toInt()

        // maxInputTokens модели превышать нельзя (§37) — усечение ВСЕГДА фиксируется флагом
        // truncated, независимо от того, по точному счётчику токенов или по char-оценке.
        var truncated = false
        var text = normalized
        val overLimitByExactCount = exactTokens != null && exactTokens > maxInputTokens
        val overLimitByCharEstimate = exactTokens == null && text.length > maxCharsForModel
        if (overLimitByExactCount || overLimitByCharEstimate) {
            text = text.take(maxCharsForModel)
            truncated = true
        }

        val chunks = buildChunks(text, chunkCharSize, overlapCharSize)

        return PreprocessedText(
            normalizedText = text,
            chunks = chunks,
            preprocessingVersion = PREPROCESSING_VERSION,
            truncated = truncated,
            actualTokensIfAvailable = exactTokens
        )
    }

    private fun buildChunks(text: String, chunkCharSize: Int, overlapCharSize: Int): List<TextChunk> {
        if (text.length <= chunkCharSize) {
            return listOf(TextChunk(0, text, 0, text.length))
        }
        val chunks = mutableListOf<TextChunk>()
        var start = 0
        var chunkId = 0
        while (start < text.length) {
            val end = minOf(start + chunkCharSize, text.length)
            chunks.add(TextChunk(chunkId, text.substring(start, end), start, end))
            chunkId += 1
            if (end == text.length) break
            // Перекрытие, сохраняя порядок (§37); защита от зацикливания при overlap >= chunkCharSize
            // невозможна благодаря require(chunkTokens > overlapTokens) выше.
            start = (end - overlapCharSize).coerceAtLeast(start + 1)
        }
        return chunks
    }

    /**
     * Удаление технических артефактов БЕЗ изменения смысла и без удаления значимых
     * числовых значений (§14, §37): схлопывание пробелов/множественных переносов строк,
     * удаление markdown-разметки кода и zero-width символов. Числа, единицы измерения
     * и слова не трогаем.
     */
    private fun normalizeWhitespaceAndArtifacts(raw: String): String {
        var t = raw
        t = t.replace(Regex("`{1,3}"), "")
        t = t.replace(Regex("[\\u200B\\u200C\\u200D\\uFEFF]"), "")
        t = t.replace(Regex("[ \\t]+"), " ")
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t.trim()
    }
}
