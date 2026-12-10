package com.horchestra.logging

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExceptionSanitizerTest {
    private val sanitizer = DefaultExceptionSanitizer()

    @Test
    fun redactsUrlCredentialsHeadersJsonSecretsAndOpaqueTokens() {
        val secret = "sampleCredentialValue01234567890123456789"
        val raw = "GET https://example.test/api?api_key=$secret Authorization: Bearer opaqueCredentialValue0123456789 JSON: \"client_secret\": \"$secret\""
        val safe = sanitizer.sanitizeMessage(raw, setOf(secret))
        assertFalse(safe.contains(secret))
        assertFalse(safe.contains("opaqueCredentialValue0123456789"))
        assertTrue(safe.contains("***"))
    }

    @Test
    fun stackSummaryRemovesSourcePaths() {
        val safe = sanitizer.sanitizeStackSummary("at com.example.Foo(File.kt:123)\n at /home/user/private/Secret.kt:9")
        assertFalse(safe.orEmpty().contains("/home/user"))
        assertFalse(safe.orEmpty().contains("File.kt:123"))
    }
}
