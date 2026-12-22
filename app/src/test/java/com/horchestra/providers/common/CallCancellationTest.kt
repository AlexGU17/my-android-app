package com.horchestra.providers.common

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class CallCancellationTest {
    @Test
    fun timeoutCancelsBlockingOkHttpCall() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setBody("delayed response")
                .setBodyDelay(5, TimeUnit.SECONDS)
        )
        server.start()
        try {
            val call = OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
                .newCall(Request.Builder().url(server.url("/slow")).build())

            val startedAt = System.nanoTime()
            val failure = runCatching {
                withTimeout(200) {
                    call.runCancellable { activeCall ->
                        activeCall.execute().use { it.body?.string().orEmpty() }
                    }
                }
            }.exceptionOrNull()

            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertTrue("Expected timeout cancellation, got $failure", failure is TimeoutCancellationException)
            assertTrue("OkHttp Call should be cancelled", call.isCanceled())
            assertTrue("Cancellation took too long: ${elapsedMs}ms", elapsedMs < 2_000)
        } finally {
            server.shutdown()
        }
    }
}
