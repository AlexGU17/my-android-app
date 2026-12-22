package com.horchestra.providers.gigachat

import com.horchestra.domain.ErrorCode
import com.horchestra.providers.AuthException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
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
    fun concurrentInitialRequestsShareOneOAuthFetch() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(
            """{"access_token":"shared-access-token","expires_at":${System.currentTimeMillis() + 3_600_000L}}"""
        ))
        server.start()
        try {
            val validKey = java.util.Base64.getEncoder()
                .encodeToString("client-id:client-secret".toByteArray())
            val manager = GigaChatAuthenticationManager(
                OkHttpClient(), server.url("/oauth").toString(), "GIGACHAT_API_PERS"
            ) { validKey }

            val tokens = coroutineScope {
                (1..8).map {
                    async(Dispatchers.Default) { manager.getOrRefreshAccessToken() }
                }.awaitAll()
            }

            assertEquals(1, server.requestCount)
            assertTrue(tokens.all { it == "shared-access-token" })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parallelUnauthorizedRefreshesReuseTheFirstNewToken() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(
            """{"access_token":"old-access-token","expires_at":${System.currentTimeMillis() + 3_600_000L}}"""
        ))
        server.enqueue(MockResponse().setBody(
            """{"access_token":"new-access-token","expires_at":${System.currentTimeMillis() + 7_200_000L}}"""
        ))
        server.start()
        try {
            val validKey = java.util.Base64.getEncoder()
                .encodeToString("client-id:client-secret".toByteArray())
            val manager = GigaChatAuthenticationManager(
                OkHttpClient(), server.url("/oauth").toString(), "GIGACHAT_API_PERS"
            ) { validKey }
            assertEquals("old-access-token", manager.getOrRefreshAccessToken())

            val refreshed = coroutineScope {
                (1..8).map {
                    async(Dispatchers.Default) { manager.refreshAccessToken("gigachat") }
                }.awaitAll()
            }

            assertEquals(2, server.requestCount)
            assertTrue(refreshed.all { it == "new-access-token" })
        } finally {
            server.shutdown()
        }
    }

}
