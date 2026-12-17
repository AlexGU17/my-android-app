package com.horchestra.providers

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.data.dao.ModelDao
import com.horchestra.data.dao.ProviderDao
import com.horchestra.security.ProviderSecrets
import com.horchestra.security.SecurityManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ProviderRegistryProcessRestartEntryPoint {
    fun configuredProviderRegistry(): ConfiguredProviderRegistry
    fun providerManager(): ProviderManager
    fun providerDao(): ProviderDao
    fun modelDao(): ModelDao
    fun securityManager(): SecurityManager
}

/**
 * Seeds all built-in provider configurations through the production registry.
 * The workflow then force-stops app.horchestra before invoking the restore test.
 * Only synthetic CI credentials are used; no live provider API is contacted.
 */
@RunWith(AndroidJUnit4::class)
class ProviderRegistryProcessRestartSeedInstrumentedTest {
    @Test
    fun persistAllFiveBuiltInProvidersBeforeForceStop() = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context, ProviderRegistryProcessRestartEntryPoint::class.java
        )
        val registry = entry.configuredProviderRegistry()

        registry.addOpenAi("ci-process-restart-openai-key", listOf("gpt-ci-restart"))
        registry.addDeepSeek("ci-process-restart-deepseek-key", listOf("deepseek-ci-restart"))
        registry.addQwen("ci-process-restart-qwen-key", listOf("qwen-ci-restart"))
        registry.addGigaChat("Y2ktcHJvY2Vzcy1yZXN0YXJ0LWdpZ2FjaGF0", listOf("GigaChat-CI-Restart"))
        registry.addYandexGpt(
            "ci-process-restart-yandex-key", "cifolder12345", listOf("yandexgpt-ci-restart")
        )

        assertEquals(5, entry.providerDao().getAllForRegistry().size)
        assertEquals(5, entry.modelDao().getForProvider("openai").size +
            entry.modelDao().getForProvider("deepseek").size +
            entry.modelDao().getForProvider("qwen").size +
            entry.modelDao().getForProvider("gigachat").size +
            entry.modelDao().getForProvider("yandexgpt").size)
        assertTrue(entry.securityManager().hasSecret(ProviderSecrets.OPENAI_API_KEY))
        assertTrue(entry.securityManager().hasSecret(ProviderSecrets.DEEPSEEK_API_KEY))
        assertTrue(entry.securityManager().hasSecret(ProviderSecrets.QWEN_API_KEY))
        assertTrue(entry.securityManager().hasSecret(ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY))
        assertTrue(entry.securityManager().hasSecret(ProviderSecrets.YANDEXGPT_API_KEY))
    }
}

/**
 * This test is invoked after the workflow force-stops app.horchestra. It verifies
 * Room rows and Android Keystore-backed credentials are readable in the new
 * application process, then rebuilds all five runtime provider adapters.
 */
@RunWith(AndroidJUnit4::class)
class ProviderRegistryProcessRestartRestoreInstrumentedTest {
    @Test
    fun allFiveProvidersAndTheirCredentialsRestoreAfterRealProcessRestart() = runBlocking {
        val previousPid = InstrumentationRegistry.getArguments()
            .getString("previousPid")
            ?.toIntOrNull()
        assertNotNull("Workflow must pass the PID of the process that was force-stopped", previousPid)
        assertTrue(
            "Instrumentation must execute in a new Android process",
            previousPid != android.os.Process.myPid()
        )

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context, ProviderRegistryProcessRestartEntryPoint::class.java
        )
        val result = entry.configuredProviderRegistry().restoreSavedProviders()

        assertEquals(5, result.storedProviders)
        assertEquals(5, result.restored)
        assertEquals(5, result.storedModels)
        assertEquals(0, result.missingCredentials)
        assertEquals(0, result.credentialsUnreadable)
        assertEquals(0, result.invalidEntries)

        val manager = entry.providerManager()
        listOf("openai", "deepseek", "qwen", "gigachat", "yandexgpt").forEach { providerId ->
            assertNotNull("Provider $providerId was not rebuilt after process restart", manager.get(providerId))
            assertTrue(
                "Provider $providerId has no restored models",
                manager.getConfig(providerId)?.supportedModelIds?.isNotEmpty() == true
            )
        }

        assertEquals("ci-process-restart-openai-key",
            entry.securityManager().getSecret(ProviderSecrets.OPENAI_API_KEY))
        assertEquals("ci-process-restart-deepseek-key",
            entry.securityManager().getSecret(ProviderSecrets.DEEPSEEK_API_KEY))
        assertEquals("ci-process-restart-qwen-key",
            entry.securityManager().getSecret(ProviderSecrets.QWEN_API_KEY))
        assertEquals("Y2ktcHJvY2Vzcy1yZXN0YXJ0LWdpZ2FjaGF0",
            entry.securityManager().getSecret(ProviderSecrets.GIGACHAT_AUTHORIZATION_KEY))
        assertEquals("ci-process-restart-yandex-key",
            entry.securityManager().getSecret(ProviderSecrets.YANDEXGPT_API_KEY))
    }
}
