package com.horchestra.di

import android.content.Context
import com.horchestra.security.AndroidKeystoreSecurityManager
import com.horchestra.security.AuditedSecurityManager
import com.horchestra.security.SecurityAuditLogger
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.security.SecretStore
import com.horchestra.security.SecurityManager
import com.horchestra.security.SharedPreferencesSecretStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SecurityModule {

    @Provides
    @Singleton
    fun provideSecretStore(@ApplicationContext context: Context): SecretStore =
        SharedPreferencesSecretStore(context)

    @Provides
    @Singleton
    fun provideSecurityManager(
        secretStore: SecretStore,
        centralLoggingManager: CentralLoggingManager
    ): SecurityManager = AuditedSecurityManager(
        delegate = AndroidKeystoreSecurityManager(secretStore),
        auditLogger = SecurityAuditLogger(centralLoggingManager)
    )
}
