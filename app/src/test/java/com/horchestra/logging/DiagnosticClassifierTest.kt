package com.horchestra.logging

import com.horchestra.domain.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class DiagnosticClassifierTest {
    @Test fun tlsDiagnosisHasHighConfidence() {
        val cause = SSLHandshakeException("handshake failed")
        assertEquals("tls_error", DiagnosticClassifier.classify(cause, null, ErrorCode.NETWORK_ERROR))
        assertEquals("HIGH", DiagnosticClassifier.confidence(cause, null, ErrorCode.NETWORK_ERROR))
    }

    @Test fun resetAndTimeoutAreClassified() {
        assertEquals("connection_reset", DiagnosticClassifier.classify(SocketException("Connection reset"), null, ErrorCode.NETWORK_ERROR))
        assertEquals("timeout", DiagnosticClassifier.classify(SocketTimeoutException("timeout"), null, ErrorCode.NETWORK_ERROR))
    }

    @Test fun rateLimitIsClassified() {
        assertEquals("rate_limited", DiagnosticClassifier.classify(null, 429, ErrorCode.RATE_LIMITED))
    }
}
