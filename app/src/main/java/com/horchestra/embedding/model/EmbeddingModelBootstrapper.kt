package com.horchestra.embedding.model

import android.content.Context
import android.util.Log
import com.horchestra.embedding.local.RuntimeFactory
import com.horchestra.embedding.local.LocalEmbeddingProvider
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EmbeddingModelBootstrapper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: EmbeddingModelManager,
    private val runtimeFactory: RuntimeFactory
) {
    suspend fun restoreLastModel() {
        val preferences = context.getSharedPreferences(EmbeddingModelImportViewModel.PREFS, Context.MODE_PRIVATE)
        val path = preferences.getString(EmbeddingModelImportViewModel.KEY_ACTIVE_PACKAGE, null)
        if (path.isNullOrBlank()) {
            Log.i(TAG, "No saved active model package; startup restore skipped")
            return
        }

        val directory = File(path)
        val expectedParent = File(context.filesDir, "embedding-models").canonicalFile
        val actualDirectory = runCatching { directory.canonicalFile }.getOrElse {
            Log.e(TAG, "Cannot resolve saved model package path", it)
            return
        }
        if (!actualDirectory.isDirectory) {
            Log.e(TAG, "Saved model package directory is missing: $actualDirectory")
            return
        }
        if (actualDirectory.parentFile != expectedParent) {
            Log.e(TAG, "Saved model package is outside the managed model directory: $actualDirectory")
            return
        }

        Log.i(TAG, "Restoring saved embedding model from $actualDirectory")
        when (val result = manager.importLocalModel(actualDirectory, runtimeFactory)) {
            is ImportResult.Success -> Log.i(TAG, "Embedding model restored: ${result.manifest.embeddingModelId}")
            is ImportResult.Rejected -> Log.e(TAG, "Saved embedding model was rejected: ${result.reason}")
        }
    }

    private companion object {
        const val TAG = "EmbeddingModelRestore"
    }
}

/** Stable application-component access for lifecycle instrumentation tests. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface EmbeddingRuntimeEntryPoint {
    fun embeddingModelManager(): EmbeddingModelManager
    fun embeddingModelBootstrapper(): EmbeddingModelBootstrapper
    fun localEmbeddingProvider(): LocalEmbeddingProvider
}
