package com.horchestra.embedding

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.domain.LogLevel
import com.horchestra.embedding.local.DefaultLocalModelLoader
import com.horchestra.embedding.local.LocalEmbeddingProvider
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dagger.hilt.android.EntryPointAccessors
import com.horchestra.embedding.model.EmbeddingModelManager
import com.horchestra.embedding.model.EmbeddingRuntimeEntryPoint

@RunWith(AndroidJUnit4::class)
class RealOnnxRuntimeInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun copyModelPackage(name: String): File {
        val root = File(context.filesDir, "embedding-models").apply { mkdirs() }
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


/**
 * Executed in a second instrumentation invocation after the workflow force-stops
 * app.horchestra. The app process is therefore recreated and HOrchestraApplication
 * must restore the persisted ONNX model during Application.onCreate().
 */
@RunWith(AndroidJUnit4::class)
class ProcessRestartRestoreInstrumentedTest {
    @Test
    fun modelIsRestoredByApplicationAfterRealProcessRestart() = runBlocking {
        val previousPid = InstrumentationRegistry.getArguments()
            .getString("previousPid")
            ?.toIntOrNull()
        assertNotNull("Workflow must pass the PID of the process that was force-stopped", previousPid)
        assertTrue(
            "Instrumentation must execute in a new Android process",
            previousPid != android.os.Process.myPid()
        )

        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(
            appContext,
            EmbeddingRuntimeEntryPoint::class.java
        )
        val manager = entryPoint.embeddingModelManager()
        val provider = entryPoint.localEmbeddingProvider()

        var modelInfo = manager.currentModelInfo()
        for (attempt in 0 until 60) {
            if (modelInfo != null) break
            delay(500)
            modelInfo = manager.currentModelInfo()
        }
        assertNotNull("Application did not restore the model after process restart", modelInfo)
        assertEquals("cointegrated/rubert-tiny2", modelInfo!!.embeddingModelId)
        assertEquals(312, modelInfo!!.dimensions)

        // The restored preference file may point to a package path that was not
        // transferred with app-private files. Do not silently report the model as usable.
        val activePackagePath = appContext.getSharedPreferences(
            EmbeddingModelImportViewModel.PREFS, Context.MODE_PRIVATE
        ).getString(EmbeddingModelImportViewModel.KEY_ACTIVE_PACKAGE, null)
        assertNotNull("Active model package path was not persisted", activePackagePath)
        val activePackage = File(activePackagePath!!)
        assertTrue("Restored package is incomplete or missing", activePackage.isDirectory)
        listOf("manifest.json", "model.onnx", "vocab.txt").forEach { name ->
            val file = File(activePackage, name)
            assertTrue("Restored package is missing $name", file.isFile && file.length() > 0L)
        }
        val validated = com.horchestra.embedding.local.DefaultLocalModelLoader().validate(activePackage)
        assertTrue("Restored ONNX package failed manifest/hash validation: $validated",
            validated is com.horchestra.embedding.local.LocalModelValidationResult.Valid)

        val result = provider.generateEmbedding("Проверка восстановления после настоящего перезапуска процесса Android.")
        assertEquals(com.horchestra.domain.SemanticStatus.OK, result.status)
        assertEquals(312, result.vector!!.size)
        assertTrue(result.vector!!.all { it.isFinite() })
    }
}
