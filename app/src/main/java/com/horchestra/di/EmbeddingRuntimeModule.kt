package com.horchestra.di

import android.content.Context
import com.horchestra.embedding.api.EmbeddingProvider
import com.horchestra.embedding.local.DefaultLocalModelLoader
import com.horchestra.embedding.local.LocalEmbeddingProvider
import com.horchestra.embedding.local.LocalModelLoader
import com.horchestra.embedding.local.OnnxRuntimeFactory
import com.horchestra.embedding.local.RuntimeFactory
import com.horchestra.embedding.model.DefaultEmbeddingModelManager
import com.horchestra.embedding.model.EmbeddingModelManager
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.CentralLoggingManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object EmbeddingRuntimeModule {
    @Provides @Singleton
    fun provideLocalEmbeddingProvider(logs: ErrorLogManager, appVersion: String, centralLoggingManager: CentralLoggingManager) =
        LocalEmbeddingProvider(initialRuntime = null, errorLogManager = logs, appVersion = appVersion, centralLoggingManager = centralLoggingManager)

    @Provides @Singleton
    fun provideEmbeddingProvider(provider: LocalEmbeddingProvider): EmbeddingProvider = provider

    @Provides @Singleton
    fun provideLocalModelLoader(): LocalModelLoader = DefaultLocalModelLoader(modelFileName = "model.onnx")

    @Provides @Singleton
    fun provideRuntimeFactory(): RuntimeFactory = OnnxRuntimeFactory()

    @Provides @Singleton
    fun provideEmbeddingModelManager(
        @ApplicationContext context: Context,
        loader: LocalModelLoader,
        provider: LocalEmbeddingProvider,
        logs: ErrorLogManager,
        appVersion: String
    ): EmbeddingModelManager = DefaultEmbeddingModelManager(
        loader = loader, provider = provider, errorLogManager = logs, appVersion = appVersion
    )
}