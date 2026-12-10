package com.horchestra.di

import com.horchestra.providers.DefaultModelManager
import com.horchestra.providers.InMemoryProviderManager
import com.horchestra.providers.ModelManager
import com.horchestra.providers.ProviderManager
import com.horchestra.providers.common.BaseHttpLLMProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

/**
 * Намеренно НЕ регистрирует здесь ни одного конкретного LLMProvider (OpenAI/
 * DeepSeek/Qwen/GigaChat/YandexGPT) — они добавляются пользователем через экран
 * "Управление провайдерами" (§27) во время работы приложения, а не на старте.
 * ProviderManager здесь — просто пустой реестр, в который use-case'ы экрана
 * настроек кладут конкретные LLMProvider по мере их подключения пользователем.
 *
 * GigaChat (OAuth2 + доп. корневой сертификат, см. GigaChatHttpClientFactory) —
 * отдельный случай: его OkHttpClient собирается там же, в use-case подключения
 * GigaChat, а не здесь, т.к. требует доп. сертификат как ресурс (см. KDoc
 * GigaChatHttpClientFactory).
 */
@Module
@InstallIn(SingletonComponent::class)
object ProviderModule {

    @Provides
    @Singleton
    fun provideDefaultHttpClient(): OkHttpClient = BaseHttpLLMProvider.defaultHttpClient()

    @Provides
    @Singleton
    fun provideProviderManager(): ProviderManager = InMemoryProviderManager()

    @Provides
    @Singleton
    fun provideModelManager(providerManager: ProviderManager): ModelManager = DefaultModelManager(providerManager)
}
