package com.horchestra.application

import com.horchestra.BoundedTest
import com.horchestra.domain.LogLevel
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.ExportResult
import com.horchestra.logging.LogEntry
import com.horchestra.providers.ConnectionResult
import com.horchestra.providers.LLMProvider
import com.horchestra.providers.LLMRequest
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ModelInfo
import com.horchestra.providers.ProviderConfig
import com.horchestra.providers.ProviderManager
import com.horchestra.providers.ResponseStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelExecutorStreamingLifecycleTest : BoundedTest() {
    @Test fun successfulStreamEmitsOrderedDeltasAndOneTerminalResponse() = runBlocking {
        val provider = ScriptedStreamingProvider()
        val executor = executor(provider)
        val deltas = mutableListOf<String>()
        val terminal = mutableListOf<LLMResponse>()

        val result = executor.executeStreaming(listOf(request(provider.providerId)), { _, delta ->
            deltas += delta
        }) { terminal += it }

        assertEquals(listOf("A", "B"), deltas)
        assertEquals(1, terminal.size)
        assertEquals(ResponseStatus.SUCCESS, terminal.single().status)
        assertEquals("AB", result.single().rawText)
    }

    @Test fun providerFailureBecomesOneErrorTerminalAndDoesNotEscape() = runBlocking {
        val provider = ScriptedStreamingProvider(fail = true)
        val executor = executor(provider)
        val terminal = mutableListOf<LLMResponse>()

        val result = executor.executeStreaming(listOf(request(provider.providerId)), { _, _ -> }) {
            terminal += it
        }

        assertEquals(1, terminal.size)
        assertEquals(ResponseStatus.ERROR, terminal.single().status)
        assertEquals(ResponseStatus.ERROR, result.single().status)
    }

    @Test fun externalCancellationProducesCancellationTerminalForPendingRequest() = runBlocking {
        val provider = ScriptedStreamingProvider(blockAfterFirstDelta = true)
        val executor = executor(provider)
        val firstDelta = CompletableDeferred<Unit>()
        val terminal = mutableListOf<LLMResponse>()
        val job = async {
            executor.executeStreaming(listOf(request(provider.providerId)), { _, _ ->
                firstDelta.complete(Unit)
            }) { terminal += it }
        }

        firstDelta.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, terminal.size)
        assertEquals(ResponseStatus.CANCELLED, terminal.single().status)
    }


    @Test fun partialProviderFailureKeepsSuccessfulResponseAndInputOrdering() = runBlocking {
        val provider = PartialFailureStreamingProvider()
        val executor = executor(provider)
        val ready = mutableListOf<String>()
        val requests = listOf(
            request(provider.providerId).copy(requestId = "attempt-first", modelId = "slow-success"),
            request(provider.providerId).copy(requestId = "attempt-second", modelId = "fast-failure")
        )

        val responses = executor.executeStreaming(requests, { _, _ -> }) { ready += it.requestId }

        assertEquals(listOf("attempt-first", "attempt-second"), responses.map { it.requestId })
        assertEquals(listOf(ResponseStatus.SUCCESS, ResponseStatus.ERROR), responses.map { it.status })
        assertEquals(listOf("attempt-second", "attempt-first"), ready)
        assertTrue(responses.all { it.operationId == "11111111-1111-4111-8111-111111111111" })
    }

    private fun executor(provider: LLMProvider) = DefaultParallelExecutor(
        TestProviderManager(provider), NoopLogManager, DefaultExceptionSanitizer(), "test"
    )

    private fun request(providerId: String) = LLMRequest(
        requestId = "attempt-1", providerId = providerId, modelId = "model",
        prompt = "test", timeoutMs = 5_000, operationId = "11111111-1111-4111-8111-111111111111"
    )
}

private class ScriptedStreamingProvider(
    private val fail: Boolean = false,
    private val blockAfterFirstDelta: Boolean = false
) : LLMProvider {
    override val providerId = "scripted-stream"

    override suspend fun getModels() = listOf(ModelInfo(providerId, "model", "Model"))
    override suspend fun sendRequest(request: LLMRequest) =
        LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.SUCCESS, rawText = "fallback")

    override suspend fun sendRequestStreaming(
        request: LLMRequest,
        onDelta: suspend (String) -> Unit
    ): LLMResponse {
        onDelta("A")
        if (blockAfterFirstDelta) kotlinx.coroutines.awaitCancellation()
        if (fail) error("deterministic provider failure")
        onDelta("B")
        return LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.SUCCESS, rawText = "AB")
    }

    override suspend fun testConnection() = ConnectionResult(providerId, true)
}

private class TestProviderManager(private val provider: LLMProvider) : ProviderManager {
    override fun register(provider: LLMProvider, config: ProviderConfig) = Unit
    override fun unregister(providerId: String) = Unit
    override fun get(providerId: String): LLMProvider? = provider.takeIf { it.providerId == providerId }
    override fun getConfig(providerId: String): ProviderConfig? = null
    override fun listConfigs(): List<ProviderConfig> = emptyList()
    override suspend fun testConnection(providerId: String): ConnectionResult? = null
}

private object NoopLogManager : ErrorLogManager {
    override fun log(entry: LogEntry) = Unit
    override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?) = emptyList<LogEntry>()
    override suspend fun components() = emptyList<String>()
    override suspend fun providers() = emptyList<String>()
    override suspend fun clear() = 0
    override suspend fun export(from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat, includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?) =
        ExportResult("test", "1", "test", "1970-01-01T00:00:00Z", ByteArray(0))
}

private class PartialFailureStreamingProvider : LLMProvider {
    override val providerId = "partial-failure-stream"
    override suspend fun getModels() = listOf(ModelInfo(providerId, "slow-success", "Slow"), ModelInfo(providerId, "fast-failure", "Fast"))
    override suspend fun sendRequest(request: LLMRequest) =
        LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.SUCCESS, rawText = "fallback")
    override suspend fun sendRequestStreaming(request: LLMRequest, onDelta: suspend (String) -> Unit): LLMResponse {
        if (request.modelId == "slow-success") {
            kotlinx.coroutines.delay(50)
            onDelta("kept")
            return LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.SUCCESS, rawText = "kept")
        }
        error("isolated provider failure")
    }
    override suspend fun testConnection() = ConnectionResult(providerId, true)
}
