package com.horchestra.hods.security

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.OperationId
import com.horchestra.logging.RoomCentralLoggingManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
    private lateinit var operationId: OperationId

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
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                gate.requireAllowed(
                    operationId, "task-1", "agent-1", "git.commit_changes",
                    allowed = false, safeReason = "Policy denied"
                )
            }
        }
        val audit = database.agentAuditDao().getForTask("task-1").single()
        val events = database.logEventDao().eventsForOperation(operationId.value)
        assertEquals("DENIED", audit.authorizationDecision)
        assertEquals(operationId.value, audit.operationId)
        assertEquals("REJECTED", events.single().status)
        assertEquals("AUTHORIZATION", events.single().category)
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
}
