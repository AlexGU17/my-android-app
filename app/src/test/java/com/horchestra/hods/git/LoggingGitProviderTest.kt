package com.horchestra.hods.git

import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.security.HodsWriteAuthorizer
import com.horchestra.hods.security.HodsWriteAuthorizer
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.data.LogEventEntity
import com.horchestra.data.LogOperationEntity
import com.horchestra.logging.OperationId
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
        private val confirmed: Boolean,
        private val failAudit: Boolean = false
    ) : HodsWriteAuthorizer {
        val decisions = mutableListOf<Boolean>()
        override suspend fun authorizeGitWrite(
            operationId: OperationId, taskId: String?, action: String, confirmedByUser: Boolean
        ): Boolean {
            decisions += confirmedByUser
            if (failAudit) throw IllegalStateException("audit store unavailable")
            return confirmed && confirmedByUser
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
        override suspend fun commitChanges(connection: GitConnectionConfig, repo: GitRepositoryRef, branch: String, changes: List<FileChange>, commitMessage: String): GitOperationResult<String> {
            commitCalls += 1
            return GitOperationResult.Success("commit-sha")
        }.also { commitCalls++ }
        override suspend fun createPullRequest(connection: GitConnectionConfig, repo: GitRepositoryRef, request: CreatePullRequestRequest) =
            GitOperationResult.Unsupported("unsupported")
    }

    @Test
    fun gitApiResultUsesConnectionOperationIdAndTaskCorrelation() = runTest {
        val central = RecordingCentral()
        val provider = LoggingGitProvider(FakeGitProvider(), HodsActivityLogger(central), FakeWriteAuthorizer(true))
        val operationId = OperationId.create()
        val connection = GitConnectionConfig(
            connectionId = "connection-1",
            platformType = GitPlatformType.GITHUB,
            serverUrl = "https://api.github.com",
            credentialSecretId = "secret-reference",
            operationId = operationId.value,
            taskId = "task-1"
        )

        val result = provider.listRepositories(connection)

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
    fun mutatingGitCallIsBlockedWithoutExplicitConfirmation() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val authorizer = FakeWriteAuthorizer(false)
        val provider = LoggingGitProvider(delegate, HodsActivityLogger(central), authorizer)
        val connection = GitConnectionConfig(
            "connection-2", GitPlatformType.GITHUB, "https://api.github.com",
            "secret-reference", OperationId.create().value, "task-2", null
        )
        val result = provider.commitChanges(
            connection, GitRepositoryRef("owner", "repo"), "main",
            listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)), "update"
        )
        assertTrue(result is GitOperationResult.Error)
        assertEquals(0, delegate.commitCalls)
        assertEquals(listOf(false), authorizer.decisions)
        assertTrue(central.events.isEmpty())
    }

    @Test
    fun mutatingGitCallRunsAfterExplicitConfirmation() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val authorizer = FakeWriteAuthorizer(true)
        val provider = LoggingGitProvider(delegate, HodsActivityLogger(central), authorizer)
        val connection = GitConnectionConfig(
            "connection-3", GitPlatformType.GITHUB, "https://api.github.com",
            "secret-reference", OperationId.create().value, "task-3", "git.commit_changes"
        )
        val result = provider.commitChanges(
            connection, GitRepositoryRef("owner", "repo"), "main",
            listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)), "update"
        )
        assertTrue(result is GitOperationResult.Success)
        assertEquals(1, delegate.commitCalls)
        assertEquals(listOf(true), authorizer.decisions)
        assertEquals(1, central.events.size)
        assertEquals(LogEventCategory.GIT, central.events.single().category)
    }

    @Test
    fun authorizationAuditFailureFailsClosedBeforeGitWrite() = runTest {
        val central = RecordingCentral()
        val delegate = FakeGitProvider()
        val provider = LoggingGitProvider(
            delegate, HodsActivityLogger(central), FakeWriteAuthorizer(true, failAudit = true)
        )
        val connection = GitConnectionConfig(
            "connection-4", GitPlatformType.GITHUB, "https://api.github.com",
            "secret-reference", OperationId.create().value, "task-4", "git.commit_changes"
        )

        var failedClosed = false
        try {
            provider.commitChanges(
                connection, GitRepositoryRef("owner", "repo"), "main",
                listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)), "update"
            )
        } catch (_: IllegalStateException) {
            failedClosed = true
        }

        assertTrue(failedClosed)
        assertEquals(0, delegate.commitCalls)
        assertTrue(central.events.isEmpty())
    }

    @Test
    fun gitWriteIsBlockedAndAuditedUntilExplicitConfirmationIsPassed() = runTest {
        val central = RecordingCentral()
        val fakeProvider = FakeGitProvider()
        val authorizer = RecordingAuthorizer(allowed = false)
        val provider = LoggingGitProvider(fakeProvider, HodsActivityLogger(central), authorizer)
        val connection = GitConnectionConfig(
            connectionId = "connection-2",
            platformType = GitPlatformType.GITHUB,
            serverUrl = "https://api.github.com",
            credentialSecretId = "secret-reference",
            operationId = OperationId.create().value,
            taskId = "task-2"
        )

        val result = provider.commitChanges(
            connection, GitRepositoryRef("owner", "repo"), "main",
            listOf(FileChange("README.md", "safe content", FileChangeType.MODIFY)),
            "update README"
        )

        assertTrue(result is GitOperationResult.Error)
        assertEquals(1, authorizer.calls)
        assertEquals(0, fakeProvider.commitCalls)
        assertEquals("hods.git.commit_changes", central.events.single().eventName)
        assertEquals(LogEventStatus.FAILED, central.events.single().status)
    }

}
