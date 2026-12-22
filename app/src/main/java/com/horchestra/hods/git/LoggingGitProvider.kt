package com.horchestra.hods.git

import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.security.HodsWriteAuthorizer
import com.horchestra.logging.OperationId

/**
 * Decorator: every remote Git API operation is emitted to the shared HODS event
 * stream. Mutating operations require a durable authorization decision before
 * the delegate is invoked.
 */
class LoggingGitProvider(
    private val delegate: GitProvider,
    private val activityLogger: HodsActivityLogger,
    private val writeAuthorizer: HodsWriteAuthorizer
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
        logged(connection, "list_repositories", "Получен список репозиториев") {
            delegate.listRepositories(connection)
        }

    override suspend fun getRepository(
        connection: GitConnectionConfig,
        ref: GitRepositoryRef
    ): GitOperationResult<GitRepository> =
        logged(connection, "get_repository", "Получены сведения о репозитории") {
            delegate.getRepository(connection, ref)
        }

    override suspend fun listBranches(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef
    ): GitOperationResult<List<GitBranch>> =
        logged(connection, "list_branches", "Получен список веток") {
            delegate.listBranches(connection, repo)
        }

    override suspend fun getFileContent(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        path: String,
        ref: String
    ): GitOperationResult<GitFileContent> =
        logged(connection, "get_file_content", "Получено содержимое файла из Git") {
            delegate.getFileContent(connection, repo, path, ref)
        }

    override suspend fun createBranch(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        newBranchName: String,
        fromRef: String
    ): GitOperationResult<GitBranch> {
        if (!authorizeWrite(connection, "git.create_branch")) {
            emitSafely(connection, "create_branch", false, "Операция заблокирована до подтверждения пользователя")
            return GitOperationResult.Error("HODS authorization required")
        }
        return logged(connection, "create_branch", "Создание ветки Git") {
            delegate.createBranch(connection, repo, newBranchName, fromRef)
        }
    }

    override suspend fun commitChanges(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        branch: String,
        changes: List<FileChange>,
        commitMessage: String
    ): GitOperationResult<String> {
        if (!authorizeWrite(connection, "git.commit_changes")) {
            emitSafely(connection, "commit_changes", false, "Операция заблокирована до подтверждения пользователя")
            return GitOperationResult.Error("HODS authorization required")
        }
        return logged(connection, "commit_changes", "Отправка набора изменений в Git") {
            delegate.commitChanges(connection, repo, branch, changes, commitMessage)
        }
    }

    override suspend fun createPullRequest(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        request: CreatePullRequestRequest
    ): GitOperationResult<GitPullRequest> {
        if (!authorizeWrite(connection, "git.create_pull_request")) {
            emitSafely(connection, "create_pull_request", false, "Операция заблокирована до подтверждения пользователя")
            return GitOperationResult.Error("HODS authorization required")
        }
        return logged(connection, "create_pull_request", "Создание Pull Request") {
            delegate.createPullRequest(connection, repo, request)
        }
    }

    private suspend fun authorizeWrite(connection: GitConnectionConfig, action: String): Boolean =
        writeAuthorizer.authorizeGitWrite(
            operationId = OperationId.parse(connection.operationId),
            taskId = connection.taskId,
            action = action,
            confirmedByUser = connection.authorizedWriteAction == action,
            approvalId = connection.authorizationApprovalId,
            context = connection.operationContext?.also {
                require(it.operationId == OperationId.parse(connection.operationId)) {
                    "Git OperationContext does not match connection operation_id"
                }
            }
        )

    private suspend fun <T> logged(
        connection: GitConnectionConfig,
        action: String,
        summary: String,
        call: suspend () -> GitOperationResult<T>
    ): GitOperationResult<T> {
        val result = try {
            call()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            emitSafely(connection, action, false, "Git-операция завершилась исключением")
            throw error
        }
        val success = result is GitOperationResult.Success
        val safeSummary = when (result) {
            is GitOperationResult.Success -> summary
            is GitOperationResult.Unsupported -> "Операция не поддерживается платформой"
            is GitOperationResult.Error -> "Git-операция завершилась ошибкой"
        }
        emitSafely(connection, action, success, safeSummary)
        return result
    }

    private suspend fun emitSafely(
        connection: GitConnectionConfig,
        action: String,
        success: Boolean,
        summary: String
    ) {
        try {
            activityLogger.git(
                OperationId.parse(connection.operationId),
                connection.taskId,
                "${connection.connectionId}:${action}:${System.nanoTime()}",
                action,
                success,
                summary,
                connection.operationContext?.also {
                    require(it.operationId == OperationId.parse(connection.operationId)) {
                        "Git OperationContext does not match connection operation_id"
                    }
                }
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A post-commit diagnostic write must never misreport a successful remote Git side effect.
        }
    }
}
