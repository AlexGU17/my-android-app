package com.horchestra.di

import android.content.Context
import com.horchestra.BuildConfig
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.ExceptionSanitizer
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ErrorLogWriterScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideAppVersion(@ApplicationContext context: Context): String = try {
        (context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown") + " (" + BuildConfig.BUILD_COMMIT.take(12) + ")"
    } catch (e: Exception) {
        "unknown"
    }

    @Provides
    @Singleton
    fun provideExceptionSanitizer(): ExceptionSanitizer = DefaultExceptionSanitizer()

    /**
     * Долгоживущий scope для [com.horchestra.logging.RoomErrorLogManager]: лог
     * не должен обрываться вместе с экраном/операцией, которая его породила
     * (§39.4: "запись... не должна блокировать критический путь запроса").
     * SupervisorJob — ошибка записи ОДНОЙ записи не должна отменить scope
     * целиком (иначе последующие вызовы log() перестанут работать).
     */
    @Provides
    @Singleton
    @ErrorLogWriterScope
    fun provideErrorLogWriterScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
