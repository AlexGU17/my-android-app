package com.horchestra.hods.data.repository

import com.horchestra.hods.data.GitConnectionEntity
import com.horchestra.hods.data.dao.GitConnectionDao
import com.horchestra.hods.git.GitConnectionConfig
import com.horchestra.hods.git.GitConnectionTestResult
import com.horchestra.hods.git.GitPlatformType
import com.horchestra.hods.git.GitProvider
import com.horchestra.hods.security.HodsSecrets
import com.horchestra.security.SecurityManager
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Управление Git-подключениями (§7.6) и единая точка, через которую остальной
 * код HODS получает нужный [GitProvider] по типу платформы — не создавая
 * провайдеров самостоятельно и не зная деталей хранения токена.
 */
interface GitConnectionRepository {
    fun observeConnections(): Flow<List<GitConnectionEntity>>
    suspend fun getConnection(id: String): GitConnectionEntity?

    suspend fun createConnection(
        platformType: GitPlatformType,
        serverUrl: String,
        accountName: String?,
        token: String
    ): GitConnectionEntity

    /** §7.6: "дата последней проверки, статус подключения" — testConnection обновляет connectionStatus. */
    suspend fun testConnection(connectionId: String): GitConnectionTestResult

    suspend fun deleteConnection(connectionId: String)

    fun providerFor(platformType: GitPlatformType): GitProvider

    /** Собирает GitConnectionConfig для вызова GitProvider — не раскрывает сам токен наружу. */
    fun toConfig(connection: GitConnectionEntity): GitConnectionConfig
}

class DefaultGitConnectionRepository(
    private val gitConnectionDao: GitConnectionDao,
    private val securityManager: SecurityManager,
    private val githubProvider: GitProvider,
    private val gitlabProvider: GitProvider,
    private val giteaProvider: GitProvider
) : GitConnectionRepository {

    override fun observeConnections(): Flow<List<GitConnectionEntity>> = gitConnectionDao.observeAll()

    override suspend fun getConnection(id: String): GitConnectionEntity? = gitConnectionDao.getById(id)

    override suspend fun createConnection(
        platformType: GitPlatformType,
        serverUrl: String,
        accountName: String?,
        token: String
    ): GitConnectionEntity {
        val id = UUID.randomUUID().toString()
        // Токен — ТОЛЬКО в SecurityManager (Keystore/AES-GCM), никогда не в Room (§7.6, §12.5).
        securityManager.storeSecret(HodsSecrets.tokenSecretId(id), token)
        val entity = GitConnectionEntity(
            id = id,
            providerType = platformType.name,
            serverUrl = serverUrl,
            accountName = accountName,
            credentialReference = HodsSecrets.tokenSecretId(id),
            permissionsJson = null,
            connectionStatus = "UNVERIFIED"
        )
        gitConnectionDao.upsert(entity)
        return entity
    }

    override suspend fun testConnection(connectionId: String): GitConnectionTestResult {
        val entity = gitConnectionDao.getById(connectionId)
            ?: return GitConnectionTestResult(success = false, message = "Подключение не найдено")
        val provider = providerFor(GitPlatformType.valueOf(entity.providerType))
        val result = provider.testConnection(toConfig(entity))
        gitConnectionDao.updateStatus(connectionId, if (result.success) "CONNECTED" else "ERROR")
        return result
    }

    override suspend fun deleteConnection(connectionId: String) {
        securityManager.deleteSecret(HodsSecrets.tokenSecretId(connectionId))
        gitConnectionDao.delete(connectionId)
    }

    override fun providerFor(platformType: GitPlatformType): GitProvider = when (platformType) {
        GitPlatformType.GITHUB -> githubProvider
        GitPlatformType.GITLAB -> gitlabProvider
        GitPlatformType.GITEA -> giteaProvider
    }

    override fun toConfig(connection: GitConnectionEntity): GitConnectionConfig = GitConnectionConfig(
        connectionId = connection.id,
        platformType = GitPlatformType.valueOf(connection.providerType),
        serverUrl = connection.serverUrl,
        credentialSecretId = connection.credentialReference
    )
}
