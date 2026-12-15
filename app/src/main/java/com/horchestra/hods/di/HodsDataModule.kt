package com.horchestra.hods.di

import com.horchestra.logging.CentralLoggingManager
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
    fun provideDevelopmentProjectRepository(dao: DevelopmentProjectDao): DevelopmentProjectRepository =
        DefaultDevelopmentProjectRepository(dao)

    @Provides
    @Singleton
    fun provideDevelopmentTaskRepository(dao: DevelopmentTaskDao, centralLoggingManager: CentralLoggingManager): DevelopmentTaskRepository =
        DefaultDevelopmentTaskRepository(dao, centralLoggingManager)
}
