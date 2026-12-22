package com.horchestra.hods.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.hods.security.HodsAuthorizationGate
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import com.horchestra.logging.RoomCentralLoggingManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HodsAuditLoggerTest {
    private lateinit var database: AppDatabase
    private lateinit var logger: HodsAuditLogger
    private lateinit var central: CentralLoggingManager
    private var operationId: OperationId = OperationId.create()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val sanitizer = DefaultExceptionSanitizer()
        central = RoomCentralLoggingManager(database.logEventDao(), sanitizer)
        logger = HodsAuditLogger(database, central, sanitizer)
        operationId = OperationId.create()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun auditAndCanonicalEventAreLinkedAndPersisted() = runTest {
        val entry = AgentAuditEntity(
            id = "audit-1",
            taskId = "task-1",
            agentId = "agent-1",
            operation = "authorization.check",
            parametersSummary = "token=secret-value",
            authorizationDecision = "ALLOWED",
            executionResult = "Bearer abcdefghijklmnopqrstuvwxyz0123456789",
            timestamp = 1_700_000_000_000
        )

        val eventId = logger.record(entry, operationId, "hods.authorization.allowed", "Authorization allowed")
        val audit = database.agentAuditDao().getForTask("task-1").single()
        val events = database.logEventDao().eventsForOperation(operationId.value)

        assertEquals(operationId.value, audit.operationId)
        assertEquals(eventId, audit.eventId)
        assertEquals(eventId, events.single().eventId)
        assertFalse(audit.parametersSummary.orEmpty().contains("secret-value"))
        assertFalse(audit.executionResult.orEmpty().contains("abcdefghijklmnopqrstuvwxyz"))
        assertNotNull(database.logEventDao().operation(operationId.value))
    }
    @Test
    fun deniedAuthorizationIsDurablyAuditedBeforeGateThrows() = runTest {
        val gate = HodsAuthorizationGate(logger)
        try {
            gate.requireAllowed(
                operationId = operationId,
                taskId = "task-denied",
                agentId = "agent-1",
                action = "git.push",
                allowed = false,
                safeReason = "Policy denied"
            )
            throw AssertionError("Denied action must not continue")
        } catch (_: IllegalStateException) {
            // Expected: audit is committed before the denial reaches the caller.
        }

        val audit = database.agentAuditDao().getForTask("task-denied").single()
        val events = database.logEventDao().eventsForOperation(operationId.value)
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
        assertEquals("AUTHORIZATION", events.single().category)
        assertEquals("hods.authorization.denied", events.single().eventName)
        assertEquals("DENIED", org.json.JSONObject(events.single().attributesJson).getString("authorization_decision"))
        val operation = database.logEventDao().operation(operationId.value)
        assertEquals("STARTED", operation?.status)
        assertEquals(null, operation?.finishedAt)
    }

    @Test
    fun authorizationFailsClosedWhenDurableAuditStorageFails() = runTest {
        val failingCentral = object : CentralLoggingManager by central {
            override suspend fun emitCritical(event: LogEvent) {
                throw IllegalStateException("audit storage unavailable")
            }
        }
        val gate = HodsAuthorizationGate(
            HodsAuditLogger(database, failingCentral, DefaultExceptionSanitizer())
        )
        try {
            gate.requireAllowed(
                operationId, "task-audit-failure", "agent-1",
                "git.commit", true, "User-approved"
            )
            throw AssertionError("Action must not proceed without durable audit")
        } catch (expected: IllegalStateException) {
            assertEquals("audit storage unavailable", expected.message)
        }
        assertEquals(0, database.agentAuditDao().getForTask("task-audit-failure").size)
    }

    @Test
    fun gitWriteAuthorizationRecordsConfirmationRequirementBeforeBlocking() = runTest {
        val gate = HodsAuthorizationGate(logger)
        val allowed = gate.authorizeGitWrite(
            operationId = operationId,
            taskId = "task-confirmation",
            action = "git.commit_changes",
            confirmedByUser = false,
            approvalId = null,
            context = OperationContext(
                operationId = operationId,
                taskId = "task-confirmation"
            )
        )

        assertFalse(allowed)
        val audit = database.agentAuditDao().getForTask("task-confirmation").single()
        assertEquals("REQUIRES_CONFIRMATION", audit.authorizationDecision)
        val event = database.logEventDao().eventsForOperation(operationId.value).single()
        assertEquals("hods.authorization.requires_confirmation", event.eventName)
    }

}
