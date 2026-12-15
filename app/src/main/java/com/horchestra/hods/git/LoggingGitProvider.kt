package com.horchestra.hods.git

import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.logging.OperationId
import com.horchestra.hods.security.HodsAuthorizationGate

/**
 * Decorator: every remote Git API operation is emitted to the shared HODS event
 * stream with the operation id carried by GitConnectionConfig.
 */
class LoggingGitProvider(
    private val delegate: GitProvider,
    private val activityLogger: HodsActivityLogger,
    private val authorizationGate: HodsAuthorizationGate
) : GitProvider {
    override val platformType: GitPlatformType get() = delegate.platformType

    override suspend fun testConnection(connection: GitConnectionConfig): GitConnectionTestResult {
        val result = try {
            delegate.testConnection(connection)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            emitSafely(connection, "test_connection", false, "Проверка соединения завершилась исключением")
            throw error
        }
        emitSafely(connection, "test_connection", result.success, "Проверка соединения завершена")
        return result
    }

    override suspend fun listRepositories(connection: GitConnectionConfig): GitOperationResult<List<GitRepository>> =
        logged(connection, "list_repositories", "Получен список репозиториев") { delegate.listRepositories(connection) }

    override suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef): GitOperationResult<GitRepository> =
        logged(connection, "get_repository", "Получены сведения о репозитории") { delegate.getRepository(connection, ref) }

    override suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef): GitOperationResult<List<GitBranch>> =
        logged(connection, "list_branches", "Получен список веток") { delegate.listBranches(connection, repo) }

    override suspend fun getFileContent(
        connection: GitConnectionConfig, repo: GitRepositoryRef, path: String, ref: String
    ): GitOperationResult<GitFileContent> =
        logged(connection, "get_file_content", "Получено содержимое файла из Git") {
            delegate.getFileContent(connection, repo, path, ref)
        }

    override suspend fun createBranch(
        connection: GitConnectionConfig, repo: GitRepositoryRef, newBranchName: String, fromRef: String
    ): GitOperationResult<GitBranch> {
        if (!authorizeWrite(connection, "git.create_branch")) {
            return GitOperationResult.Error("Git write requires explicit user confirmation")
        }
        return logged(connection, "create_branch", "Создание ветки Git") {
            delegate.createBranch(connection, repo, newBranchName, fromRef)
        }
    }

    override suspend fun commitChanges(
        connection: GitConnectionConfig, repo: GitRepositoryRef, branch: String,
        changes: List<FileChange>, commitMessage: String
    ): GitOperationResult<String> {
        if (!authorizeWrite(connection, "git.commit_changes")) {
            return GitOperationResult.Error("Git write requires explicit user confirmation")
        }
        return logged(connection, "commit_changes", "Отправка набора изменений в Git") {
            delegate.commitChanges(connection, repo, branch, changes, commitMessage)
        }
    }

    override suspend fun createPullRequest(
        connection: GitConnectionConfig, repo: GitRepositoryRef, request: CreatePullRequestRequest
    ): GitOperationResult<GitPullRequest> {
        if (!authorizeWrite(connection, "git.create_pull_request")) {
            return GitOperationResult.Error("Git write requires explicit user confirmation")
        }
        return logged(connection, "create_pull_request", "Создание Pull Request") {
            delegate.createPullRequest(connection, repo, request)
        }
    }

    private suspend fun <T> logged(
        connection: GitConnectionConfig,
        action: String,
        summary: String,
        call: suspend () -> GitOperationResult<T>
    ): GitOperationResult<T> {
        val result = try { call() } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            emitSafely(connection, action, false, "Git-операция завершилась исключением")
            throw error
        }
        val success = result is GitOperationResult.Success
        emitSafely(
            connection, action, success,
            when (result) {
                is GitOperationResult.Success -> summary
                is GitOperationResult.Unsupported -> "Операция не поддерживается платформой"
                is GitOperationResult.Error -> "Git-операция завершилась ошибкой"
            }
        )
        return result
    }

    private suspend fun authorizeWrite(connection: GitConnectionConfig, action: String): Boolean {
        val operationId = OperationId.parse(connection.operationId)
        val decision = if (connection.writeAuthorized) {
            HodsAuthorizationGate.Decision.CONFIRMED_BY_USER
        } else {
            HodsAuthorizationGate.Decision.REQUIRES_CONFIRMATION
        }
        authorizationGate.recordDecision(
            operationId = operationId,
            taskId = connection.taskId,
            agentId = null,
            action = action,
            safeParametersSummary = "connection_id=" + connection.connectionId.take(64),
            decision = decision,
            safeReason = if (connection.writeAuthorized) {
                "Пользователь подтвердил конкретную операцию записи Git"
            } else {
                "Операция записи Git заблокирована до подтверждения пользователя"
            }
        )
        return connection.writeAuthorized
    }

    private suspend fun emitSafely(
        connection: GitConnectionConfig,
        action: String,
        success: Boolean,
        summary: String
    ) {
        try {
            activityLogger.git(
                OperationId.parse(connection.operationId), connection.taskId,
                operationId(connection, action), action, success, summary
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A post-commit diagnostic write must never misreport a successful remote Git side effect.
        }
    }

    private fun operationId(connection: GitConnectionConfig, action: String) =
        "${connection.connectionId}:${action}:${System.nanoTime()}"
}
