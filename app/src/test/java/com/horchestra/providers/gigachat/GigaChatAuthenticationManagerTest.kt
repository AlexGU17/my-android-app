package com.horchestra.providers.gigachat

import com.horchestra.domain.ErrorCode
import com.horchestra.providers.AuthException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import javax.net.ssl.SSLHandshakeException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GigaChatAuthenticationManagerTest {
    @Test
    fun rejectsMalformedAuthorizationKeyBeforeNetworkRequest() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val manager = GigaChatAuthenticationManager(
                OkHttpClient(),
                server.url("/oauth").toString(),
                "GIGACHAT_API_PERS"
            ) { "not-base64" }

            val error = runCatching { manager.refreshAccessToken("gigachat") }.exceptionOrNull()
            assertTrue(error is AuthException)
            assertEquals(ErrorCode.AUTH_ERROR, (error as AuthException).errorCode)
            assertTrue(error.diagnosticMessage.contains("authorization_key_invalid_base64"))
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun explainsGigaChatOauthAuthorizationDecodeError() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(400)
            .setBody("""{"code":4,"message":"Can't decode 'Authorization' header"}"""))
        server.start()
        try {
            val validKey = java.util.Base64.getEncoder()
                .encodeToString("client-id:client-secret".toByteArray())
            val manager = GigaChatAuthenticationManager(
                OkHttpClient(),
                server.url("/oauth").toString(),
                "GIGACHAT_API_PERS"
            ) { validKey }

            val error = runCatching { manager.refreshAccessToken("gigachat") }.exceptionOrNull()
            assertTrue(error is AuthException)
            assertEquals(400, (error as AuthException).httpStatus)
            assertTrue(error.diagnosticMessage.contains("oauth_server_code=4"))
            assertTrue(error.diagnosticMessage.contains("authorization_key_invalid_base64"))
            val request = server.takeRequest()
            assertEquals("H-Orchestra-Android", request.getHeader("User-Agent"))
        } finally {
            server.shutdown()
        }
    }
    @Test
    fun classifiesTlsHandshakeFailureAsCertificateTrustProblem() = runBlocking {
        val validKey = java.util.Base64.getEncoder()
            .encodeToString("client-id:client-secret".toByteArray())
        val client = OkHttpClient.Builder()
            .addInterceptor {
                throw SSLHandshakeException("certificate path could not be validated")
            }
            .build()
        val manager = GigaChatAuthenticationManager(
            client,
            "https://oauth.example.test/api/v2/oauth",
            "GIGACHAT_API_PERS"
        ) { validKey }

        val error = runCatching { manager.refreshAccessToken("gigachat") }.exceptionOrNull()

        assertTrue(error is AuthException)
        assertEquals(ErrorCode.PROVIDER_UNAVAILABLE, (error as AuthException).errorCode)
        assertEquals("oauth_tls_trust", error.stage)
        assertTrue(error.message.orEmpty().contains("import the official GigaChat root CA"))
    }

}
