package com.horchestra.application

import com.horchestra.BoundedTest
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.logging.OperationId
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.ExportResult
import com.horchestra.logging.LogEntry
import com.horchestra.providers.ConnectionResult
import com.horchestra.providers.DefaultModelManager
import com.horchestra.providers.LLMProvider
import com.horchestra.providers.LLMRequest
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ModelInfo
import com.horchestra.providers.ProviderConfig
import com.horchestra.providers.ProviderManager
import com.horchestra.providers.ResponseStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelExecutorLoggingTest : BoundedTest() {
    @Test fun streamingExecutionPreservesOperationCorrelation() = runBlocking {
        val provider = CorrelatedProvider()
        val central = RecordingCentralLoggingManager()
        val operationId = OperationId.create()
        val executor = DefaultParallelExecutor(
            SingleProviderManager(provider), RecordingErrorLogManager(), DefaultExceptionSanitizer(),
            "test", maxConcurrent = 1, centralLoggingManager = central
        )
        val request = request(provider.providerId).copy(requestId = "attempt-1", operationId = operationId.value)
        val ready = mutableListOf<LLMResponse>()

        val result = executor.executeStreaming(listOf(request), onDelta = { _, _ -> }) { ready += it }

        assertEquals("attempt-1", result.single().requestId)
        assertEquals(operationId.value, result.single().operationId)
        assertEquals(operationId.value, ready.single().operationId)
        assertEquals(5, central.events.size)
        assertTrue(central.events.all { it.operationId == operationId })
        assertEquals(
            listOf(
                "performance.provider.queue_wait",
                "provider.stream.started",
                "performance.provider.execution",
                "provider.stream.completed",
                "provider.request.success"
            ),
            central.events.map { it.eventName }
        )
        assertEquals("1", central.events[3].attributes["fragment_count"])
        assertTrue(central.events[0].durationMs!! >= 0L)
        assertTrue(central.events[2].durationMs!! >= 0L)
        assertEquals("1", central.events[0].attributes["active_requests"])
        assertEquals("1", central.events[0].attributes["max_concurrent"])
    }

    @Test fun requestWithoutOperationIdIsRejectedBeforeProviderExecution() = runBlocking {
        val provider = CorrelatedProvider()
        val executor = DefaultParallelExecutor(
            SingleProviderManager(provider), RecordingErrorLogManager(), DefaultExceptionSanitizer(), "test"
        )
        try {
            executor.execute(listOf(request(provider.providerId).copy(operationId = null)))
            throw AssertionError("Expected missing operation_id to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("operation_id"))
        }
    }

    @Test fun missingProviderIsReturnedAsErrorAndLogged() = runBlocking {
        val logs = RecordingErrorLogManager()
        val central = RecordingCentralLoggingManager()
        val executor = DefaultParallelExecutor(
            EmptyProviderManager, logs, DefaultExceptionSanitizer(), "test",
            centralLoggingManager = central
        )

        val result = executor.execute(listOf(request("missing")))

        assertEquals(ResponseStatus.ERROR, result.single().status)
        assertEquals(ErrorCode.PROVIDER_UNAVAILABLE, logs.entries.single().errorCode)
        assertEquals("ParallelExecutor", logs.entries.single().component)
        assertEquals("provider.request.error", central.events.last().eventName)
    }

    @Test fun providerExceptionIsLoggedWithoutExposingRawSecret() = runBlocking {
        val logs = RecordingErrorLogManager()
        val central = RecordingCentralLoggingManager()
        val provider = ThrowingProvider()
        val executor = DefaultParallelExecutor(
            SingleProviderManager(provider), logs, DefaultExceptionSanitizer(), "test",
            centralLoggingManager = central
        )

        val result = executor.execute(listOf(request(provider.providerId)))

        assertEquals(ResponseStatus.ERROR, result.single().status)
        assertEquals(ErrorCode.UNKNOWN_ERROR, logs.entries.single().errorCode)
        assertTrue(logs.entries.single().sanitizedExceptionMessage.orEmpty().contains("***"))
        assertTrue(!logs.entries.single().sanitizedExceptionMessage.orEmpty().contains("sampleCredentialValue01234567890123456789"))
        assertEquals("provider.request.error", central.events.last().eventName)
    }

    private fun request(providerId: String) = LLMRequest(
        requestId = "request-1", providerId = providerId, modelId = "model-1",
        prompt = "test", timeoutMs = 5_000L, operationId = OperationId.create().value
    )
}

private class CorrelatedProvider : LLMProvider {
    override val providerId = "correlated"
    override suspend fun getModels() = emptyList<ModelInfo>()
    override suspend fun sendRequest(request: LLMRequest) =
        LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.SUCCESS, rawText = "ok")
    override suspend fun testConnection() = ConnectionResult(providerId, true)
}

