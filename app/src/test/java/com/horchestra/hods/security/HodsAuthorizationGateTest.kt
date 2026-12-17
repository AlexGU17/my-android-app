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
import com.horchestra.logging.mechanisms.SecurityAuditLogger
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
        val audit = HodsAuditLogger(database, central, sanitizer)
        gate = HodsAuthorizationGate(audit, SecurityAuditLogger(audit))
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
        assertEquals("SECURITY", events.single().category)
    }

    @Test
    fun explicitConfirmationIsPersistedAndAllowsWrite() = runTest {
        val allowed = gate.authorizeGitWrite(operationId, "task-2", "git.create_branch", true)
        assertEquals(true, allowed)
        val audit = database.agentAuditDao().getForTask("task-2").single()
        assertEquals("CONFIRMED_BY_USER", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
        assertEquals(LogLevel.INFO.name, database.logEventDao().eventsForOperation(operationId.value).single().level)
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

    @Test
    fun gitWriteIntentAndResultArePersistedThroughHodsAuditLogger() = runTest {
        val allowed = gate.authorizeGitWrite(
            operationId, "task-git-audit", "git.commit_changes", true
        )
        assertEquals(true, allowed)
        gate.recordGitWriteResult(
            operationId = operationId,
            taskId = "task-git-audit",
            action = "git.commit_changes",
            gitOperationId = "connection-1:commit_changes:execution-1",
            success = true,
            safeSummary = "Remote commit completed"
        )

        val audits = database.agentAuditDao().getForTask("task-git-audit")
        assertEquals(2, audits.size)
        val resultAudit = audits.single { it.operation == "git.result.git.commit_changes" }
        assertEquals("CONFIRMED_BY_USER", resultAudit.authorizationDecision)
        assertEquals("SUCCESS: Remote commit completed", resultAudit.executionResult)
        val resultEvent = database.logEventDao().eventsForOperation(operationId.value)
            .single { it.category == "GIT" }
        assertEquals("hods.git.git.commit_changes.result", resultEvent.eventName)
        assertEquals("SUCCESS", resultEvent.status)
    }
}
