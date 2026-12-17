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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoggingGitProviderTest {
    private class RecordingCentral : CentralLoggingManager {
        val events = mutableListOf<LogEvent>()
        var criticalCalls = 0
        var failCriticalCall: Int? = null
        override suspend fun emit(event: LogEvent) { events += event }
        override suspend fun emitCritical(event: LogEvent) {
            criticalCalls++
            if (criticalCalls == failCriticalCall) throw IllegalStateException("critical audit unavailable")
            events += event
        }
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
        private val failAudit: Boolean = false,
        private val failResultAudit: Boolean = false
    ) : HodsWriteAuthorizer {
        val decisions = mutableListOf<Boolean>()
        val results = mutableListOf<Boolean>()
        override suspend fun authorizeGitWrite(
            operationId: OperationId,
            taskId: String?,
            action: String,
            confirmedByUser: Boolean,
            context: com.horchestra.logging.OperationContext?
        ): Boolean {
            decisions += confirmedByUser
            if (failAudit) throw IllegalStateException("audit store unavailable")
            return allowed && confirmedByUser
        }

        override suspend fun recordGitWriteResult(
            operationId: OperationId,
            taskId: String?,
            action: String,
            gitOperationId: String,
            success: Boolean,
            safeSummary: String,
            context: com.horchestra.logging.OperationContext?
        ) {
            if (failResultAudit) throw IllegalStateException("result audit unavailable")
            results += success
        }
    }

    private class FakeGitProvider : GitProvider {
        var commitCalls = 0
        var beforeCommit: (() -> Unit)? = null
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
            beforeCommit?.invoke()
            commitCalls += 1
            return GitOperationResult.Success("commit-sha")
        }
        override suspend fun createPullRequest(connection: GitConnectionConfig, repo: GitRepositoryRef, request: CreatePullRequestRequest) =
            GitOperationResult.Unsupported("unsupported")
    }

    private fun connection(
        operationId: OperationId = OperationId.create(),
        taskId: String = "task-1",
        authorizedWriteAction: String? = null
    ) = GitConnectionConfig(
        connectionId = "connection-1",
        platformType = GitPlatformType.GITHUB,
        serverUrl = "https://api.github.com",
        credentialSecretId = "secret-reference",
        operationId = operationId.value,
        taskId = taskId,
        authorizedWriteAction = authorizedWriteAction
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
        delegate.beforeCommit = { assertEquals(LogEventStatus.STARTED, central.events.single().status) }

        val result = provider.commitChanges(
            connection(authorizedWriteAction = "git.commit_changes"),
            GitRepositoryRef("owner", "repo"),
            "main",
            listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
            "update README"
        )

        assertTrue(result is GitOperationResult.Success)
        assertEquals(1, delegate.commitCalls)
        assertEquals(listOf(true), authorizer.decisions)
        assertEquals(2, central.events.size)
        assertEquals(listOf(true), authorizer.results)
        assertEquals(LogEventStatus.STARTED, central.events.first().status)
        assertEquals(LogEventCategory.GIT, central.events.last().category)
        assertEquals(LogEventStatus.SUCCESS, central.events.last().status)
        assertEquals(central.events.first().gitOperationId, central.events.last().gitOperationId)
    }

    @Test
    fun durableResultAuditFailureAfterRemoteWriteLeavesIntentAndFailsCaller() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val provider = LoggingGitProvider(
            delegate,
            HodsActivityLogger(central),
            FakeWriteAuthorizer(allowed = true, failResultAudit = true)
        )

        var failed = false
        try {
            provider.commitChanges(
                connection(authorizedWriteAction = "git.commit_changes"),
                GitRepositoryRef("owner", "repo"), "main",
                listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
                "update README"
            )
        } catch (expected: IllegalStateException) {
            failed = expected.message == "result audit unavailable"
        }

        assertTrue(failed)
        assertEquals(1, delegate.commitCalls)
        assertEquals(1, central.events.size)
        assertEquals(LogEventStatus.STARTED, central.events.single().status)
    }

    @Test
    fun resultAuditFailurePropagatesAndLeavesTheDurableIntentForReconciliation() = runTest {
        val central = RecordingCentral().apply { failCriticalCall = 2 }
        val delegate = FakeGitProvider()
        val provider = LoggingGitProvider(delegate, HodsActivityLogger(central),
            FakeWriteAuthorizer(allowed = true))

        var failed = false
        try {
            provider.commitChanges(
                connection(authorizedWriteAction = "git.commit_changes"),
                GitRepositoryRef("owner", "repo"), "main",
                listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
                "update README"
            )
        } catch (expected: IllegalStateException) {
            failed = expected.message == "critical audit unavailable"
        }

        assertTrue(failed)
        assertEquals(1, delegate.commitCalls)
        assertEquals(1, central.events.size)
        assertEquals(LogEventStatus.STARTED, central.events.single().status)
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
