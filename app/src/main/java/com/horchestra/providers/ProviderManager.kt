package com.horchestra.providers

/**
 * Реестр подключённых провайдеров (§3). Orchestrator/ParallelExecutor зависят
 * только от этого интерфейса и от [LLMProvider] — добавление нового провайдера
 * (например, ещё одного OpenAI-совместимого сервиса) не требует изменения
 * Orchestrator (§4).
 */
interface ProviderManager {
    fun register(provider: LLMProvider, config: ProviderConfig)
    fun unregister(providerId: String)
    fun get(providerId: String): LLMProvider?
    fun getConfig(providerId: String): ProviderConfig?
    fun listConfigs(): List<ProviderConfig>
    suspend fun testConnection(providerId: String): ConnectionResult?
}

class InMemoryProviderManager : ProviderManager {
    private val providers = mutableMapOf<String, LLMProvider>()
    private val configs = mutableMapOf<String, ProviderConfig>()

    @Synchronized
    override fun register(provider: LLMProvider, config: ProviderConfig) {
        providers[config.providerId] = provider
        configs[config.providerId] = config
    }

    @Synchronized
    override fun unregister(providerId: String) {
        providers.remove(providerId)
        configs.remove(providerId)
    }

    @Synchronized
    override fun get(providerId: String): LLMProvider? = providers[providerId]

    @Synchronized
    override fun getConfig(providerId: String): ProviderConfig? = configs[providerId]

    @Synchronized
    override fun listConfigs(): List<ProviderConfig> = configs.values.toList()

    override suspend fun testConnection(providerId: String): ConnectionResult? {
        val provider = synchronized(this) { providers[providerId] }
        return provider?.testConnection()
    }
}

/**
 * ModelManager (§3) — кэш доступных моделей по провайдерам, обновляется через
 * LLMProvider.getModels(). Используется UI (экран выбора моделей, §27) и RouteManager.
 */
interface ModelManager {
    suspend fun refreshModels(providerId: String): List<ModelInfo>
    fun getCachedModels(providerId: String): List<ModelInfo>
    fun getAllCachedModels(): List<ModelInfo>
}

class DefaultModelManager(
    private val providerManager: ProviderManager
) : ModelManager {
    private val cache = mutableMapOf<String, List<ModelInfo>>()

    override suspend fun refreshModels(providerId: String): List<ModelInfo> {
        val provider = providerManager.get(providerId) ?: return emptyList()
        val models = provider.getModels()
        synchronized(this) { cache[providerId] = models }
        return models
    }

    @Synchronized
    override fun getCachedModels(providerId: String): List<ModelInfo> = cache[providerId].orEmpty()

    @Synchronized
    override fun getAllCachedModels(): List<ModelInfo> = cache.values.flatten()
}
