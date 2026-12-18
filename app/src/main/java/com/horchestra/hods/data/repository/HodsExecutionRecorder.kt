package com.horchestra.hods.data.repository

import androidx.room.withTransaction
import com.horchestra.data.AppDatabase
import com.horchestra.hods.data.BuildExecutionEntity
import com.horchestra.hods.data.CodeChangeEntity
import com.horchestra.hods.data.TestExecutionEntity
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import com.horchestra.logging.OperationId
import com.horchestra.logging.OperationContext
import com.horchestra.logging.mechanisms.ChangeAction
import com.horchestra.logging.mechanisms.ExecutionChangeLogger
import com.horchestra.logging.mechanisms.HodsLifecycleLogger
import com.horchestra.logging.mechanisms.DatabaseEventLogger
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Transactional persistence facade for HODS code/build/test records.
 * Every operation resolves the task's operation_id and writes the canonical
 * event in the same Room transaction as the business record.
 */
@Singleton
class HodsExecutionRecorder @Inject constructor(
    private val database: AppDatabase,
    private val tasks: DevelopmentTaskDao,
    private val activityLogger: HodsActivityLogger,
    private val executionChangeLogger: ExecutionChangeLogger,
    private val hodsLifecycleLogger: HodsLifecycleLogger,
    private val databaseEventLogger: DatabaseEventLogger
) {
    suspend fun recordCodeChange(change: CodeChangeEntity, context: OperationContext? = null) = recordCodeChanges(listOf(change), context)

    suspend fun recordCodeChanges(changes: List<CodeChangeEntity>, context: OperationContext? = null) {
        if (changes.isEmpty()) return
        val taskIds = changes.map { it.taskId }.distinct()
        require(taskIds.size == 1) { "A code-change batch must belong to one HODS task" }
        val task = requireTask(taskIds.single())
        val operationContext = resolveContext(task, context)
        val operationId = operationContext.operationId
        withDatabaseEvent(operationContext, "code_changes", "insert_batch") {
            database.withTransaction {
                database.codeChangeDao().insertAll(changes)
            changes.forEach { change ->
                val action = when (change.changeType.uppercase()) {
                    "ADD" -> ChangeAction.CREATED
                    "DELETE" -> ChangeAction.DELETED
                    else -> ChangeAction.UPDATED
                }
                val patchFingerprint = MessageDigest.getInstance("SHA-256")
                    .digest(change.diff.toByteArray(Charsets.UTF_8))
                    .joinToString("") { byte -> "%02x".format(byte) }
                executionChangeLogger.record(
                    context = operationContext,
                    relativePath = change.filePath,
                    action = action,
                    patchId = change.id,
                    patchSha256 = patchFingerprint
                )
                }
            }
        }
    }

    suspend fun recordBuild(execution: BuildExecutionEntity, context: OperationContext? = null) {
        val task = requireTask(execution.taskId)
        val operationContext = resolveContext(task, context)
        val operationId = operationContext.operationId
        withDatabaseEvent(operationContext, "build_executions", "upsert") {
            database.withTransaction {
                database.buildExecutionDao().upsert(execution)
                activityLogger.build(
                operationId, task.id, execution.id, execution.status,
                execution.exitCode,
                execution.finishedAt?.minus(execution.startedAt)?.coerceAtLeast(0L),
                context = operationContext
                )
            }
        }
    }

    suspend fun recordTest(buildId: String, execution: TestExecutionEntity, context: OperationContext? = null) {
        val build = database.buildExecutionDao().getById(buildId)
            ?: throw IllegalArgumentException("HODS build not found: $buildId")
        val task = requireTask(build.taskId)
        val operationContext = resolveContext(task, context)
        val operationId = operationContext.operationId
        withDatabaseEvent(operationContext, "test_executions", "insert") {
            database.withTransaction {
                database.testExecutionDao().insert(execution)
                activityLogger.test(
                operationId, task.id, buildId, execution.id,
                execution.totalTests, execution.passedTests,
                execution.failedTests, execution.skippedTests,
                context = operationContext
                )
            }
        }
    }


    suspend fun recordAgentExecutionLifecycle(
        taskId: String,
        agentId: String,
        executionId: String,
        action: String,
        phase: String,
        status: com.horchestra.logging.LogEventStatus,
        durationMs: Long? = null,
        failureType: String? = null,
        context: OperationContext? = null
    ) {
        val task = requireTask(taskId)
        val resolved = resolveContext(task, context)
        hodsLifecycleLogger.executionPhase(
            context = resolved,
            agentId = agentId,
            executionId = executionId,
            action = action,
            phase = phase,
            status = status,
            durationMs = durationMs,
            failureType = failureType
        )
    }


    /** Emits a canonical storage event only after the Room transaction has committed. */
    private suspend fun <T> withDatabaseEvent(
        context: OperationContext,
        table: String,
        action: String,
        block: suspend () -> T
    ): T {
        val startedAt = System.currentTimeMillis()
        return try {
            val result = block()
            try {
                databaseEventLogger.operation(
                    context, table, action, succeeded = true,
                    durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                )
            } catch (cancelled: CancellationException) {
                // Never convert coroutine cancellation into a successful recorder return.
                throw cancelled
            } catch (_: Exception) {
                // The business transaction has committed; a diagnostic failure must not
                // pretend that the committed database write was rolled back.
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            try {
                databaseEventLogger.operation(
                    context, table, action, succeeded = false,
                    durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L),
                    error = error
                )
            } catch (auditCancelled: CancellationException) {
                auditCancelled.addSuppressed(error)
                throw auditCancelled
            } catch (auditFailure: Exception) {
                error.addSuppressed(auditFailure)
            }
            throw error
        }
    }

    private suspend fun requireTask(taskId: String) =
        tasks.getById(taskId) ?: throw IllegalArgumentException("HODS task not found: $taskId")

    private suspend fun resolveContext(
        task: com.horchestra.hods.data.DevelopmentTaskEntity,
        provided: OperationContext?
    ): OperationContext {
        val operationId = task.operationId?.let { OperationId.parse(it) }
            ?: throw IllegalStateException("HODS task has no operation_id; refusing uncorrelated activity")
        require(provided == null || provided.operationId == operationId) {
            "Provided OperationContext does not match the HODS task operation_id"
        }
        require(provided?.projectId == null || provided.projectId == task.projectId) {
            "Provided OperationContext project does not match the HODS task"
        }
        val stored = database.logEventDao().operation(operationId.value)
        val traceId = provided?.traceId?.takeIf { it != operationId.value }
            ?: stored?.traceId ?: operationId.value
        return OperationContext(
            operationId = operationId,
            traceId = traceId,
            parentOperationId = provided?.parentOperationId
                ?: stored?.parentOperationId?.let { OperationId.parse(it) },
            conversationId = provided?.conversationId ?: stored?.conversationId,
            projectId = task.projectId,
            taskId = task.id,
            requestId = provided?.requestId ?: stored?.requestId
        )
    }
}
