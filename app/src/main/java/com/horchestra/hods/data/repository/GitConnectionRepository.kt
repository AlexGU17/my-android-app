package com.horchestra.hods.data.repository

import com.horchestra.hods.data.GitConnectionEntity
import com.horchestra.hods.data.dao.GitConnectionDao
import com.horchestra.hods.git.GitConnectionConfig
import com.horchestra.hods.git.GitConnectionTestResult
import com.horchestra.hods.git.GitPlatformType
import com.horchestra.hods.git.GitProvider
import com.horchestra.hods.security.HodsSecrets
import com.horchestra.security.SecurityManager
import com.horchestra.hods.security.HodsAuthorizationGate
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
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
    fun toConfig(
        connection: GitConnectionEntity,
        operationId: String = OperationId.create().value,
        taskId: String? = null,
        authorizedWriteAction: String? = null,
        operationContext: OperationContext? = null,
        authorizationApprovalId: String? = null
    ): GitConnectionConfig
    fun toConfig(
        connection: GitConnectionEntity,
        context: OperationContext,
        authorizedWriteAction: String? = null,
        authorizationApprovalId: String? = null
    ): GitConnectionConfig = toConfig(
        connection, context.operationId.value, context.taskId, authorizedWriteAction,
        context, authorizationApprovalId
    )
}

class DefaultGitConnectionRepository(
    private val gitConnectionDao: GitConnectionDao,
    private val securityManager: SecurityManager,
    private val githubProvider: GitProvider,
    private val gitlabProvider: GitProvider,
    private val giteaProvider: GitProvider,
    private val authorizationGate: HodsAuthorizationGate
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
        val operationId = OperationId.create()
        authorizationGate.recordDecision(
            operationId, null, null, "hods.git_connection.create",
            "platform=${platformType.name}; server=${serverUrl.take(96)}",
            HodsAuthorizationGate.Decision.CONFIRMED_BY_USER,
            "Пользователь подтвердил создание Git-подключения"
        )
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
        val operationId = OperationId.create()
        authorizationGate.recordDecision(
            operationId, null, null, "hods.git_connection.test", "connection_id=${connectionId.take(64)}",
            HodsAuthorizationGate.Decision.ALLOWED, "Проверка соединения инициирована пользователем"
        )
        val result = provider.testConnection(toConfig(entity, operationId.value))
        gitConnectionDao.updateStatus(connectionId, if (result.success) "CONNECTED" else "ERROR")
        return result
    }

    override suspend fun deleteConnection(connectionId: String) {
        val operationId = OperationId.create()
        authorizationGate.recordDecision(
            operationId, null, null, "hods.git_connection.delete", "connection_id=${connectionId.take(64)}",
            HodsAuthorizationGate.Decision.CONFIRMED_BY_USER,
            "Пользователь подтвердил удаление Git-подключения"
        )
        securityManager.deleteSecret(HodsSecrets.tokenSecretId(connectionId))
        gitConnectionDao.delete(connectionId)
    }

    override fun providerFor(platformType: GitPlatformType): GitProvider = when (platformType) {
        GitPlatformType.GITHUB -> githubProvider
        GitPlatformType.GITLAB -> gitlabProvider
        GitPlatformType.GITEA -> giteaProvider
    }

    override fun toConfig(
        connection: GitConnectionEntity,
        operationId: String,
        taskId: String?,
        authorizedWriteAction: String?,
        operationContext: OperationContext?,
        authorizationApprovalId: String?
    ): GitConnectionConfig = GitConnectionConfig(
        connectionId = connection.id,
        platformType = GitPlatformType.valueOf(connection.providerType),
        serverUrl = connection.serverUrl,
        credentialSecretId = connection.credentialReference,
        operationId = operationId,
        taskId = taskId,
        authorizedWriteAction = authorizedWriteAction,
        operationContext = operationContext,
        authorizationApprovalId = authorizationApprovalId
    )
}
