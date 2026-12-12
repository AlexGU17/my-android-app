package com.horchestra.embedding

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.domain.LogLevel
import com.horchestra.embedding.local.DefaultLocalModelLoader
import com.horchestra.embedding.local.LocalEmbeddingProvider
import com.horchestra.embedding.local.LocalModelManifest
import com.horchestra.embedding.local.OnnxRuntimeFactory
import com.horchestra.embedding.model.DefaultEmbeddingModelManager
import com.horchestra.embedding.model.EmbeddingModelBootstrapper
import com.horchestra.embedding.model.EmbeddingModelImportViewModel
import com.horchestra.embedding.model.ImportResult
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExportFormat
import com.horchestra.logging.ExportResult
import com.horchestra.logging.LogEntry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealOnnxRuntimeInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val manifest = LocalModelManifest(
        embeddingModelId = "cointegrated/rubert-tiny2",
        modelVersion = "2ce1adc",
        dimensions = 312,
        maxInputTokens = 256,
        sha256 = "bfd096f316c93f71a142cc4e18730768a25a7e6f2e57345dccb12b69cdb401de",
        minApiLevel = 35,
        license = "MIT",
        preparedAtIso8601 = "2026-12-12T05:34:33.127678+00:00"
    )

    private fun copyModelPackage(name: String): File {
        val root = File(context.cacheDir, "onnx-instrumented-tests").apply { mkdirs() }
        val destination = File(root, name).apply { mkdirs() }
        val assetRoot = "rubert-tiny2"
        listOf("model.onnx", "vocab.txt", "manifest.json").forEach { fileName ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("$assetRoot/$fileName").use { input ->
                File(destination, fileName).outputStream().use { output -> input.copyTo(output) }
            }
        }
        return destination
    }

    private fun manager(provider: LocalEmbeddingProvider) = DefaultEmbeddingModelManager(
        loader = DefaultLocalModelLoader(),
        provider = provider,
        errorLogManager = NoOpOnnxTestErrorLogManager(),
        appVersion = "android-instrumented-test"
    )

    @Test
    fun realAndroidOnnxInferenceImportRestoreAndCorruptPackageFallback() = runBlocking {
        assertTrue("Android API 35+ required", android.os.Build.VERSION.SDK_INT >= 35)

        val packageDir = copyModelPackage("valid-package")
        val validation = DefaultLocalModelLoader().validate(packageDir)
        assertTrue("Downloaded package must pass manifest and SHA-256 validation: $validation", validation is com.horchestra.embedding.local.LocalModelValidationResult.Valid)

        val firstProvider = LocalEmbeddingProvider()
        val firstManager = manager(firstProvider)
        val importResult = firstManager.importLocalModel(packageDir, OnnxRuntimeFactory())
        assertTrue("Real ONNX model import failed: $importResult", importResult is ImportResult.Success)

        val first = firstProvider.generateEmbedding("Проверка настоящего инференса RuBERT tiny2 на Android.")
        assertEquals(com.horchestra.domain.SemanticStatus.OK, first.status)
        assertEquals(312, first.dimensions)
        assertNotNull(first.vector)
        assertEquals(312, first.vector!!.size)
        assertTrue(first.vector!!.all { it.isFinite() })
        assertEquals(1.0, kotlin.math.sqrt(first.vector!!.sumOf { it.toDouble() * it.toDouble() }), 1e-4)

        context.getSharedPreferences(EmbeddingModelImportViewModel.PREFS, Context.MODE_PRIVATE)
            .edit().putString(EmbeddingModelImportViewModel.KEY_ACTIVE_PACKAGE, packageDir.absolutePath).commit()

        // Recreate manager/provider/bootstrapper over persisted package and preferences.
        // This verifies durable storage and bootstrap logic, but is NOT an OS-level
        // process restart; that stronger lifecycle check remains a separate acceptance item.
        val restoredProvider = LocalEmbeddingProvider()
        val restoredManager = manager(restoredProvider)
        EmbeddingModelBootstrapper(context, restoredManager, OnnxRuntimeFactory()).restoreLastModel()
        val restoredInfo = restoredManager.currentModelInfo()
        assertNotNull("Saved model package was not restored", restoredInfo)
        assertEquals("cointegrated/rubert-tiny2", restoredInfo!!.embeddingModelId)
        assertEquals(312, restoredInfo.dimensions)
        val restored = restoredProvider.generateEmbedding("Восстановление модели после пересоздания компонентов.")
        assertEquals(com.horchestra.domain.SemanticStatus.OK, restored.status)
        assertEquals(312, restored.vector!!.size)
        assertTrue(restored.vector!!.all { it.isFinite() })

        // A corrupt candidate must be rejected; the already-active real ONNX runtime
        // remains available and continues to produce a 312-dimensional vector.
        val corruptDir = File(context.cacheDir, "onnx-instrumented-tests/corrupt-package").apply { mkdirs() }
        listOf("model.onnx", "vocab.txt", "manifest.json").forEach { name ->
            File(packageDir, name).copyTo(File(corruptDir, name), overwrite = true)
        }
        File(corruptDir, "model.onnx").appendBytes(byteArrayOf(0x01, 0x02, 0x03))
        val rejected = restoredManager.importLocalModel(corruptDir, OnnxRuntimeFactory())
        assertTrue("Corrupted model must be rejected: $rejected", rejected is ImportResult.Rejected)
        val stillWorking = restoredProvider.generateEmbedding("Предыдущая рабочая модель должна сохраниться.")
        assertEquals(com.horchestra.domain.SemanticStatus.OK, stillWorking.status)
        assertEquals(312, stillWorking.vector!!.size)
    }
}

private class NoOpOnnxTestErrorLogManager : ErrorLogManager {
    override fun log(entry: LogEntry) = Unit
    override suspend fun query(from: Long, to: Long, levels: Set<LogLevel>, component: String?, providerId: String?) = emptyList<LogEntry>()
    override suspend fun components() = emptyList<String>()
    override suspend fun providers() = emptyList<String>()
    override suspend fun clear() = 0
    override suspend fun export(from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat, includeDebugAndTechnicalContext: Boolean, component: String?, providerId: String?) =
        ExportResult("onnx-test.json", "1", "test", "2026-12-12T00:00:00Z", ByteArray(0))
}