private object EmptyProviderManager : ProviderManager {
    override fun register(provider: LLMProvider, config: ProviderConfig) = Unit
    override fun unregister(providerId: String) = Unit
    override fun get(providerId: String): LLMProvider? = null
    override fun getConfig(providerId: String): ProviderConfig? = null
    override fun listConfigs(): List<ProviderConfig> = emptyList()
    override suspend fun testConnection(providerId: String): ConnectionResult? = null
}

private class SingleProviderManager(private val provider: LLMProvider) : ProviderManager {
    override fun register(provider: LLMProvider, config: ProviderConfig) = Unit
    override fun unregister(providerId: String) = Unit
    override fun get(providerId: String): LLMProvider? = provider.takeIf { it.providerId == providerId }
    override fun getConfig(providerId: String): ProviderConfig? = null
    override fun listConfigs(): List<ProviderConfig> = emptyList()
    override suspend fun testConnection(providerId: String): ConnectionResult? = null
}

private class ThrowingProvider : LLMProvider {
    override val providerId = "throwing"
    override suspend fun getModels(): List<ModelInfo> = emptyList()
    override suspend fun sendRequest(request: LLMRequest): LLMResponse {
        throw IllegalStateException("api_key=sampleCredentialValue01234567890123456789")
    }
    override suspend fun testConnection() = ConnectionResult(providerId, false)
}


private class RecordingCentralLoggingManager : CentralLoggingManager {
    val events = mutableListOf<LogEvent>()
    override suspend fun emit(event: LogEvent) { events += event }
    override suspend fun emitCritical(event: LogEvent) { events += event }
    override suspend fun eventsForOperation(operationId: OperationId) = events.filter { it.operationId == operationId }.map {
        LogEventEntity(
            eventId = it.eventId, operationId = it.operationId.value, timestamp = it.timestamp,
            level = it.level.name, category = it.category.name, component = it.component,
            eventName = it.eventName, message = it.message, status = it.status.name,
            parentEventId = it.parentEventId, parentOperationId = it.parentOperationId?.value, traceId = it.traceId, spanId = it.spanId,
            requestId = it.requestId, conversationId = it.conversationId, projectId = it.projectId,
            taskId = it.taskId, agentId = it.agentId, providerId = it.providerId, modelId = it.modelId,
            buildId = it.buildId, testExecutionId = it.testExecutionId, gitOperationId = it.gitOperationId,
            durationMs = it.durationMs, errorCode = it.errorCode, exceptionClass = it.exceptionClass,
            operationStage = it.operationStage, attributesJson = "{}", schemaVersion = it.schemaVersion
        )
    }
    override suspend fun recentOperations(limit: Int) = emptyList<LogOperationEntity>()
    override suspend fun distinctComponents() = emptyList<String>()
    override suspend fun distinctProviders() = emptyList<String>()
    override suspend fun search(
        from: Long, to: Long, operationId: OperationId?, component: String?,
        category: com.horchestra.logging.LogEventCategory?, level: LogLevel?,
        providerId: String?, limit: Int
    ) = emptyList<LogEventEntity>()
}

private class RecordingErrorLogManager : ErrorLogManager {
    val entries = mutableListOf<LogEntry>()
    override fun log(entry: LogEntry) { entries += entry }
    override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?) = entries.toList()
    override suspend fun components() = entries.map { it.component }.distinct()
    override suspend fun providers() = entries.mapNotNull { it.providerId }.distinct()
    override suspend fun clear(): Int { val size = entries.size; entries.clear(); return size }
    override suspend fun export(from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat, includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?) =
        ExportResult("test", "1", "test", "1970-01-01T00:00:00Z", ByteArray(0))
}
