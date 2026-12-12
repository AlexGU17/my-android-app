package com.horchestra.embedding.model

import android.content.Context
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
        val path = context.getSharedPreferences(EmbeddingModelImportViewModel.PREFS, Context.MODE_PRIVATE)
            .getString(EmbeddingModelImportViewModel.KEY_ACTIVE_PACKAGE, null) ?: return
        val directory = File(path)
        if (!directory.isDirectory || directory.canonicalFile.parentFile != File(context.filesDir, "embedding-models").canonicalFile) return
        manager.importLocalModel(directory, runtimeFactory)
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
