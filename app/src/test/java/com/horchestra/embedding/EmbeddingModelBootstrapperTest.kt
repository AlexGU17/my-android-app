package com.horchestra.embedding

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.horchestra.domain.LogLevel
import com.horchestra.embedding.local.DefaultLocalModelLoader
import com.horchestra.embedding.local.EmbeddingRuntime
import com.horchestra.embedding.local.LocalEmbeddingProvider
import com.horchestra.embedding.local.LocalModelManifest
import com.horchestra.embedding.local.RuntimeFactory
import com.horchestra.embedding.model.DefaultEmbeddingModelManager
import com.horchestra.embedding.model.EmbeddingModelBootstrapper
import com.horchestra.embedding.model.EmbeddingModelImportViewModel
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.ExportResult
import com.horchestra.logging.LogEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = EmbeddingRestoreTestApplication::class)
class EmbeddingModelBootstrapperTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun writePackage(): File {
        val root = File(context.filesDir, "embedding-models").apply { mkdirs() }
        val dir = File(root, "restore-test").apply { mkdirs() }
        File(dir, "model.onnx").writeBytes(byteArrayOf(11, 22, 33, 44))
        File(dir, "vocab.txt").writeText("[PAD]\n[UNK]\n[CLS]\n[SEP]\nтест\n")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(File(dir, "model.onnx").readBytes())
            .joinToString("") { "%02x".format(it) }
        File(dir, "manifest.json").writeText(
            """{"embeddingModelId":"cointegrated/rubert-tiny2","modelVersion":"2ce1adc","dimensions":312,"maxInputTokens":256,"sha256":"$digest","minApiLevel":35,"license":"MIT"}"""
        )
        return dir
    }

    private fun manager(provider: LocalEmbeddingProvider) = DefaultEmbeddingModelManager(
        loader = DefaultLocalModelLoader(),
        provider = provider,
        errorLogManager = NoOpEmbeddingErrorLogManager(),
        appVersion = "test"
    )

    private fun runtimeFactory(counter: AtomicInteger): RuntimeFactory = RuntimeFactory { _, manifest ->
        counter.incrementAndGet()
        object : EmbeddingRuntime {
            override suspend fun embed(text: String) = FloatArray(manifest.dimensions) { index -> (index + 1) / 1000f }
            override fun dimensions() = manifest.dimensions
            override fun modelId() = manifest.embeddingModelId
            override fun modelVersion() = manifest.modelVersion
            override fun maxInputTokens() = manifest.maxInputTokens
            override suspend fun warmUp() { embed("warm up") }
            override fun cancel() = Unit
            override fun release() = Unit
        }
    }

    @Test
    fun `saved active package is restored by a fresh manager after process recreation`() = runBlocking {
        val packageDir = writePackage()
        context.getSharedPreferences(EmbeddingModelImportViewModel.PREFS, Context.MODE_PRIVATE)
            .edit().putString(EmbeddingModelImportViewModel.KEY_ACTIVE_PACKAGE, packageDir.absolutePath).commit()

        val creates = AtomicInteger()
        val firstProcessProvider = LocalEmbeddingProvider()
        EmbeddingModelBootstrapper(context, manager(firstProcessProvider), runtimeFactory(creates)).restoreLastModel()
        assertNotNull(firstProcessProvider.getModelInfo())
        assertEquals(1, creates.get())

        // New provider + manager + bootstrapper simulate a new application process.
        val secondProcessProvider = LocalEmbeddingProvider()
        EmbeddingModelBootstrapper(context, manager(secondProcessProvider), runtimeFactory(creates)).restoreLastModel()
        val restored = secondProcessProvider.getModelInfo()
        assertNotNull(restored)
        assertEquals("cointegrated/rubert-tiny2", restored.embeddingModelId)
        assertEquals(312, restored.dimensions)
        assertEquals(2, creates.get())
    }

    @Test
    fun `corrupted saved package is rejected without replacing an active runtime`() = runBlocking {
        val packageDir = writePackage()
        val creates = AtomicInteger()
        val provider = LocalEmbeddingProvider()
        val modelManager = manager(provider)
        val factory = runtimeFactory(creates)
        assertNotNull(modelManager.importLocalModel(packageDir, factory))
        assertNotNull(provider.getModelInfo())

        File(packageDir, "model.onnx").writeBytes(byteArrayOf(99, 98, 97))
        context.getSharedPreferences(EmbeddingModelImportViewModel.PREFS, Context.MODE_PRIVATE)
            .edit().putString(EmbeddingModelImportViewModel.KEY_ACTIVE_PACKAGE, packageDir.absolutePath).commit()

        EmbeddingModelBootstrapper(context, modelManager, factory).restoreLastModel()
        val stillActive = provider.getModelInfo()
        assertNotNull(stillActive)
        assertEquals("cointegrated/rubert-tiny2", stillActive.embeddingModelId)
        assertEquals(1, creates.get())
    }
}

class EmbeddingRestoreTestApplication : Application()

private class NoOpEmbeddingErrorLogManager : ErrorLogManager {
    override fun log(entry: LogEntry) = Unit
    override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?) = emptyList<LogEntry>()
    override suspend fun components() = emptyList<String>()
    override suspend fun providers() = emptyList<String>()
    override suspend fun clear() = 0
    override suspend fun export(from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat, includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?) =
        ExportResult("test.json", "1", "test", "2026-01-01T00:00:00Z", ByteArray(0))
}
