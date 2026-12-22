package com.horchestra.hods.git

import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.security.HodsWriteAuthorizer
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoggingGitProviderTest {
    private class RecordingCentral : CentralLoggingManager {
        val events = mutableListOf<LogEvent>()
        override suspend fun emit(event: LogEvent) { events += event }
        override suspend fun emitCritical(event: LogEvent) { events += event }
        override suspend fun eventsForOperation(operationId: OperationId) = emptyList<LogEventEntity>()
        override suspend fun recentOperations(limit: Int) = emptyList<LogOperationEntity>()
        override suspend fun distinctComponents() = emptyList<String>()
        override suspend fun distinctProviders() = emptyList<String>()
        override suspend fun search(
            from: Long, to: Long, operationId: OperationId?, component: String?,
            category: LogEventCategory?, level: LogLevel?, providerId: String?, limit: Int
        ) = emptyList<LogEventEntity>()
    }

    private class FakeWriteAuthorizer(
        private val allowed: Boolean,
        private val failAudit: Boolean = false
    ) : HodsWriteAuthorizer {
        val decisions = mutableListOf<Boolean>()
        val approvals = mutableListOf<String?>()
        val contexts = mutableListOf<OperationContext?>()
        override suspend fun authorizeGitWrite(
            operationId: OperationId,
            taskId: String?,
            action: String,
            confirmedByUser: Boolean,
            approvalId: String?,
            context: OperationContext?
        ): Boolean {
            decisions += confirmedByUser
            approvals += approvalId
            contexts += context
            if (failAudit) throw IllegalStateException("audit store unavailable")
            return allowed && confirmedByUser
        }
    }

    private class FakeGitProvider : GitProvider {
        var commitCalls = 0
        override val platformType = GitPlatformType.GITHUB
        override suspend fun testConnection(connection: GitConnectionConfig) = GitConnectionTestResult(true)
        override suspend fun listRepositories(connection: GitConnectionConfig) =
            GitOperationResult.Success(emptyList<GitRepository>())
        override suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef) =
            GitOperationResult.Unsupported("unsupported")
        override suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef) =
            GitOperationResult.Success(emptyList<GitBranch>())
        override suspend fun getFileContent(connection: GitConnectionConfig, repo: GitRepositoryRef, path: String, ref: String) =
            GitOperationResult.Unsupported("unsupported")
        override suspend fun createBranch(connection: GitConnectionConfig, repo: GitRepositoryRef, newBranchName: String, fromRef: String) =
            GitOperationResult.Unsupported("unsupported")
        override suspend fun commitChanges(
            connection: GitConnectionConfig, repo: GitRepositoryRef, branch: String,
            changes: List<FileChange>, commitMessage: String
        ): GitOperationResult<String> {
            commitCalls += 1
            return GitOperationResult.Success("commit-sha")
        }
        override suspend fun createPullRequest(connection: GitConnectionConfig, repo: GitRepositoryRef, request: CreatePullRequestRequest) =
            GitOperationResult.Unsupported("unsupported")
    }

    private fun connection(
        operationId: OperationId = OperationId.create(),
        taskId: String = "task-1",
        authorizedWriteAction: String? = null,
        operationContext: OperationContext? = null,
        authorizationApprovalId: String? = null
    ) = GitConnectionConfig(
        connectionId = "connection-1",
        platformType = GitPlatformType.GITHUB,
        serverUrl = "https://api.github.com",
        credentialSecretId = "secret-reference",
        operationId = operationId.value,
        taskId = taskId,
        authorizedWriteAction = authorizedWriteAction,
        operationContext = operationContext,
        authorizationApprovalId = authorizationApprovalId
    )

    @Test
    fun gitReadUsesOperationIdAndTaskCorrelation() = runTest {
        val central = RecordingCentral()
        val operationId = OperationId.create()
        val provider = LoggingGitProvider(
            FakeGitProvider(), HodsActivityLogger(central), FakeWriteAuthorizer(allowed = false)
        )

        val result = provider.listRepositories(connection(operationId))

        assertTrue(result is GitOperationResult.Success)
        val event = central.events.single()
        assertEquals(operationId, event.operationId)
        assertEquals("task-1", event.taskId)
        assertEquals(LogEventCategory.GIT, event.category)
        assertEquals("hods.git.list_repositories", event.eventName)
        assertNotNull(event.gitOperationId)
        assertTrue(!event.message.contains("secret-reference"))
    }

    @Test
    fun gitWriteIsBlockedUntilExplicitConfirmation() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val authorizer = FakeWriteAuthorizer(allowed = true)
        val provider = LoggingGitProvider(delegate, HodsActivityLogger(central), authorizer)

        val result = provider.commitChanges(
            connection(authorizedWriteAction = null),
            GitRepositoryRef("owner", "repo"),
            "main",
            listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
            "update README"
        )

        assertTrue(result is GitOperationResult.Error)
        assertEquals(0, delegate.commitCalls)
        assertEquals(listOf(false), authorizer.decisions)
        assertEquals("hods.git.commit_changes", central.events.single().eventName)
        assertEquals(LogEventStatus.REJECTED, central.events.single().status)
    }

    @Test
    fun gitWriteExecutesOnlyAfterExplicitConfirmation() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val authorizer = FakeWriteAuthorizer(allowed = true)
        val provider = LoggingGitProvider(delegate, HodsActivityLogger(central), authorizer)
        val operationId = OperationId.create()
        val context = OperationContext(
            operationId = operationId,
            traceId = "trace-git-write",
            parentOperationId = OperationId.create(),
            conversationId = "conversation-git",
            projectId = "project-1",
            taskId = "task-1",
            requestId = "request-git"
        )
        val approvalId = UUID.randomUUID().toString()

        val result = provider.commitChanges(
            connection(
                operationId = operationId,
                authorizedWriteAction = "git.commit_changes",
                operationContext = context,
                authorizationApprovalId = approvalId
            ),
            GitRepositoryRef("owner", "repo"),
            "main",
            listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
            "update README"
        )

        assertTrue(result is GitOperationResult.Success)
        assertEquals(1, delegate.commitCalls)
        assertEquals(listOf(true), authorizer.decisions)
        assertEquals(listOf(approvalId), authorizer.approvals)
        assertEquals(listOf(context), authorizer.contexts)
        assertEquals(LogEventCategory.GIT, central.events.single().category)
        assertEquals(LogEventStatus.SUCCESS, central.events.single().status)
        assertEquals("trace-git-write", central.events.single().traceId)
        assertEquals("conversation-git", central.events.single().conversationId)
        assertEquals("project-1", central.events.single().projectId)
        assertEquals("request-git", central.events.single().requestId)
    }

    @Test
    fun authorizationAuditFailureFailsClosedBeforeGitWrite() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val provider = LoggingGitProvider(
            delegate, HodsActivityLogger(central), FakeWriteAuthorizer(allowed = true, failAudit = true)
        )

        var failedClosed = false
        try {
            provider.commitChanges(
                connection(authorizedWriteAction = "git.commit_changes"),
                GitRepositoryRef("owner", "repo"),
                "main",
                listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
                "update README"
            )
        } catch (expected: IllegalStateException) {
            failedClosed = expected.message == "audit store unavailable"
        }

        assertTrue(failedClosed)
        assertEquals(0, delegate.commitCalls)
        assertTrue(central.events.isEmpty())
    }
}
