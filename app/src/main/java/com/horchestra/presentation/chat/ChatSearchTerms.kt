package com.horchestra.presentation.chat

/**
 * Unicode-aware tokenization shared by global chat search and cross-chat context retrieval.
 */
internal object ChatSearchTerms {
    fun tokenize(query: String, minLength: Int, limit: Int): List<String> {
        require(minLength > 0) { "minLength must be positive" }
        require(limit > 0) { "limit must be positive" }
        return query.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= minLength }
            .distinct()
            .take(limit)
    }
}
