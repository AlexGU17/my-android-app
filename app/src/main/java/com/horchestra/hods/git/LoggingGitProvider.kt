package com.horchestra.hods.git

import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.security.HodsWriteAuthorizer
import com.horchestra.logging.OperationId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

/** Durable intent + durable result around every remote Git mutation. */
class LoggingGitProvider(
    private val delegate: GitProvider,
    private val activityLogger: HodsActivityLogger,
    private val writeAuthorizer: HodsWriteAuthorizer
) : GitProvider {
    override val platformType: GitPlatformType get() = delegate.platformType
    override suspend fun testConnection(connection: GitConnectionConfig): GitConnectionTestResult {
        val opId = OperationId.parse(connection.operationId)
        val eventId = "${connection.connectionId}:test_connection:${UUID.randomUUID()}"
        val result = try {
            delegate.testConnection(connection)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            try { activityLogger.git(opId, connection.taskId, eventId, "test_connection", false,
                "Проверка соединения завершилась исключением", connection.operationContext) }
            catch (auditFailure: Exception) { error.addSuppressed(auditFailure) }
            throw error
        }
        activityLogger.git(opId, connection.taskId, eventId,
            "test_connection", result.success, "Проверка соединения завершена", connection.operationContext)
        return result
    }
    override suspend fun listRepositories(connection: GitConnectionConfig) =
        logged(connection, "list_repositories", "Получен список репозиториев") { delegate.listRepositories(connection) }
    override suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef) =
        logged(connection, "get_repository", "Получены сведения о репозитории") { delegate.getRepository(connection, ref) }
    override suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef) =
        logged(connection, "list_branches", "Получен список веток") { delegate.listBranches(connection, repo) }
    override suspend fun getFileContent(connection: GitConnectionConfig, repo: GitRepositoryRef, path: String, ref: String) =
        logged(connection, "get_file_content", "Получено содержимое файла из Git") { delegate.getFileContent(connection, repo, path, ref) }

    override suspend fun createBranch(connection: GitConnectionConfig, repo: GitRepositoryRef, newBranchName: String, fromRef: String) =
        write(connection, "git.create_branch", "create_branch") { delegate.createBranch(connection, repo, newBranchName, fromRef) }

    override suspend fun commitChanges(connection: GitConnectionConfig, repo: GitRepositoryRef, branch: String,
        changes: List<FileChange>, commitMessage: String) =
        write(connection, "git.commit_changes", "commit_changes") { delegate.commitChanges(connection, repo, branch, changes, commitMessage) }

    override suspend fun createPullRequest(connection: GitConnectionConfig, repo: GitRepositoryRef, request: CreatePullRequestRequest) =
        write(connection, "git.create_pull_request", "create_pull_request") { delegate.createPullRequest(connection, repo, request) }

    private suspend fun <T> write(
        connection: GitConnectionConfig, authAction: String, eventAction: String,
        call: suspend () -> GitOperationResult<T>
    ): GitOperationResult<T> {
        val operationId = OperationId.parse(connection.operationId)
        val context = connection.operationContext
        require(context == null || context.operationId == operationId) {
            "Git OperationContext operation_id does not match Git connection"
        }
        val allowed = writeAuthorizer.authorizeGitWrite(
            operationId, connection.taskId, authAction,
            connection.authorizedWriteAction == authAction, context
        )
        val gitOperationId = "${connection.connectionId}:$eventAction:${UUID.randomUUID()}"
        if (!allowed) {
            activityLogger.git(operationId, connection.taskId, gitOperationId, eventAction,
                false, "Операция заблокирована до подтверждения пользователя", context)
            return GitOperationResult.Error("HODS authorization required")
        }
        // Authorization audit and this intent must both commit before the remote side effect.
        activityLogger.gitIntent(operationId, connection.taskId, gitOperationId, eventAction, context)
        val result = try {
            call()
        } catch (cancelled: CancellationException) {
            recordFailure(operationId, connection.taskId, gitOperationId, authAction, eventAction,
                "Git-операция отменена; удалённый результат требует сверки", context, cancelled)
            throw cancelled
        } catch (error: Exception) {
            recordFailure(operationId, connection.taskId, gitOperationId, authAction, eventAction,
                "Git API завершился исключением; удалённый результат требует сверки", context, error)
            throw error
        }
        val success = result is GitOperationResult.Success
        val summary = when (result) {
            is GitOperationResult.Success -> "Удалённая операция завершена успешно"
            is GitOperationResult.Unsupported -> "Операция не поддерживается платформой"
            is GitOperationResult.Error -> "Git API вернул ошибку"
        }
        // Persist the execution result through HodsAuditLogger before the canonical event.
        writeAuthorizer.recordGitWriteResult(
            operationId, connection.taskId, authAction, gitOperationId, success, summary, context
        )
        // Critical failure is propagated; the STARTED intent remains for reconciliation.
        activityLogger.gitResult(operationId, connection.taskId, gitOperationId, eventAction, success, summary, context)
        return result
    }

    private suspend fun recordFailure(
        operationId: OperationId, taskId: String?, gitOperationId: String, authAction: String,
        eventAction: String, summary: String, context: com.horchestra.logging.OperationContext?,
        original: Throwable
    ) {
        try {
            withContext(NonCancellable) {
                writeAuthorizer.recordGitWriteResult(
                    operationId, taskId, authAction, gitOperationId, false, summary, context
                )
                activityLogger.gitResult(operationId, taskId, gitOperationId, eventAction, false, summary, context)
            }
        } catch (auditFailure: Exception) {
            original.addSuppressed(auditFailure)
        }
    }

    private suspend fun <T> logged(
        connection: GitConnectionConfig, action: String, summary: String,
        call: suspend () -> GitOperationResult<T>
    ): GitOperationResult<T> {
        val result = try {
            call()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            try {
                activityLogger.git(OperationId.parse(connection.operationId), connection.taskId,
                    "${connection.connectionId}:$action:${UUID.randomUUID()}", action, false,
                    "Git-операция завершилась исключением", connection.operationContext)
            } catch (auditFailure: Exception) {
                error.addSuppressed(auditFailure)
            }
            throw error
        }
        val success = result is GitOperationResult.Success
        val safeSummary = when (result) {
            is GitOperationResult.Success -> summary
            is GitOperationResult.Unsupported -> "Операция не поддерживается платформой"
            is GitOperationResult.Error -> "Git-операция завершилась ошибкой"
        }
        activityLogger.git(OperationId.parse(connection.operationId), connection.taskId,
            "${connection.connectionId}:$action:${UUID.randomUUID()}", action, success, safeSummary,
            connection.operationContext)
        return result
    }
}
