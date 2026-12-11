package com.horchestra.providers

import com.horchestra.domain.ErrorCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityRegistryTest {

    @Test fun legacyAdapterDefaultsToNoAdvertisedCapabilities() {
        val manager = InMemoryProviderManager()
        manager.register(LegacyProvider(), config("legacy"))

        val registry = CapabilityRegistry(manager)

        assertFalse(registry.supports("legacy", ProviderCapability.STREAMING))
        assertTrue(registry.forProvider("legacy") == ProviderCapabilities.NONE)
    }

    @Test fun registryExposesOnlyExplicitlyDeclaredCapabilities() {
        val manager = InMemoryProviderManager()
        manager.register(
            DeclaredProvider(),
            config("declared")
        )

        val registry = CapabilityRegistry(manager)

        assertTrue(registry.supports("declared", ProviderCapability.STREAMING))
        assertFalse(registry.supports("declared", ProviderCapability.TOOL_CALLING))
        assertTrue(registry.snapshot().containsKey("declared"))
    }

    @Test fun unknownProviderHasNoCapabilities() {
        val registry = CapabilityRegistry(InMemoryProviderManager())
        assertFalse(registry.supports("missing", ProviderCapability.STREAMING))
    }

    private fun config(id: String) = ProviderConfig(
        providerId = id,
        displayName = id,
        endpoint = "https://example.test",
        authType = AuthType.NONE,
        supportedModelIds = listOf("model"),
        connectionState = ConnectionState.UNKNOWN,
        supportedParameterRanges = SupportedParameterRanges()
    )

    private open class LegacyProvider : LLMProvider {
        override val providerId = "legacy"
        override suspend fun getModels() = listOf(ModelInfo(providerId, "model", "Model"))
        override suspend fun sendRequest(request: LLMRequest) =
            LLMResponse(request.requestId, providerId, request.modelId, ResponseStatus.SUCCESS, rawText = "ok")
        override suspend fun testConnection() = ConnectionResult(providerId, true)
    }

    private class DeclaredProvider : LegacyProvider() {
        override val providerId = "declared"
        override val capabilities = ProviderCapabilities(
            setOf(ProviderCapability.STREAMING, ProviderCapability.REQUEST_CANCELLATION)
        )
    }
}
