package com.horchestra.hods.git

import java.util.UUID
import com.horchestra.logging.OperationContext

/**
 * Конфигурация одного подключения (§7.6). credentialSecretId указывает на
 * запись в SecurityManager (см. hods/security/HodsSecrets.kt) — сам токен
 * сюда никогда не попадает, только ссылка (как и DataStore для LLM-провайдеров, §26).
 */
data class GitConnectionConfig(
    val connectionId: String,
    val platformType: GitPlatformType,
    /** Для GitHub — обычно https://api.github.com; для self-hosted GitLab/Gitea — адрес сервера. */
    val serverUrl: String,
    val credentialSecretId: String,
    val operationId: String = UUID.randomUUID().toString(),
    val taskId: String? = null,
    /** Exact mutating action confirmed by the user; confirmation cannot authorize another write. */
    val authorizedWriteAction: String? = null,
    /** Full Core/HODS correlation context for durable authorization and Git audit events. */
    val operationContext: OperationContext? = null,
    /** One-time approval identifier bound to the exact mutating action. */
    val authorizationApprovalId: String? = null
)

/**
 * GitProvider (§7.1): единый интерфейс поверх GitHub/GitLab/Gitea. Разделяет
 * стандартные Git-операции (ветки, коммиты, PR) от специфичных для платформы
 * API — специфика остаётся внутри конкретной реализации, наружу торчит только
 * этот контракт. Принудительный push/удаление веток/переписывание истории
 * (§6.9) сюда намеренно не включены — GitManager (локальный git, Stage 7.2.2,
 * ещё не реализован) и GitProvider (REST, этот файл) — разные уровни:
 * GitProvider работает только через REST API платформы, без локального git.
 */
interface GitProvider {
    val platformType: GitPlatformType

    suspend fun testConnection(connection: GitConnectionConfig): GitConnectionTestResult

    suspend fun listRepositories(connection: GitConnectionConfig): GitOperationResult<List<GitRepository>>

    suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef): GitOperationResult<GitRepository>

    suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef): GitOperationResult<List<GitBranch>>

    /** ref — имя ветки/тега/SHA. */
    suspend fun getFileContent(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        path: String,
        ref: String
    ): GitOperationResult<GitFileContent>

    suspend fun createBranch(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        newBranchName: String,
        fromRef: String
    ): GitOperationResult<GitBranch>

    /**
     * Атомарный (где платформа это поддерживает) коммит нескольких файлов за
     * один вызов. GitHub и GitLab поддерживают это нативно (Git Data API /
     * Commits API с actions); Gitea в этой реализации — последовательность
     * вызовов по одному файлу (НЕ атомарно, см. KDoc GiteaProvider) — честно,
     * а не имитация атомарности (§7.5).
     */
    suspend fun commitChanges(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        branch: String,
        changes: List<FileChange>,
        commitMessage: String
    ): GitOperationResult<String> // sha нового коммита

    suspend fun createPullRequest(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        request: CreatePullRequestRequest
    ): GitOperationResult<GitPullRequest>
}
