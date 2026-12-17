package com.horchestra.providers

import com.horchestra.BoundedTest
import com.horchestra.domain.LogLevel
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.ExportResult
import com.horchestra.logging.LogEntry
import com.horchestra.providers.deepseek.DeepSeekProvider
import com.horchestra.providers.gigachat.GigaChatAuthenticationManager
import com.horchestra.providers.gigachat.GigaChatHttpClientFactory
import com.horchestra.providers.gigachat.GigaChatProvider
import com.horchestra.providers.qwen.QwenProvider
import com.horchestra.providers.yandexgpt.YandexGptProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

class ProviderAdaptersSmokeTest : BoundedTest() {
    private val logs = TestErrorLogManager()
    private val sanitizer = DefaultExceptionSanitizer()

    @Test fun nativeOpenAiSendsAuthenticatedChatCompletion() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(OPENAI_RESPONSE))
            val provider = com.horchestra.providers.openai.OpenAIProvider(
                config("openai", server.url("/").toString().trimEnd('/'), "gpt-test"),
                OkHttpClient(), logs, sanitizer, "test"
            ) { "openai-test-key" }
            assertTrue(provider.testConnection().success)
            val request = server.takeRequest()
            assertEquals("/v1/chat/completions", request.path)
            assertEquals("Bearer openai-test-key", request.getHeader("Authorization"))
        }
    }

    @Test fun deepSeekSendsAuthenticatedChatCompletion() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(OPENAI_RESPONSE))
            val provider = DeepSeekProvider(config("deepseek", server.url("/").toString().trimEnd('/'), "deepseek-flash"),
                OkHttpClient(), logs, sanitizer, "test") { "deepseek-test-key" }
            assertTrue(provider.testConnection().success)
            val request = server.takeRequest()
            assertEquals("/chat/completions", request.path)
            assertEquals("Bearer deepseek-test-key", request.getHeader("Authorization"))
        }
    }

    @Test fun qwenUsesDashScopeCompatibleEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(OPENAI_RESPONSE))
            val provider = QwenProvider(config("qwen", server.url("/").toString().trimEnd('/'), "qwen-plus"),
                OkHttpClient(), logs, sanitizer, "test") { "dashscope-test-key" }
            assertTrue(provider.testConnection().success)
            val request = server.takeRequest()
            assertEquals("/compatible-mode/v1/chat/completions", request.path)
            assertEquals("Bearer dashscope-test-key", request.getHeader("Authorization"))
        }
    }

    @Test fun yandexGptUsesFolderScopedFoundationModelsApi() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(YANDEX_RESPONSE))
            val provider = YandexGptProvider(
                config("yandexgpt", server.url("/").toString().trimEnd('/'), "yandexgpt/latest",
                    YandexGptProvider.defaultParameterRanges()),
                OkHttpClient(), logs, sanitizer, "test", "folder-test"
            ) { "yandex-test-key" }
            assertTrue(provider.testConnection().success)
            val request = server.takeRequest()
            assertEquals("/foundationModels/v1/completion", request.path)
            assertEquals("Api-Key yandex-test-key", request.getHeader("Authorization"))
            assertEquals("folder-test", request.getHeader("x-folder-id"))
        }
    }

    @Test fun gigaChatPerformsOAuthThenChatCompletion() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""{"access_token":"mock-access-token","expires_at":4102444800}"""))
            server.enqueue(jsonResponse(OPENAI_RESPONSE))
            val client = GigaChatHttpClientFactory.create(null)
            val auth = GigaChatAuthenticationManager(client, server.url("/api/v2/oauth").toString(),
                "GIGACHAT_API_PERS") { "Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ=" }
            val provider = GigaChatProvider(
                config("gigachat", server.url("/").toString().trimEnd('/'), "GigaChat",
                    GigaChatProvider.defaultParameterRanges()),
                client, auth, logs, sanitizer, "test"
            )
            assertTrue(provider.testConnection().success)
            val oauth = server.takeRequest()
            assertEquals("/api/v2/oauth", oauth.path)
            assertEquals("Basic Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ=", oauth.getHeader("Authorization"))
            val chat = server.takeRequest()
            assertEquals("/v1/chat/completions", chat.path)
            assertEquals("Bearer mock-access-token", chat.getHeader("Authorization"))
        }
    }


    @Test fun providerHttpCallsAreDispatchedOffAndroidMainThread() = runBlocking {
        val uiDispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "android-ui-test")
        }.asCoroutineDispatcher()
        Dispatchers.setMain(uiDispatcher)
        try {
            MockWebServer().use { server ->
                server.enqueue(jsonResponse("""{"access_token":"mock-access-token","expires_at":4102444800}"""))
                server.enqueue(jsonResponse(OPENAI_RESPONSE))
                val observedThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
                val client = GigaChatHttpClientFactory.create(null).newBuilder()
                    .addInterceptor { chain ->
                        observedThreads += Thread.currentThread().name
                        chain.proceed(chain.request())
                    }.build()
                val auth = GigaChatAuthenticationManager(
                    client, server.url("/oauth").toString(), "GIGACHAT_API_PERS"
                ) { "Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ=" }
                val giga = GigaChatProvider(
                    config("gigachat", server.url("/").toString().trimEnd('/'), "GigaChat",
                        GigaChatProvider.defaultParameterRanges()),
                    client, auth, logs, sanitizer, "test"
                )
                val gigaResult = withContext(Dispatchers.Main) { giga.testConnection() }
                assertTrue(gigaResult.success)
                assertEquals("/oauth", server.takeRequest().path)
                assertEquals("/v1/chat/completions", server.takeRequest().path)
                assertTrue(observedThreads.isNotEmpty())
                assertTrue(observedThreads.none { it == "android-ui-test" })
            }

            MockWebServer().use { server ->
                server.enqueue(jsonResponse(YANDEX_RESPONSE))
                val observedThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    observedThreads += Thread.currentThread().name
                    chain.proceed(chain.request())
                }.build()
                val yandex = YandexGptProvider(
                    config("yandexgpt", server.url("/").toString().trimEnd('/'), "yandexgpt/latest",
                        YandexGptProvider.defaultParameterRanges()),
                    client, logs, sanitizer, "test", "folder-test"
                ) { "test-only-yandex-key" }
                val result = withContext(Dispatchers.Main) { yandex.testConnection() }
                assertTrue(result.success)
                assertTrue(observedThreads.isNotEmpty())
                assertTrue(observedThreads.none { it == "android-ui-test" })
            }
        } finally {
            Dispatchers.resetMain()
            uiDispatcher.close()
        }
    }

    @Test fun gigaChatOAuthUnauthorizedIsReportedAsAuthErrorWithSafeDiagnostics() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_client","detail":"must-not-be-logged"}"""))
            val client = GigaChatHttpClientFactory.create(null)
            val auth = GigaChatAuthenticationManager(client, server.url("/oauth").toString(), "GIGACHAT_API_PERS") {
                "Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ="
            }
            val provider = GigaChatProvider(
                config("gigachat", server.url("/").toString().trimEnd('/'), "GigaChat",
                    GigaChatProvider.defaultParameterRanges()),
                client, auth, logs, sanitizer, "test"
            )
            val response = provider.sendRequest(
                LLMRequest("oauth-401", "gigachat", "GigaChat", "Hello", timeoutMs = 5_000)
            )
            assertEquals(ResponseStatus.ERROR, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.AUTH_ERROR, response.errorCode)
            val diagnostic = logs.entries.last().sanitizedExceptionMessage.orEmpty()
            assertTrue(diagnostic.contains("stage=oauth_token"))
            assertTrue(diagnostic.contains("http_status=401"))
            assertTrue(!diagnostic.contains("must-not-be-logged"))
            assertTrue(!diagnostic.contains("test-only-client-credentials"))
        }
    }


    @Test fun gigaChatOAuth400ReportsOnlyWhitelistedScopeReasonAndNormalizesAuthorizationHeader() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"code":7,"message":"scope from db not fully includes consumed scope","detail":"do-not-log-this"}"""))
            val client = GigaChatHttpClientFactory.create(null)
            val auth = GigaChatAuthenticationManager(client, server.url("/oauth").toString(), " gigachat_api_b2b ") {
                "  Basic Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ=  "
            }
            val provider = GigaChatProvider(
                config("gigachat", server.url("/").toString().trimEnd('/'), "GigaChat",
                    GigaChatProvider.defaultParameterRanges()),
                client, auth, logs, sanitizer, "test"
            )
            val response = provider.sendRequest(
                LLMRequest("oauth-400-scope", "gigachat", "GigaChat", "Hello", timeoutMs = 5_000)
            )
            assertEquals(ResponseStatus.ERROR, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.AUTH_ERROR, response.errorCode)
            val request = server.takeRequest()
            assertEquals("Basic Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ=", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("scope=GIGACHAT_API_B2B"))
            val diagnostic = logs.entries.last().sanitizedExceptionMessage.orEmpty()
            assertTrue(diagnostic.contains("oauth_server_code=7"))
            assertTrue(diagnostic.contains("oauth_reason=scope_mismatch"))
            assertTrue(!diagnostic.contains("do-not-log-this"))
            assertTrue(!diagnostic.contains("test-only-authorization-key"))
        }
    }

    @Test fun gigaChatOAuthMalformedSuccessResponseIsNotReportedAsNetworkFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("not-json"))
            val client = GigaChatHttpClientFactory.create(null)
            val auth = GigaChatAuthenticationManager(client, server.url("/oauth").toString(), "GIGACHAT_API_PERS") {
                "Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ="
            }
            val provider = GigaChatProvider(
                config("gigachat", server.url("/").toString().trimEnd('/'), "GigaChat",
                    GigaChatProvider.defaultParameterRanges()),
                client, auth, logs, sanitizer, "test"
            )
            val response = provider.sendRequest(
                LLMRequest("oauth-malformed", "gigachat", "GigaChat", "Hello", timeoutMs = 5_000)
            )
            assertEquals(ResponseStatus.ERROR, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.PROVIDER_UNAVAILABLE, response.errorCode)
            assertTrue(logs.entries.last().sanitizedExceptionMessage.orEmpty().contains("stage=oauth_response"))
        }
    }

    @Test fun yandexGptHttpForbiddenIsReportedAsAuthenticationError() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"permission denied"}"""))
            val provider = YandexGptProvider(
                config("yandexgpt", server.url("/").toString().trimEnd('/'), "yandexgpt/latest",
                    YandexGptProvider.defaultParameterRanges()),
                OkHttpClient(), logs, sanitizer, "test", "folder-test"
            ) { "test-only-yandex-key" }
            val response = provider.sendRequest(
                LLMRequest("yandex-403", "yandexgpt", "yandexgpt/latest", "Hello", timeoutMs = 5_000)
            )
            assertEquals(ResponseStatus.ERROR, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.AUTH_ERROR, response.errorCode)
            assertTrue(logs.entries.last().sanitizedExceptionMessage.orEmpty().contains("HTTP 403"))
        }
    }

    @Test fun yandexGptMissingApiKeyIsReportedAsAuthenticationErrorWithoutNetworkCall() = runBlocking {
        MockWebServer().use { server ->
            val provider = YandexGptProvider(
                config("yandexgpt", server.url("/").toString().trimEnd('/'), "yandexgpt/latest",
                    YandexGptProvider.defaultParameterRanges()),
                OkHttpClient(), logs, sanitizer, "test", "folder-test"
            ) {
                throw com.horchestra.security.ProviderSecrets.SecretNotConfiguredException(
                    com.horchestra.security.ProviderSecrets.YANDEXGPT_API_KEY
                )
            }
            val response = provider.sendRequest(
                LLMRequest("yandex-no-key", "yandexgpt", "yandexgpt/latest", "Hello", timeoutMs = 5_000)
            )
            assertEquals(ResponseStatus.ERROR, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.AUTH_ERROR, response.errorCode)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun deepSeekStreamsIncrementalSseDeltas() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\" world\"}}]}\n\n" +
                    "data: [DONE]\n\n"
                ))
            val provider = DeepSeekProvider(config("deepseek", server.url("/").toString().trimEnd('/'), "deepseek-chat"),
                OkHttpClient(), logs, sanitizer, "test") { "stream-key" }
            val deltas = mutableListOf<String>()
            val response = provider.sendRequestStreaming(
                LLMRequest("stream-1", "deepseek", "deepseek-chat", "Say hello", timeoutMs = 10_000)
            ) { deltas += it }
            assertEquals(ResponseStatus.SUCCESS, response.status)
            assertEquals(listOf("Hello", " world"), deltas)
            assertEquals("Hello world", response.rawText)
            val request = server.takeRequest()
            assertTrue(request.body.readUtf8().contains("\"stream\":true"))
        }
    }



    @Test fun yandexStreamingFallsBackToNonStreamingWhenStreamHasNoText() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse(YANDEX_RESPONSE))
            server.enqueue(jsonResponse(YANDEX_RESPONSE))
            val provider = YandexGptProvider(
                config("yandexgpt", server.url("/").toString().trimEnd('/'), "yandexgpt/latest",
                    YandexGptProvider.defaultParameterRanges()),
                OkHttpClient(), logs, sanitizer, "test", "folder-test"
            ) { "yandex-test-key" }
            val deltas = mutableListOf<String>()
            val response = provider.sendRequestStreaming(
                LLMRequest("yandex-stream-fallback", "yandexgpt", "yandexgpt/latest", "Hello", timeoutMs = 5_000)
            ) { deltas += it }
            assertEquals(ResponseStatus.SUCCESS, response.status)
            assertEquals("OK", response.rawText)
            assertEquals(listOf("OK"), deltas)
            assertEquals(2, server.requestCount)
            assertTrue(server.takeRequest().body.readUtf8().contains("\"stream\":true"))
            assertTrue(!server.takeRequest().body.readUtf8().contains("\"stream\":true"))
        }
    }

    @Test fun streamMapsUnauthorizedHttpResponseToAuthError() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":\"unauthorized\"}"))
            val provider = DeepSeekProvider(config("deepseek", server.url("/").toString().trimEnd('/'), "deepseek-chat"),
                OkHttpClient(), logs, sanitizer, "test") { "bad-key" }
            val response = provider.sendRequestStreaming(
                LLMRequest("stream-401", "deepseek", "deepseek-chat", "Hello", timeoutMs = 5_000)
            ) {}
            assertEquals(ResponseStatus.ERROR, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.AUTH_ERROR, response.errorCode)
        }
    }

    @Test fun cancellingStreamCancelsProviderCoroutine() = runBlocking {
        MockWebServer().use { server ->
            val firstChunk = CompletableDeferred<Unit>()
            val body = "data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{\"content\":\"B\"}}]}\n\n"
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream")
                .setBody(body).throttleBody(1, 20, java.util.concurrent.TimeUnit.MILLISECONDS))
            val provider = DeepSeekProvider(config("deepseek", server.url("/").toString().trimEnd('/'), "deepseek-chat"),
                OkHttpClient(), logs, sanitizer, "test") { "stream-key" }
            val job = async {
                provider.sendRequestStreaming(
                    LLMRequest("stream-cancel", "deepseek", "deepseek-chat", "Hello", timeoutMs = 20_000)
                ) { firstChunk.complete(Unit) }
            }
            firstChunk.await()
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
    }


    @Test fun nativeOpenAiStreamsSseDeltas() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(sseResponse())
            val provider = com.horchestra.providers.openai.OpenAIProvider(
                config("openai", server.url("/").toString().trimEnd('/'), "gpt-test"),
                OkHttpClient(), logs, sanitizer, "test"
            ) { "openai-test-key" }
            val deltas = mutableListOf<String>()
            val response = provider.sendRequestStreaming(
                LLMRequest("openai-stream", "openai", "gpt-test", "Hello", timeoutMs = 5_000)
            ) { deltas += it }
            assertEquals(ResponseStatus.SUCCESS, response.status)
            assertEquals(listOf("A", "B"), deltas)
            assertEquals("AB", response.rawText)
            val request = server.takeRequest()
            assertEquals("/v1/chat/completions", request.path)
            assertEquals("Bearer openai-test-key", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("\"stream\":true"))
        }
    }

    @Test fun openAiCompatibleStreamsSseDeltasWithConfiguredEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(sseResponse())
            val provider = com.horchestra.providers.openaicompatible.OpenAICompatibleProvider(
                config("local-compatible", server.url("/proxy").toString().trimEnd('/'), "local-model"),
                OkHttpClient(), logs, sanitizer, "test", { "compatible-test-key" }
            )
            val deltas = mutableListOf<String>()
            val response = provider.sendRequestStreaming(
                LLMRequest("compatible-stream", "local-compatible", "local-model", "Hello", timeoutMs = 5_000)
            ) { deltas += it }
            assertEquals(ResponseStatus.SUCCESS, response.status)
            assertEquals(listOf("A", "B"), deltas)
            assertEquals("AB", response.rawText)
            val request = server.takeRequest()
            assertEquals("/proxy/v1/chat/completions", request.path)
            assertEquals("Bearer compatible-test-key", request.getHeader("Authorization"))
        }
    }

    @Test fun qwenStreamsSseDeltasOnDashScopeCompatiblePath() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(sseResponse())
            val provider = QwenProvider(
                config("qwen", server.url("/").toString().trimEnd('/'), "qwen-plus"),
                OkHttpClient(), logs, sanitizer, "test"
            ) { "qwen-stream-key" }
            val deltas = mutableListOf<String>()
            val response = provider.sendRequestStreaming(
                LLMRequest("qwen-stream", "qwen", "qwen-plus", "Hello", timeoutMs = 5_000)
            ) { deltas += it }
            assertEquals(ResponseStatus.SUCCESS, response.status)
            assertEquals(listOf("A", "B"), deltas)
            assertEquals("AB", response.rawText)
            assertEquals("/compatible-mode/v1/chat/completions", server.takeRequest().path)
        }
    }

    @Test fun gigaChatStreamsAfterOAuthAuthentication() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(jsonResponse("""{"access_token":"mock-access-token","expires_at":4102444800}"""))
            server.enqueue(sseResponse())
            val client = GigaChatHttpClientFactory.create(null)
            val auth = GigaChatAuthenticationManager(
                client, server.url("/api/v2/oauth").toString(), "GIGACHAT_API_PERS"
            ) { "Y2xpZW50LWlkOmNsaWVudC1zZWNyZXQ=" }
            val provider = GigaChatProvider(
                config("gigachat", server.url("/").toString().trimEnd('/'), "GigaChat",
                    GigaChatProvider.defaultParameterRanges()),
                client, auth, logs, sanitizer, "test"
            )
            val deltas = mutableListOf<String>()
            val response = provider.sendRequestStreaming(
                LLMRequest("giga-stream", "gigachat", "GigaChat", "Hello", timeoutMs = 5_000)
            ) { deltas += it }
            assertEquals(ResponseStatus.SUCCESS, response.status)
            assertEquals(listOf("A", "B"), deltas)
            assertEquals("AB", response.rawText)
            assertEquals("/api/v2/oauth", server.takeRequest().path)
            val chat = server.takeRequest()
            assertEquals("/v1/chat/completions", chat.path)
            assertEquals("Bearer mock-access-token", chat.getHeader("Authorization"))
        }
    }

    @Test fun streamingTimeoutReturnsTimeoutStatusAndCancelsHttpCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\n")
                .throttleBody(1, 200, java.util.concurrent.TimeUnit.MILLISECONDS))
            val provider = DeepSeekProvider(
                config("deepseek", server.url("/").toString().trimEnd('/'), "deepseek-chat"),
                OkHttpClient(), logs, sanitizer, "test"
            ) { "timeout-test-key" }
            val response = provider.sendRequestStreaming(
                LLMRequest("stream-timeout", "deepseek", "deepseek-chat", "Hello", timeoutMs = 100)
            ) {}
            assertEquals(ResponseStatus.TIMEOUT, response.status)
            assertEquals(com.horchestra.domain.ErrorCode.TIMEOUT, response.errorCode)
        }
    }

    private fun sseResponse() = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "text/event-stream")
        .setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"B\"}}]}\n\n" +
            "data: [DONE]\n\n"
        )

    private fun config(
        id: String,
        endpoint: String,
        model: String,
        ranges: SupportedParameterRanges = SupportedParameterRanges(
            temperatureRange = 0.0..2.0, topPRange = 0.0..1.0,
            maxOutputTokensRange = 1..8192, supportsStopSequences = true
        )
    ) = ProviderConfig(id, id, endpoint, AuthType.API_KEY, listOf(model), ConnectionState.UNKNOWN, ranges)

    private fun jsonResponse(body: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private class TestErrorLogManager : ErrorLogManager {
        val entries = mutableListOf<LogEntry>()
        override fun log(entry: LogEntry) { entries += entry }
        override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?) = emptyList<LogEntry>()
        override suspend fun components() = emptyList<String>()
        override suspend fun providers() = emptyList<String>()
        override suspend fun clear() = 0
        override suspend fun export(from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat,
                                    includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?) =
            ExportResult("empty", "1", "test", "1970-01-01T00:00:00Z", ByteArray(0))
    }

    companion object {
        private const val OPENAI_RESPONSE = """{"choices":[{"message":{"content":"OK"}}],"usage":{"prompt_tokens":4,"completion_tokens":1}}"""
        private const val YANDEX_RESPONSE = """{"result":{"alternatives":[{"message":{"text":"OK"}}],"usage":{"inputTextTokens":"4","completionTokens":"1"}}}"""
    }
}
