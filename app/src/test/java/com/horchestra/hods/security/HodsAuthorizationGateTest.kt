package com.horchestra.hods.security

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import com.horchestra.logging.RoomCentralLoggingManager
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HodsAuthorizationGateTest {
    private lateinit var database: AppDatabase
    private lateinit var gate: HodsAuthorizationGate
    private var operationId: OperationId = OperationId.create()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val sanitizer = DefaultExceptionSanitizer()
        val central = RoomCentralLoggingManager(database.logEventDao(), sanitizer)
        gate = HodsAuthorizationGate(HodsAuditLogger(database, central, sanitizer))
        operationId = OperationId.create()
    }

    @After
    fun tearDown() { database.close() }

    @Test
    fun deniedDecisionIsDurablyAuditedBeforeGateThrows() = runTest {
        var denied = false
        try {
            gate.requireAllowed(
                operationId, "task-1", "agent-1", "git.commit_changes",
                allowed = false, safeReason = "Policy denied"
            )
        } catch (_: IllegalStateException) {
            denied = true
        }
        org.junit.Assert.assertEquals(true, denied)
        val audit = database.agentAuditDao().getForTask("task-1").single()
        val events = database.logEventDao().eventsForOperation(operationId.value)
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
        assertEquals("REJECTED", events.single().status)
        assertEquals("AUTHORIZATION", events.single().category)
    }

    @Test
    fun explicitConfirmationIsPersistedAndAllowsWrite() = runTest {
        val approvalId = UUID.randomUUID().toString()
        val context = OperationContext(operationId = operationId, projectId = "project-2", taskId = "task-2")
        val allowed = gate.authorizeGitWrite(
            operationId, "task-2", "git.create_branch", true, approvalId, context
        )
        assertEquals(true, allowed)
        var replayRejected = false
        try {
            gate.authorizeGitWrite(operationId, "task-2", "git.create_pull_request", true, approvalId, context)
        } catch (expected: IllegalStateException) {
            replayRejected = expected.message?.contains("already been consumed") == true
        }
        assertEquals(true, replayRejected)
        val audit = database.agentAuditDao().getForTask("task-2").single()
        assertEquals("CONFIRMED_BY_USER", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
        assertEquals(LogLevel.INFO.name, database.logEventDao().eventsForOperation(operationId.value).single().level)
    }
    @Test
    fun gitWriteWithoutApprovalIdIsDeniedAndAudited() = runTest {
        val allowed = gate.authorizeGitWrite(
            operationId, "task-approval", "git.commit_changes", true, null,
            OperationContext(operationId = operationId, taskId = "task-approval")
        )
        assertEquals(false, allowed)
        val audit = database.agentAuditDao().getForTask("task-approval").single()
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals("git.commit_changes", audit.operation)
    }

    @Test
    fun mismatchedGitContextIsDeniedAndAuditedAgainstCanonicalOperation() = runTest {
        val otherOperation = OperationId.create()
        val allowed = gate.authorizeGitWrite(
            operationId,
            "task-context-mismatch",
            "git.commit_changes",
            confirmedByUser = true,
            approvalId = UUID.randomUUID().toString(),
            context = OperationContext(operationId = otherOperation, taskId = "task-context-mismatch")
        )
        assertEquals(false, allowed)
        val audit = database.agentAuditDao().getForTask("task-context-mismatch").single()
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
        val event = database.logEventDao().eventsForOperation(operationId.value).single()
        assertEquals(operationId.value, event.traceId)
    }

    @Test
    fun mismatchedGitTaskContextIsDeniedAndAudited() = runTest {
        val allowed = gate.authorizeGitWrite(
            operationId,
            "task-canonical",
            "git.commit_changes",
            confirmedByUser = true,
            approvalId = UUID.randomUUID().toString(),
            context = OperationContext(operationId = operationId, taskId = "task-other")
        )
        assertEquals(false, allowed)
        val audit = database.agentAuditDao().getForTask("task-canonical").single()
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
    }

    @Test
    fun gitWriteWithoutOperationContextIsDeniedAndAudited() = runTest {
        val allowed = gate.authorizeGitWrite(
            operationId,
            "task-no-context",
            "git.commit_changes",
            confirmedByUser = true,
            approvalId = UUID.randomUUID().toString(),
            context = null
        )
        assertEquals(false, allowed)
        val audit = database.agentAuditDao().getForTask("task-no-context").single()
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
    }

    @Test
    fun deniedDecisionPreservesFullOperationContext() = runTest {
        val parent = OperationId.create()
        val context = OperationContext(
            operationId = operationId,
            traceId = "trace-hods-test",
            parentOperationId = parent,
            conversationId = "conversation-7",
            projectId = "project-7",
            taskId = "task-context",
            requestId = "request-7"
        )

        try {
            gate.requireAllowed(
                operationId = operationId,
                taskId = "task-context",
                agentId = "agent-7",
                action = "agent.execute.CODE_CHANGE",
                allowed = false,
                safeReason = "Approval missing",
                context = context
            )
        } catch (_: IllegalStateException) {
            // Expected: audit must already be durable.
        }

        val event = database.logEventDao().eventsForOperation(operationId.value).single()
        assertEquals("trace-hods-test", event.traceId)
        assertEquals(parent.value, event.parentOperationId)
        assertEquals("conversation-7", event.conversationId)
        assertEquals("project-7", event.projectId)
        assertEquals("task-context", event.taskId)
        assertEquals("request-7", event.requestId)
    }

}
