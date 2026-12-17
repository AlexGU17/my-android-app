package com.horchestra.hods.application

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.hods.agent.HodsAgentClient
import com.horchestra.hods.agent.HodsAgentConnection
import com.horchestra.hods.agent.HodsAgentExecutionRequest
import com.horchestra.hods.agent.HodsAgentExecutionResult
import com.horchestra.hods.data.DevelopmentAgentEntity
import com.horchestra.hods.data.repository.HodsActivityLogger
import com.horchestra.hods.data.repository.HodsAuditLogger
import com.horchestra.hods.data.repository.HodsExecutionRecorder
import com.horchestra.hods.data.repository.DefaultDevelopmentProjectRepository
import com.horchestra.hods.data.repository.DefaultDevelopmentTaskRepository
import com.horchestra.hods.security.HodsAuthorizationGate
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.OperationContext
import com.horchestra.logging.OperationId
import com.horchestra.logging.RoomCentralLoggingManager
import com.horchestra.logging.mechanisms.SecurityAuditLogger
import com.horchestra.logging.mechanisms.ExecutionChangeLogger
import com.horchestra.logging.mechanisms.HodsLifecycleLogger
import com.horchestra.logging.mechanisms.DatabaseEventLogger
import com.horchestra.logging.mechanisms.OperationCorrelationLogger
import com.horchestra.security.KeyRotationResult
import com.horchestra.security.SecurityManager
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HodsAgentEndToEndIntegrationTest {
    private lateinit var db: AppDatabase
    private lateinit var agentClient: RecordingAgentClient
    private lateinit var securityManager: SecurityManager
    private lateinit var useCase: RunHodsAgentExecutionUseCase
    private lateinit var context: OperationContext
    private lateinit var projectId: String
    private lateinit var taskId: String
    private lateinit var agentId: String

    private class TestSecurityManager : SecurityManager {
        override suspend fun storeSecret(secretId: String, plainText: String) = Unit
        override suspend fun getSecret(secretId: String): String? = "test-agent-token"
        override suspend fun deleteSecret(secretId: String) = Unit
        override suspend fun hasSecret(secretId: String) = true
        override suspend fun rotateKey() = KeyRotationResult.Success(0)
    }

    private class RecordingAgentClient : HodsAgentClient(OkHttpClient()) {
        val requests = mutableListOf<HodsAgentExecutionRequest>()
        override suspend fun connectionFor(
            baseUrl: String, agentId: String, certificatePin: String, securityManager: SecurityManager
        ) = HodsAgentConnection(baseUrl, "test-agent-token", certificatePin)

        override suspend fun execute(
            connection: HodsAgentConnection, request: HodsAgentExecutionRequest
        ): HodsAgentExecutionResult {
            requests += request
            val metrics = when (request.action) {
                "CODE_CHANGE" -> JSONObject().put("files", JSONArray().put(
                    JSONObject().put("path", "src/Main.kt").put("change_type", "MODIFY")
                        .put("diff", "@@ -1 +1 @@")
                ))
                "BUILD" -> JSONObject().put("log_reference", "build.log")
                "TEST" -> JSONObject().put("log_reference", "tests.log")
                    .put("total_tests", 3).put("passed_tests", 2)
                    .put("failed_tests", 1).put("skipped_tests", 0)
                else -> JSONObject()
            }
            return HodsAgentExecutionResult(
                executionId = request.executionId,
                operationId = request.operationId,
                traceId = request.traceId,
                finalState = "SUCCEEDED",
                startedAt = "2026-12-17T10:00:00Z",
                finishedAt = "2026-12-17T10:00:02Z",
                exitCode = if (request.action == "BUILD" || request.action == "TEST") 0 else null,
                summary = "test execution",
                metrics = metrics,
                parentOperationId = request.parentOperationId,
                conversationId = request.conversationId,
                requestId = request.requestId
            )
        }
    }

    @Before
    fun setUp() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val sanitizer = DefaultExceptionSanitizer()
        val central = RoomCentralLoggingManager(db.logEventDao(), sanitizer)
        val audit = HodsAuditLogger(db, central, sanitizer)
        val gate = HodsAuthorizationGate(audit, SecurityAuditLogger(audit))
        val recorder = HodsExecutionRecorder(
            db, db.developmentTaskDao(), HodsActivityLogger(central),
            ExecutionChangeLogger(central), HodsLifecycleLogger(central), DatabaseEventLogger(central)
        )
        agentClient = RecordingAgentClient()
        securityManager = TestSecurityManager()
        useCase = RunHodsAgentExecutionUseCase(
            db, db.developmentProjectDao(), db.developmentTaskDao(), db.developmentAgentDao(),
            gate, agentClient, securityManager, recorder
        )

        projectId = UUID.randomUUID().toString()
        agentId = UUID.randomUUID().toString()
        val operationId = OperationId.create()
        // This is the Core context before the explicit handoff. The HODS task ID
        // must be assigned by CreateHodsTaskFromCoreUseCase, not pre-seeded in Room.
        context = OperationContext.newUserOperation("conversation-e2e")
            .forRequest("request-e2e")
            .copy(
                operationId = operationId,
                traceId = "trace-e2e",
                parentOperationId = OperationId.create(),
                projectId = projectId,
                taskId = null
            )

        val projectRepository = DefaultDevelopmentProjectRepository(db.developmentProjectDao())
        val taskRepository = DefaultDevelopmentTaskRepository(db.developmentTaskDao(), central)
        val project = projectRepository.createProject(
            name = "Integration project",
            description = null,
            projectType = "KOTLIN",
            workspacePath = "/workspace",
            defaultBranch = "main",
            repositoryId = null,
            executionPolicy = JSONObject().put("allowed_actions",
                JSONArray().put("CODE_CHANGE").put("BUILD").put("TEST")).toString()
        )
        projectId = project.id
        context = context.copy(projectId = projectId)

        db.developmentAgentDao().upsert(
            DevelopmentAgentEntity(
                id = agentId, agentType = "DEVELOPER", runtimeId = "test-agent",
                platform = "ASTRA_LINUX",
                capabilitiesJson = JSONObject()
                    .put("capabilities", JSONArray().put("CODE_CHANGE").put("BUILD").put("TEST"))
                    .put("base_url", "https://agent.example.test")
                    .put("certificate_pin", "test-pin").toString(),
                status = "ONLINE", lastHeartbeat = 1L
            )
        )

        val handoff = CreateHodsTaskFromCoreUseCase(projectRepository, taskRepository, OperationCorrelationLogger(central))
        val createdTask = handoff(
            operationContext = context,
            projectId = projectId,
            title = "End-to-end HODS",
            description = "Created from the Core operation context",
            parentTaskId = null
        )
        taskId = createdTask.id
        assertEquals(operationId.value, createdTask.operationId)
        context = context.copy(taskId = taskId)
        taskRepository.assignAgent(taskId, agentId)
        assertEquals(agentId, db.developmentTaskDao().getById(taskId)?.assignedAgentId)
    }

    @After
    fun tearDown() { db.close() }

    @Test
    fun coreContextFlowsThroughAuthorizationAgentAndAllExecutionRecords() = runTest {
        useCase(
            operationContext = context, taskId = taskId, agentId = agentId,
            action = "CODE_CHANGE", userConfirmed = true, approvalId = UUID.randomUUID().toString()
        )
        val build = useCase(
            operationContext = context, taskId = taskId, agentId = agentId, action = "BUILD"
        )
        useCase(
            operationContext = context, taskId = taskId, agentId = agentId,
            action = "TEST", parameters = JSONObject().put("build_execution_id", build.executionId)
        )

        assertEquals(listOf("CODE_CHANGE", "BUILD", "TEST"), agentClient.requests.map { it.action })
        agentClient.requests.forEach { request ->
            assertEquals(context.operationId.value, request.operationId)
            assertEquals(context.traceId, request.traceId)
            assertEquals(context.parentOperationId?.value, request.parentOperationId)
            assertEquals(context.conversationId, request.conversationId)
            assertEquals(context.requestId, request.requestId)
            assertEquals(projectId, request.projectId)
            assertEquals(taskId, request.taskId)
        }
        assertEquals(1, db.codeChangeDao().getForTask(taskId).size)
        assertEquals(1, db.buildExecutionDao().getForTask(taskId).size)
        val storedBuildId = db.buildExecutionDao().getForTask(taskId).single().id
        val tests = db.testExecutionDao().getForBuild(storedBuildId)
        assertEquals(1, tests.size)
        assertEquals(3, tests.single().totalTests)
        assertEquals(2, tests.single().passedTests)
        assertEquals(1, tests.single().failedTests)

        val events = db.logEventDao().eventsForOperation(context.operationId.value)
        val authEvents = events.filter { it.category == "SECURITY" }
        assertEquals(3, authEvents.size)
        val auditRows = db.agentAuditDao().getForTask(taskId)
        assertEquals(6, auditRows.size)
        assertEquals(3, auditRows.count { it.operation.startsWith("agent.execute.") && it.operation.endsWith(".result") })
        val taskCreatedEvent = events.single { it.eventName == "hods.task.created" }
        assertEquals(projectId, taskCreatedEvent.projectId)
        assertEquals(taskId, taskCreatedEvent.taskId)
        assertEquals(context.traceId, taskCreatedEvent.traceId)
        assertEquals(context.parentOperationId?.value, taskCreatedEvent.parentOperationId)
        assertEquals(context.conversationId, taskCreatedEvent.conversationId)
        assertEquals(context.requestId, taskCreatedEvent.requestId)

        val agentResultEvents = events.filter {
            it.eventName.startsWith("hods.agent.execution.") && it.eventName.endsWith(".result")
        }
        assertEquals(3, agentResultEvents.size)
        val lifecycleEvents = events.filter {
            it.category == "LIFECYCLE" && it.eventName.startsWith("AGENT_EXECUTION_")
        }
        assertEquals(6, lifecycleEvents.size)
        assertEquals(3, lifecycleEvents.count { it.status == "STARTED" })
        assertEquals(3, lifecycleEvents.count { it.status == "SUCCESS" })
        assertEquals(true, lifecycleEvents.filter { it.status != "STARTED" }.all { it.durationMs != null })
        lifecycleEvents.forEach { event ->
            assertEquals(context.operationId.value, event.operationId)
            assertNotNull(event.agentId)
            assertEquals(context.traceId, event.traceId)
            assertEquals(taskId, event.taskId)
            assertEquals(context.requestId, event.requestId)
        }
        agentResultEvents.forEach { event ->
            assertEquals(context.traceId, event.traceId)
            assertEquals(context.parentOperationId?.value, event.parentOperationId)
            assertEquals(context.conversationId, event.conversationId)
            assertEquals(projectId, event.projectId)
            assertEquals(taskId, event.taskId)
            assertEquals(context.requestId, event.requestId)
        }
        val executionEvents = events.filter { it.category in setOf("CODE_CHANGE", "BUILD", "TEST") }
        assertEquals(setOf("CODE_CHANGE", "BUILD", "TEST"), executionEvents.map { it.category }.toSet())
        executionEvents.forEach { event ->
            assertEquals(context.traceId, event.traceId)
            assertEquals(context.parentOperationId?.value, event.parentOperationId)
            assertEquals(context.conversationId, event.conversationId)
            assertEquals(projectId, event.projectId)
            assertEquals(taskId, event.taskId)
            assertEquals(context.requestId, event.requestId)
        }
        assertNotNull(db.logEventDao().operation(context.operationId.value))
    }
}
