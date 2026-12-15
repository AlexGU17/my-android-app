package com.horchestra.hods.di

import com.horchestra.hods.data.dao.GitConnectionDao
import com.horchestra.hods.data.repository.DefaultGitConnectionRepository
import com.horchestra.hods.data.repository.GitConnectionRepository
import com.horchestra.hods.git.GitProvider
import com.horchestra.hods.git.gitea.GiteaProvider
import com.horchestra.hods.git.github.GitHubProvider
import com.horchestra.hods.git.gitlab.GitLabProvider
import com.horchestra.logging.ErrorLogManager
import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.security.HodsAuthorizationGate
import com.horchestra.hods.security.HodsWriteAuthorizer
import com.horchestra.hods.git.LoggingGitProvider
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.security.SecurityManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class GitHub

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class GitLab

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class Gitea

/**
 * Три реализации [GitProvider] (§7.1) различаются квалификаторами, а не
 * отдельными типами — у всех трёх одинаковая сигнатура конструктора, поэтому
 * без квалификатора Hilt не смог бы понять, какую собирать для каждого места
 * использования (все три валидны как "GitProvider").
 */
@Module
@InstallIn(SingletonComponent::class)
object HodsGitModule {

    @Provides
    @Singleton
    @GitHub
    fun provideGitHubProvider(
        httpClient: OkHttpClient,
        securityManager: SecurityManager,
        errorLogManager: ErrorLogManager,
        exceptionSanitizer: ExceptionSanitizer,
        appVersion: String,
        activityLogger: HodsActivityLogger,
        authorizationGate: HodsAuthorizationGate
    ): GitProvider = LoggingGitProvider(GitHubProvider(httpClient, securityManager, errorLogManager, exceptionSanitizer, appVersion), activityLogger, authorizationGate)

    @Provides
    @Singleton
    @GitLab
    fun provideGitLabProvider(
        httpClient: OkHttpClient,
        securityManager: SecurityManager,
        errorLogManager: ErrorLogManager,
        exceptionSanitizer: ExceptionSanitizer,
        appVersion: String,
        activityLogger: HodsActivityLogger,
        authorizationGate: HodsAuthorizationGate
    ): GitProvider = LoggingGitProvider(GitLabProvider(httpClient, securityManager, errorLogManager, exceptionSanitizer, appVersion), activityLogger, authorizationGate)

    @Provides
    @Singleton
    @Gitea
    fun provideGiteaProvider(
        httpClient: OkHttpClient,
        securityManager: SecurityManager,
        errorLogManager: ErrorLogManager,
        exceptionSanitizer: ExceptionSanitizer,
        appVersion: String,
        activityLogger: HodsActivityLogger,
        authorizationGate: HodsAuthorizationGate
    ): GitProvider = LoggingGitProvider(GiteaProvider(httpClient, securityManager, errorLogManager, exceptionSanitizer, appVersion), activityLogger, authorizationGate)

    @Provides
    @Singleton
    fun provideGitConnectionRepository(
        gitConnectionDao: GitConnectionDao,
        securityManager: SecurityManager,
        @GitHub githubProvider: GitProvider,
        @GitLab gitlabProvider: GitProvider,
        @Gitea giteaProvider: GitProvider,
        authorizationGate: HodsAuthorizationGate
    ): GitConnectionRepository = DefaultGitConnectionRepository(
        gitConnectionDao, securityManager, githubProvider, gitlabProvider, giteaProvider,
        authorizationGate
    )
}
