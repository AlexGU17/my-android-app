package com.horchestra.hods.di

import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.data.AppDatabase
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.data.repository.HodsExecutionRecorder
import com.horchestra.hods.security.HodsAuthorizationGate
import com.horchestra.hods.data.dao.DevelopmentProjectDao
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import com.horchestra.hods.data.repository.DefaultDevelopmentProjectRepository
import com.horchestra.hods.data.repository.DefaultDevelopmentTaskRepository
import com.horchestra.hods.data.repository.DevelopmentProjectRepository
import com.horchestra.hods.data.repository.DevelopmentTaskRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object HodsDataModule {

    @Provides
    @Singleton
    fun provideHodsActivityLogger(centralLoggingManager: CentralLoggingManager): HodsActivityLogger =
        HodsActivityLogger(centralLoggingManager)

    @Provides
    @Singleton
    fun provideHodsAuditLogger(
        database: AppDatabase,
        centralLoggingManager: CentralLoggingManager,
        sanitizer: ExceptionSanitizer
    ): HodsAuditLogger = HodsAuditLogger(database, centralLoggingManager, sanitizer)

    @Provides
    @Singleton
    fun provideHodsExecutionRecorder(
        database: AppDatabase,
        taskDao: DevelopmentTaskDao,
        activityLogger: HodsActivityLogger
    ): HodsExecutionRecorder = HodsExecutionRecorder(database, taskDao, activityLogger)

    @Provides
    @Singleton
    fun provideHodsAuthorizationGate(auditLogger: HodsAuditLogger): HodsAuthorizationGate =
        HodsAuthorizationGate(auditLogger)

    @Provides
    @Singleton
    fun provideDevelopmentProjectRepository(dao: DevelopmentProjectDao): DevelopmentProjectRepository =
        DefaultDevelopmentProjectRepository(dao)

    @Provides
    @Singleton
    fun provideDevelopmentTaskRepository(dao: DevelopmentTaskDao, centralLoggingManager: CentralLoggingManager): DevelopmentTaskRepository =
        DefaultDevelopmentTaskRepository(dao, centralLoggingManager)
}
