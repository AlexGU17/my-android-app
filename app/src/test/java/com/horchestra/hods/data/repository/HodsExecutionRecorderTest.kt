package com.horchestra.hods.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.hods.data.BuildExecutionEntity
import com.horchestra.hods.data.CodeChangeEntity
import com.horchestra.hods.data.DevelopmentTaskEntity
import com.horchestra.hods.data.TestExecutionEntity
import com.horchestra.hods.application.CreateHodsTaskFromCoreUseCase
import com.horchestra.logging.DefaultExceptionSanitizer
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.domain.LogLevel
import com.horchestra.logging.RoomCentralLoggingManager
import com.horchestra.logging.mechanisms.DatabaseEventLogger
import com.horchestra.logging.mechanisms.ExecutionChangeLogger
import com.horchestra.logging.mechanisms.HodsLifecycleLogger
import com.horchestra.logging.mechanisms.OperationCorrelationLogger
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
class HodsExecutionRecorderTest {
    private lateinit var database: AppDatabase
    private lateinit var recorder: HodsExecutionRecorder
    private var operationId: OperationId = OperationId.create()

    private fun newRecorder(logging: CentralLoggingManager): HodsExecutionRecorder =
        HodsExecutionRecorder(
            database,
            database.developmentTaskDao(),
            HodsActivityLogger(logging),
            ExecutionChangeLogger(logging),
            HodsLifecycleLogger(logging),
            DatabaseEventLogger(logging)
        )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        recorder = newRecorder(central)
        operationId = OperationId.create()
    }

    @After
    fun tearDown() { database.close() }

    @Test
    fun codeBuildAndTestEventsShareTheParentTaskOperationId() = runTest {
        val task = DevelopmentTaskEntity(
            id = "task-1", projectId = "project-1", parentTaskId = null,
            title = "Build app", description = "Safe test task", status = "IN_PROGRESS",
            priority = 1, assignedAgentId = "agent-1", executionMode = "SEQUENTIAL",
            createdAt = 100L, updatedAt = 100L, operationId = operationId.value
        )
        database.developmentTaskDao().upsert(task)
        val context = OperationContext(
            operationId = operationId,
            traceId = "trace-hods-recorder",
            parentOperationId = OperationId.create(),
            conversationId = "conversation-hods-recorder",
            projectId = task.projectId,
            taskId = task.id,
            requestId = "request-hods-recorder"
        )

        recorder.recordCodeChange(
            CodeChangeEntity("change-1", task.id, "app/src/Main.kt", "MODIFY", "diff omitted", "VALIDATED", 110L),
            context
        )
        recorder.recordBuild(
            BuildExecutionEntity("build-1", task.id, "agent-1", "./gradlew assembleDebug", 0,
                "SUCCESS", 120L, 150L, null),
            context
        )
        recorder.recordTest(
            "build-1",
            TestExecutionEntity("test-1", "build-1", "JUnit", 5, 5, 0, 0, null)
        )

        val events = database.logEventDao().eventsForOperation(operationId.value)
        val businessEvents = events.filter { it.category in setOf("CODE_CHANGE", "BUILD", "TEST") }
        val storageEvents = events.filter { it.category == "STORAGE" }

        // Successful business writes emit canonical activity events and post-commit DB_* diagnostics.
        // Both classes must preserve the exact parent OperationContext.
        assertEquals(6, events.size)
        assertEquals(3, businessEvents.size)
        assertEquals(3, storageEvents.size)
        assertEquals(setOf("CODE_CHANGE", "BUILD", "TEST"), businessEvents.map { it.category }.toSet())
        assertEquals(setOf("DB_INSERT_BATCH", "DB_UPSERT", "DB_INSERT"), storageEvents.map { it.eventName }.toSet())
        assertEquals(setOf(task.id), events.map { it.taskId }.toSet())
        assertEquals(setOf(context.traceId), events.map { it.traceId }.toSet())
        assertEquals(setOf(context.parentOperationId?.value), events.map { it.parentOperationId }.toSet())
        assertEquals(setOf(context.conversationId), events.map { it.conversationId }.toSet())
        assertEquals(setOf(context.requestId), events.map { it.requestId }.toSet())
    }
    @Test
    fun childTaskInheritsParentOperationAndCoreBridgeKeepsSuppliedId() = runTest {
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val repository = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), central)
        val operationContext = OperationContext.newUserOperation(conversationId = "conversation-1")
        val rootOperation = operationContext.operationId
        val parent = repository.createTaskFromOperation(
            operationContext, "project-1", null, "Core initiated", "root task", 1, "SEQUENTIAL"
        )
        val child = repository.createTask(
            "project-1", parent.id, "Child", "child task", 1, "SEQUENTIAL", null
        )

        assertEquals(rootOperation.value, parent.operationId)
        assertEquals(parent.operationId, child.operationId)
        val events = database.logEventDao().eventsForOperation(rootOperation.value)
        assertEquals(2, events.size)
        assertEquals(setOf(parent.id, child.id), events.mapNotNull { it.taskId }.toSet())
    }

    @Test
    fun coreHandoffCreatesHodsTaskWithTheExactOrchestratorOperationId() = runTest {
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val projects = DefaultDevelopmentProjectRepository(database.developmentProjectDao())
        val tasks = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), central)
        val project = projects.createProject(
            name = "Core handoff", description = null, projectType = "KOTLIN",
            workspacePath = "/workspace", defaultBranch = "main",
            repositoryId = null, executionPolicy = "{}"
        )
        val useCase = CreateHodsTaskFromCoreUseCase(projects, tasks, OperationCorrelationLogger(central))
        val coreContext = OperationContext.newUserOperation("conversation-core")
            .forRequest("request-core")

        val task = useCase(
            operationContext = coreContext,
            projectId = project.id,
            title = "Implement requested change",
            description = "Safe task summary"
        )

        assertEquals(coreContext.operationId.value, task.operationId)
        val events = database.logEventDao().eventsForOperation(coreContext.operationId.value)
        val handoff = events.single { it.eventName == "CORE_HODS_HANDOFF" }
        val returned = events.single {
            it.eventName == "HODS_RETURNED" && it.status == "SUCCESS"
        }

        // Handoff is recorded before task creation, so it must not claim a task ID.
        assertEquals(null, handoff.taskId)
        assertEquals(project.id, handoff.projectId)
        assertEquals(coreContext.traceId, handoff.traceId)
        assertEquals("conversation-core", handoff.conversationId)
        assertEquals("request-core", handoff.requestId)

        // The return event is emitted after creation and carries the created task ID.
        assertEquals(task.id, returned.taskId)
        assertEquals(task.id, returned.attributes["task_id"])
        assertEquals(project.id, returned.projectId)
        assertEquals(coreContext.traceId, returned.traceId)
        assertEquals("conversation-core", returned.conversationId)
        assertEquals("request-core", returned.requestId)
        assertEquals(coreContext.operationId.value, returned.operationId)
    }

    @Test
    fun coreHandoffRejectsParentTaskOwnedByAnotherOperation() = runTest {
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val projects = DefaultDevelopmentProjectRepository(database.developmentProjectDao())
        val tasks = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), central)
        val project = projects.createProject(
            name = "Parent validation", description = null, projectType = "KOTLIN",
            workspacePath = "/workspace", defaultBranch = "main",
            repositoryId = null, executionPolicy = "{}"
        )
        val foreignParent = tasks.createTask(
            project.id, null, "Foreign operation", "Existing HODS task", 1, "SEQUENTIAL",
            OperationId.create().value
        )
        val coreContext = OperationContext.newUserOperation()
        val useCase = CreateHodsTaskFromCoreUseCase(projects, tasks, OperationCorrelationLogger(central))

        var rejected = false
        try {
            useCase(
                operationContext = coreContext,
                projectId = project.id,
                title = "Must not cross operation boundary",
                description = "Safe summary",
                parentTaskId = foreignParent.id
            )
        } catch (_: IllegalArgumentException) {
            rejected = true
        }

        assertEquals(true, rejected)
    }

    @Test
    fun coreHandoffBackfillsLegacyParentWithTheCoreOperationId() = runTest {
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val projects = DefaultDevelopmentProjectRepository(database.developmentProjectDao())
        val tasks = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), central)
        val project = projects.createProject(
            name = "Legacy parent handoff", description = null, projectType = "KOTLIN",
            workspacePath = "/workspace", defaultBranch = "main",
            repositoryId = null, executionPolicy = "{}"
        )
        val legacyParent = DevelopmentTaskEntity(
            id = "legacy-core-parent", projectId = project.id, parentTaskId = null,
            title = "Legacy parent", description = "No historical operation ID",
            status = "IN_PROGRESS", priority = 1, assignedAgentId = null,
            executionMode = "SEQUENTIAL", createdAt = 1L, updatedAt = 1L,
            operationId = null
        )
        database.developmentTaskDao().upsert(legacyParent)
        val coreContext = OperationContext.newUserOperation()
        val useCase = CreateHodsTaskFromCoreUseCase(projects, tasks, OperationCorrelationLogger(central))

        val child = useCase(
            operationContext = coreContext,
            projectId = project.id,
            title = "Core child",
            description = "Use Core ID for legacy parent",
            parentTaskId = legacyParent.id
        )

        assertEquals(coreContext.operationId.value, child.operationId)
        assertEquals(coreContext.operationId.value,
            database.developmentTaskDao().getById(legacyParent.id)?.operationId)
    }

    @Test
    fun childTaskBackfillsMissingLegacyParentOperationId() = runTest {
        val legacyParent = DevelopmentTaskEntity(
            id = "legacy-parent", projectId = "project-1", parentTaskId = null,
            title = "Legacy", description = "Pre-logging task", status = "IN_PROGRESS",
            priority = 1, assignedAgentId = null, executionMode = "SEQUENTIAL",
            createdAt = 1L, updatedAt = 1L, operationId = null
        )
        database.developmentTaskDao().upsert(legacyParent)

        val child = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), null).createTask(
            "project-1", legacyParent.id, "Child", "Inherits migrated operation", 1, "SEQUENTIAL", null
        )
        val updatedParent = database.developmentTaskDao().getById(legacyParent.id)

        assertEquals(updatedParent?.operationId, child.operationId)
        org.junit.Assert.assertNotNull(child.operationId)
    }

    @Test
    fun standaloneHodsTaskFinishesItsOperationSummary() = runTest {
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val repository = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), central)
        val task = repository.createTask(
            "project-1", null, "Standalone", "HODS initiated task", 1, "SEQUENTIAL", null
        )

        repository.updateStatus(task.id, "COMPLETED")

        val operation = database.logEventDao().operation(task.operationId!!)
        assertEquals("SUCCESS", operation?.status)
        org.junit.Assert.assertNotNull(operation?.finishedAt)
    }

    @Test
    fun HodsChildTaskDoesNotFinishCoreOwnedParentOperation() = runTest {
        val central = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val repository = DefaultDevelopmentTaskRepository(database.developmentTaskDao(), central)
        val context = OperationContext.newUserOperation()
        central.emit(
            LogEvent(
                operationId = context.operationId, level = LogLevel.INFO,
                category = LogEventCategory.LIFECYCLE, component = "Orchestrator",
                eventName = "orchestration.started", message = "Core operation started",
                status = LogEventStatus.STARTED
            )
        )
        val task = repository.createTaskFromOperation(
            context, "project-1", null, "Core child", "HODS task", 1, "SEQUENTIAL"
        )

        repository.updateStatus(task.id, "COMPLETED")

        val operation = database.logEventDao().operation(context.operationId.value)
        assertEquals("STARTED", operation?.status)
        assertEquals(null, operation?.finishedAt)
    }


    @Test
    fun cancellationFromPostCommitDatabaseDiagnosticIsNotSwallowed() = runTest {
        val task = DevelopmentTaskEntity(
            id = "task-diagnostic-cancel", projectId = "project-1", parentTaskId = null,
            title = "Diagnostic cancellation", description = "Post-commit log cancellation",
            status = "IN_PROGRESS", priority = 1, assignedAgentId = null,
            executionMode = "SEQUENTIAL", createdAt = 100L, updatedAt = 100L,
            operationId = operationId.value
        )
        database.developmentTaskDao().upsert(task)
        val base = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val cancellingCentral = object : CentralLoggingManager by base {
            override suspend fun emit(event: LogEvent) {
                if (event.component == "RoomDatabase" && event.eventName == "DB_INSERT_BATCH") {
                    throw kotlinx.coroutines.CancellationException("diagnostic cancelled")
                }
                base.emit(event)
            }
        }
        val cancellingRecorder = newRecorder(cancellingCentral)

        var cancelled = false
        try {
            cancellingRecorder.recordCodeChange(
                CodeChangeEntity(
                    "change-diagnostic-cancel", task.id, "Main.kt", "MODIFY",
                    "diff omitted", "VALIDATED", 110L
                )
            )
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }

        assertEquals(true, cancelled)
        // The business transaction already committed before the best-effort diagnostic event.
        assertEquals(1, database.codeChangeDao().getForTask(task.id).size)
    }

    @Test
    fun failedCentralEventRollsBackBuildBusinessRecord() = runTest {
        val task = DevelopmentTaskEntity(
            id = "task-build-rollback", projectId = "project-1", parentTaskId = null,
            title = "Build rollback", description = "Atomic build event", status = "IN_PROGRESS",
            priority = 1, assignedAgentId = null, executionMode = "SEQUENTIAL",
            createdAt = 100L, updatedAt = 100L, operationId = operationId.value
        )
        database.developmentTaskDao().upsert(task)
        val base = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val failingCentral = object : com.horchestra.logging.CentralLoggingManager by base {
            override suspend fun emit(event: LogEvent) {
                throw IllegalStateException("event storage unavailable")
            }
        }
        val failingRecorder = newRecorder(failingCentral)

        var failed = false
        try {
            failingRecorder.recordBuild(
                BuildExecutionEntity("build-rollback", task.id, "agent-1", "gradle", null,
                    "RUNNING", 110L, null, null)
            )
        } catch (_: IllegalStateException) {
            failed = true
        }

        assertEquals(true, failed)
        assertEquals(0, database.buildExecutionDao().getForTask(task.id).size)
        assertEquals(1L, database.logEventDao().eventCount())
        val failureEvent = database.logEventDao().eventsForOperation(operationId.value).single()
        assertEquals("STORAGE", failureEvent.category)
        assertEquals("DB_UPSERT", failureEvent.eventName)
        assertEquals("FAILED", failureEvent.status)
    }

    @Test
    fun failedCentralEventRollsBackTestBusinessRecord() = runTest {
        val task = DevelopmentTaskEntity(
            id = "task-test-rollback", projectId = "project-1", parentTaskId = null,
            title = "Test rollback", description = "Atomic test event", status = "IN_PROGRESS",
            priority = 1, assignedAgentId = null, executionMode = "SEQUENTIAL",
            createdAt = 100L, updatedAt = 100L, operationId = operationId.value
        )
        database.developmentTaskDao().upsert(task)
        database.buildExecutionDao().upsert(
            BuildExecutionEntity("build-test-rollback", task.id, "agent-1", "gradle", 0,
                "SUCCESS", 110L, 120L, null)
        )
        val base = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val failingCentral = object : com.horchestra.logging.CentralLoggingManager by base {
            override suspend fun emit(event: LogEvent) {
                throw IllegalStateException("event storage unavailable")
            }
        }
        val failingRecorder = newRecorder(failingCentral)

        var failed = false
        try {
            failingRecorder.recordTest(
                "build-test-rollback",
                TestExecutionEntity("test-rollback", "build-test-rollback", "JUnit", 2, 1, 1, 0, null)
            )
        } catch (_: IllegalStateException) {
            failed = true
        }

        assertEquals(true, failed)
        assertEquals(0, database.testExecutionDao().getForBuild("build-test-rollback").size)
        assertEquals(1L, database.logEventDao().eventCount())
        val failureEvent = database.logEventDao().eventsForOperation(operationId.value).single()
        assertEquals("STORAGE", failureEvent.category)
        assertEquals("DB_INSERT", failureEvent.eventName)
        assertEquals("FAILED", failureEvent.status)
    }

    @Test
    fun failedCentralEventRollsBackCodeChangeBusinessRecord() = runTest {
        val task = DevelopmentTaskEntity(
            id = "task-rollback", projectId = "project-1", parentTaskId = null,
            title = "Rollback", description = "Atomic write", status = "IN_PROGRESS",
            priority = 1, assignedAgentId = null, executionMode = "SEQUENTIAL",
            createdAt = 100L, updatedAt = 100L, operationId = operationId.value
        )
        database.developmentTaskDao().upsert(task)
        val base = RoomCentralLoggingManager(database.logEventDao(), DefaultExceptionSanitizer())
        val failingCentral = object : com.horchestra.logging.CentralLoggingManager by base {
            override suspend fun emit(event: LogEvent) {
                throw IllegalStateException("event storage unavailable")
            }
        }
        val failingRecorder = newRecorder(failingCentral)

        var failed = false
        try {
            failingRecorder.recordCodeChange(
                CodeChangeEntity("change-rollback", task.id, "Main.kt", "MODIFY", "diff omitted", "VALIDATED", 110L)
            )
        } catch (_: IllegalStateException) {
            failed = true
        }

        assertEquals(true, failed)
        assertEquals(0, database.codeChangeDao().getForTask(task.id).size)
        assertEquals(1L, database.logEventDao().eventCount())
        val failureEvent = database.logEventDao().eventsForOperation(operationId.value).single()
        assertEquals("STORAGE", failureEvent.category)
        assertEquals("DB_INSERT_BATCH", failureEvent.eventName)
        assertEquals("FAILED", failureEvent.status)
    }

}
