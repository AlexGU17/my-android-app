package com.horchestra.application

import com.horchestra.BoundedTest
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.DefaultExceptionSanitizer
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
    @Test fun missingProviderIsReturnedAsErrorAndLogged() = runBlocking {
        val logs = RecordingErrorLogManager()
        val executor = DefaultParallelExecutor(EmptyProviderManager, logs, DefaultExceptionSanitizer(), "test")

        val result = executor.execute(listOf(request("missing")))

        assertEquals(ResponseStatus.ERROR, result.single().status)
        assertEquals(ErrorCode.PROVIDER_UNAVAILABLE, logs.entries.single().errorCode)
        assertEquals("ParallelExecutor", logs.entries.single().component)
    }

    @Test fun providerExceptionIsLoggedWithoutExposingRawSecret() = runBlocking {
        val logs = RecordingErrorLogManager()
        val provider = ThrowingProvider()
        val executor = DefaultParallelExecutor(SingleProviderManager(provider), logs, DefaultExceptionSanitizer(), "test")

        val result = executor.execute(listOf(request(provider.providerId)))

        assertEquals(ResponseStatus.ERROR, result.single().status)
        assertEquals(ErrorCode.UNKNOWN_ERROR, logs.entries.single().errorCode)
        assertTrue(logs.entries.single().sanitizedExceptionMessage.orEmpty().contains("***"))
        assertTrue(!logs.entries.single().sanitizedExceptionMessage.orEmpty().contains("sampleCredentialValue01234567890123456789"))
    }

    private fun request(providerId: String) = LLMRequest(
        requestId = "request-1", providerId = providerId, modelId = "model-1",
        prompt = "test", timeoutMs = 5_000L
    )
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
