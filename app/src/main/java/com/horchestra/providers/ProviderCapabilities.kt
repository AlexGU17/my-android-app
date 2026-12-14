package com.horchestra.providers

/**
 * Declared capabilities of an adapter. A capability is opt-in: absence means
 * unsupported or not yet verified, never "probably supported".
 *
 * Values describe the adapter/model contract, not UI preferences. Model-specific
 * capability metadata can refine these declarations later without changing
 * Orchestrator or ParallelExecutor.
 */
enum class ProviderCapability {
    STREAMING,
    REQUEST_CANCELLATION,
    STRUCTURED_OUTPUT,
    TOOL_CALLING,
    VISION
}

data class ProviderCapabilities(
    val supported: Set<ProviderCapability> = emptySet()
) {
    operator fun contains(capability: ProviderCapability): Boolean =
        capability in supported

    fun supports(capability: ProviderCapability): Boolean =
        capability in supported

    companion object {
        val NONE = ProviderCapabilities()
    }
}

/**
 * Single read-only capability lookup surface for routing and UI.
 * It deliberately depends on ProviderManager, so there is no second provider
 * registry and no duplicated provider lifecycle.
 */
class CapabilityRegistry(
    private val providerManager: ProviderManager
) {
    fun forProvider(providerId: String): ProviderCapabilities =
        providerManager.get(providerId)?.capabilities ?: ProviderCapabilities.NONE

    fun supports(providerId: String, capability: ProviderCapability): Boolean =
        capability in forProvider(providerId)

    fun snapshot(): Map<String, ProviderCapabilities> =
        providerManager.listConfigs().associate { config ->
            config.providerId to forProvider(config.providerId)
        }
}
