package com.horchestra.providers.common

import com.horchestra.domain.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {

    @Test
    fun `429 -- RATE_LIMITED, повторяемая ошибка`() {
        val outcome = RetryPolicy.httpStatusToOutcome(429, retryAfterSeconds = 5)

        assertTrue(outcome is AttemptOutcome.RetryableFailure)
        outcome as AttemptOutcome.RetryableFailure
        assertEquals(ErrorCode.RATE_LIMITED, outcome.errorCode)
        assertEquals(5L, outcome.retryAfterSeconds)
    }

    @Test
    fun `5xx -- повторяемая ошибка без Retry-After`() {
        val outcome = RetryPolicy.httpStatusToOutcome(503, retryAfterSeconds = null)

        assertTrue(outcome is AttemptOutcome.RetryableFailure)
    }

    @Test
    fun `401 -- AuthFailure, отдельная ветка`() {
        val outcome = RetryPolicy.httpStatusToOutcome(401, retryAfterSeconds = null)

        assertTrue(outcome is AttemptOutcome.AuthFailure)
    }

    @Test
    fun `обычный 4xx -- без повтора (§12)`() {
        val outcome = RetryPolicy.httpStatusToOutcome(400, retryAfterSeconds = null)

        assertTrue(outcome is AttemptOutcome.NonRetryableFailure)
        outcome as AttemptOutcome.NonRetryableFailure
        assertEquals(ErrorCode.INVALID_REQUEST, outcome.errorCode)
    }

    @Test
    fun `404 -- MODEL_NOT_FOUND без повтора`() {
        val outcome = RetryPolicy.httpStatusToOutcome(404, retryAfterSeconds = null)

        assertTrue(outcome is AttemptOutcome.NonRetryableFailure)
        outcome as AttemptOutcome.NonRetryableFailure
        assertEquals(ErrorCode.MODEL_NOT_FOUND, outcome.errorCode)
    }

    @Test
    fun `Retry-After имеет приоритет над экспоненциальным backoff`() {
        val seconds = RetryPolicy.backoffSeconds(attemptIndex = 0, retryAfterSeconds = 7)

        assertEquals(7.0, seconds, 0.0)
    }

    @Test
    fun `backoff не превышает верхнюю границу (8 сек, §12)`() {
        // Большой attemptIndex должен упираться в потолок, а не расти бесконечно.
        val seconds = RetryPolicy.backoffSeconds(attemptIndex = 10, retryAfterSeconds = null)

        assertTrue("backoff=$seconds должен быть в пределах [1, 8*1.3]", seconds <= 8.0 * 1.3)
    }

    @Test
    fun `backoff не меньше нижней границы (1 сек, §12)`() {
        val seconds = RetryPolicy.backoffSeconds(attemptIndex = 0, retryAfterSeconds = null)

        assertTrue("backoff=$seconds должен быть не меньше 1 сек", seconds >= 1.0)
    }
}
