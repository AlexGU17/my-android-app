package com.horchestra.presentation.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChatSearchTermsTest {
    @Test
    fun tokenizesCyrillicAndLatinWords() {
        assertEquals(
            listOf("gigachat", "yandexgpt", "ошибка", "jpeg"),
            ChatSearchTerms.tokenize("GigaChat, YandexGPT: ошибка JPEG!", minLength = 2, limit = 10)
        )
    }

    @Test
    fun removesShortAndDuplicateTermsAndHonorsLimit() {
        assertEquals(
            listOf("контекст", "вложение"),
            ChatSearchTerms.tokenize("и контекст контекст а вложение поиск", minLength = 5, limit = 2)
        )
    }

    @Test
    fun rejectsNonPositiveMinimumLength() {
        assertThrows(IllegalArgumentException::class.java) {
            ChatSearchTerms.tokenize("поиск", minLength = 0, limit = 5)
        }
    }

    @Test
    fun rejectsNonPositiveLimit() {
        assertThrows(IllegalArgumentException::class.java) {
            ChatSearchTerms.tokenize("поиск", minLength = 2, limit = 0)
        }
    }
}
