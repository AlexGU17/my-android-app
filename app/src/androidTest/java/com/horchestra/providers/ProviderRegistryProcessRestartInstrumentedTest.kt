package com.horchestra.providers

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.security.ProviderSecrets
import com.horchestra.security.KeystoreCipher
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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

        // Settings, selected chat, and active model pointer are deliberately backed up as
        // separate non-secret preference files; seed representative values for backup tests.
        context.getSharedPreferences("orchestration_settings", Context.MODE_PRIVATE).edit()
            .putString("route_profile", "HIGH_QUALITY")
            .putInt("model_timeout_seconds", 75)
            .putBoolean("semantic_enabled", true)
            .putString("chat_selected_provider", "gigachat")
            .putString("chat_selected_model", "GigaChat-CI-Restart")
            .putString("chat_route_mode", "SINGLE_MODEL")
            .commit()
        context.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE).edit()
            .putString("selected_conversation_id", "backup-transfer-chat-ci")
            .commit()
        context.getSharedPreferences("embedding_model_settings", Context.MODE_PRIVATE).edit()
            .putString("active_package_path", context.filesDir.resolve("embedding-models/backup-ci-package").absolutePath)
            .commit()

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
        val settings = context.getSharedPreferences("orchestration_settings", Context.MODE_PRIVATE)
        assertEquals("HIGH_QUALITY", settings.getString("route_profile", null))
        assertEquals(75, settings.getInt("model_timeout_seconds", 0))
        assertTrue(settings.getBoolean("semantic_enabled", false))
        assertEquals("gigachat", settings.getString("chat_selected_provider", null))
        assertEquals("GigaChat-CI-Restart", settings.getString("chat_selected_model", null))
        assertEquals("backup-transfer-chat-ci", context.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE)
            .getString("selected_conversation_id", null))
        assertNotNull(context.getSharedPreferences("embedding_model_settings", Context.MODE_PRIVATE)
            .getString("active_package_path", null))

        assertEquals(5, result.storedProviders)
        assertEquals(5, result.restored)
        assertEquals(5, result.storedModels)

        // Assert exact provider configuration values after the actual process restart.
        val expected = mapOf(
            "openai" to ("https://api.openai.com" to "gpt-ci-restart"),
            "deepseek" to ("https://api.deepseek.com" to "deepseek-ci-restart"),
            "qwen" to ("https://dashscope.aliyuncs.com" to "qwen-ci-restart"),
            "gigachat" to ("https://api.giga.chat" to "GigaChat-CI-Restart"),
            "yandexgpt" to ("https://ai.api.cloud.yandex.net" to "yandexgpt-ci-restart")
        )
        expected.forEach { (id, config) ->
            val entity = entry.providerDao().getById(id)
            assertNotNull("Missing provider row: $id", entity)
            assertEquals("Endpoint mismatch for $id", config.first, entity!!.endpoint)
            assertEquals("Model ID mismatch for $id", config.second,
                entry.modelDao().getForProvider(id).single().modelId)
        }
        val gigaChatMetadata = org.json.JSONObject(entry.providerDao().getById("gigachat")!!.metadataJson)
        assertEquals("GIGACHAT_API_PERS", gigaChatMetadata.getString("scope"))
        val yandexMetadata = org.json.JSONObject(entry.providerDao().getById("yandexgpt")!!.metadataJson)
        assertEquals("cifolder12345", yandexMetadata.getString("folderId"))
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


/** Verifies that a missing Android Keystore alias does not hide or delete provider metadata. */
@RunWith(AndroidJUnit4::class)
class ProviderCredentialRecoveryInstrumentedTest {
    @Test
    fun missingKeystoreKeyKeepsProviderAndAllowsCredentialReplacement() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(context, ProviderRegistryProcessRestartEntryPoint::class.java)
        val registry = entry.configuredProviderRegistry()
        val providerId = "keystore-recovery-ci"
        val secretId = ProviderSecrets.openAiCompatibleSecretId(providerId)

        registry.addOpenAiCompatible(providerId, "Keystore recovery CI", "https://api.example.test/v1", "model-before-loss", "oldSyntheticKey")
        assertNotNull(entry.providerDao().getById(providerId))
        assertTrue(entry.securityManager().hasSecret(secretId))

        entry.providerManager().unregister(providerId)
        KeystoreCipher.deleteKey("horchestra_secret_key_v1")

        val restore = registry.restoreSavedProviders()
        assertEquals(1, restore.storedProviders)
        assertEquals(0, restore.restored)
        assertEquals(1, restore.missingCredentials)
        assertEquals(1, restore.credentialsUnreadable)
        assertNotNull("Provider metadata must remain in Room", entry.providerDao().getById(providerId))
        assertEquals("Ключ недоступен — повторно введите", registry.getSavedProviderSummaries().single { it.providerId == providerId }.status)

        registry.replaceCredential(providerId, "replacementSyntheticKey")
        assertEquals("replacementSyntheticKey", entry.securityManager().getSecret(secretId))
        assertNotNull(entry.providerManager().get(providerId))
        assertEquals(listOf("model-before-loss"), entry.providerManager().getConfig(providerId)?.supportedModelIds)
        assertEquals("https://api.example.test/v1", entry.providerDao().getById(providerId)?.endpoint)
        registry.removeProvider(providerId)
        assertEquals(null, entry.providerDao().getById(providerId))
    }
}
