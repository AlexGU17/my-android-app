package com.horchestra.providers

import com.horchestra.data.dao.ModelDao
import com.horchestra.data.dao.ProviderDao
import com.horchestra.security.SecurityManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Internal Hilt bridge used by the process-restart instrumentation checks.
 * It must live in the main source set so the generated application component
 * includes the entry point when the test APK requests it.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ProviderRegistryProcessRestartEntryPoint {
    fun configuredProviderRegistry(): ConfiguredProviderRegistry
    fun providerManager(): ProviderManager
    fun providerDao(): ProviderDao
    fun modelDao(): ModelDao
    fun securityManager(): SecurityManager
}
