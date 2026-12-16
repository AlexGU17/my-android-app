package com.horchestra.di

import com.horchestra.data.dao.ErrorLogDao
import com.horchestra.data.dao.LogEventDao
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.RoomCentralLoggingManager
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.RoomErrorLogManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LoggingModule {

    @Provides
    @Singleton
    fun provideCentralLoggingManager(
        logEventDao: LogEventDao,
        exceptionSanitizer: ExceptionSanitizer
    ): CentralLoggingManager = RoomCentralLoggingManager(logEventDao, exceptionSanitizer)

    @Provides
    @Singleton
    fun provideErrorLogManager(
        errorLogDao: ErrorLogDao,
        exceptionSanitizer: ExceptionSanitizer,
        appVersion: String,
        @ErrorLogWriterScope writerScope: CoroutineScope
    ): ErrorLogManager = RoomErrorLogManager(errorLogDao, exceptionSanitizer, appVersion, writerScope)
}
