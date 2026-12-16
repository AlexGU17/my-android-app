package com.horchestra.hods.application

import com.horchestra.hods.data.DevelopmentTaskEntity
import com.horchestra.hods.data.repository.DevelopmentProjectRepository
import com.horchestra.hods.data.repository.DevelopmentTaskRepository
import com.horchestra.logging.OperationContext
import com.horchestra.logging.OperationId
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
    private val tasks: DevelopmentTaskRepository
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

        return tasks.createTaskFromOperation(
            operationContext.copy(projectId = projectId),
            projectId,
            parentTaskId,
            title.trim(),
            description.trim(),
            priority,
            executionMode
        )
    }
}
