package com.horchestra.hods.application

import com.horchestra.hods.data.DevelopmentTaskEntity
import com.horchestra.hods.data.repository.DevelopmentProjectRepository
import com.horchestra.hods.data.repository.DevelopmentTaskRepository
import com.horchestra.logging.OperationContext
import com.horchestra.logging.OperationId
import com.horchestra.logging.mechanisms.OperationCorrelationLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * Explicit Core -> HODS handoff.
 *
 * The Core operation ID is authoritative for the new HODS task and all its
 * descendants. This use case deliberately accepts a safe task summary rather
 * than copying the user's prompt or model output into HODS audit metadata.
 */
class CreateHodsTaskFromCoreUseCase @Inject constructor(
    private val projects: DevelopmentProjectRepository,
    private val tasks: DevelopmentTaskRepository,
    private val correlationLogger: OperationCorrelationLogger
) {
    suspend operator fun invoke(
        operationContext: OperationContext,
        projectId: String,
        title: String,
        description: String,
        priority: Int = 1,
        executionMode: String = "SEQUENTIAL",
        parentTaskId: String? = operationContext.taskId
    ): DevelopmentTaskEntity {
        val operationId = OperationId.parse(operationContext.operationId.value)
        require(projectId.isNotBlank()) { "HODS project ID must not be blank" }
        require(title.isNotBlank()) { "HODS task title must not be blank" }
        require(description.isNotBlank()) { "HODS task description must not be blank" }
        require(executionMode in setOf("SEQUENTIAL", "PARALLEL")) {
            "Unsupported HODS execution mode"
        }
        require(projects.getById(projectId) != null) {
            "HODS project not found: $projectId"
        }

        if (parentTaskId != null) {
            val parent = tasks.getById(parentTaskId)
                ?: throw IllegalArgumentException("Parent HODS task not found: $parentTaskId")
            require(parent.projectId == projectId) {
                "Parent HODS task belongs to another project"
            }
            val parentOperationId = parent.operationId?.let { OperationId.parse(it) }
            require(parentOperationId == null || parentOperationId == operationId) {
                "Parent HODS task belongs to another operation"
            }
        }

        val correlatedContext = operationContext.copy(projectId = projectId)
        val handoffId = UUID.randomUUID().toString()
        // Persist the handoff marker before the HODS task is created. If the
        // canonical logging sink is unavailable, do not create an untraceable task.
        correlationLogger.handoff(correlatedContext, "HODS", handoffId)
        return try {
            tasks.createTaskFromOperation(
                correlatedContext,
                projectId,
                parentTaskId,
                title.trim(),
                description.trim(),
                priority,
                executionMode
            ).also { task ->
                // The handoff marker is intentionally written before task creation.
                // Attach the created task identity to the return event so both sides
                // of the Core -> HODS boundary can be correlated without rewriting history.
                correlationLogger.returned(
                    correlatedContext.copy(taskId = task.id),
                    "HODS",
                    true,
                    handoffId
                )
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                correlationLogger.returned(correlatedContext, "HODS", false, handoffId)
            }
            throw cancelled
        } catch (error: Exception) {
            try {
                correlationLogger.returned(correlatedContext, "HODS", false, handoffId)
            } catch (auditFailure: Exception) {
                error.addSuppressed(auditFailure)
            }
            throw error
        }
    }
}
