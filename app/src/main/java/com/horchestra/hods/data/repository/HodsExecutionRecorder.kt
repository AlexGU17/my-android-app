package com.horchestra.hods.data.repository

import androidx.room.withTransaction
import com.horchestra.data.AppDatabase
import com.horchestra.hods.data.BuildExecutionEntity
import com.horchestra.hods.data.CodeChangeEntity
import com.horchestra.hods.data.TestExecutionEntity
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import com.horchestra.logging.OperationId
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
    private val activityLogger: HodsActivityLogger
) {
    suspend fun recordCodeChange(change: CodeChangeEntity) = recordCodeChanges(listOf(change))

    suspend fun recordCodeChanges(changes: List<CodeChangeEntity>) {
        if (changes.isEmpty()) return
        val taskIds = changes.map { it.taskId }.distinct()
        require(taskIds.size == 1) { "A code-change batch must belong to one HODS task" }
        val task = requireTask(taskIds.single())
        val operationId = operationId(task.operationId)
        database.withTransaction {
            database.codeChangeDao().insertAll(changes)
            changes.forEach { change ->
                activityLogger.codeChange(
                    operationId, task.id, change.id, change.changeType,
                    change.filePath.substringAfterLast('/').substringAfterLast('\\').take(96),
                    validationStatus = change.validationStatus
                )
            }
        }
    }

    suspend fun recordBuild(execution: BuildExecutionEntity) {
        val task = requireTask(execution.taskId)
        val operationId = operationId(task.operationId)
        database.withTransaction {
            database.buildExecutionDao().upsert(execution)
            activityLogger.build(
                operationId, task.id, execution.id, execution.status,
                execution.exitCode,
                execution.finishedAt?.minus(execution.startedAt)?.coerceAtLeast(0L)
            )
        }
    }

    suspend fun recordTest(buildId: String, execution: TestExecutionEntity) {
        val build = database.buildExecutionDao().getById(buildId)
            ?: throw IllegalArgumentException("HODS build not found: $buildId")
        val task = requireTask(build.taskId)
        val operationId = operationId(task.operationId)
        database.withTransaction {
            database.testExecutionDao().insert(execution)
            activityLogger.test(
                operationId, task.id, buildId, execution.id,
                execution.totalTests, execution.passedTests,
                execution.failedTests, execution.skippedTests
            )
        }
    }

    private suspend fun requireTask(taskId: String) =
        tasks.getById(taskId) ?: throw IllegalArgumentException("HODS task not found: $taskId")

    private fun operationId(value: String?): OperationId =
        value?.let { OperationId.parse(it) }
            ?: throw IllegalStateException("HODS task has no operation_id; refusing uncorrelated activity")
}
