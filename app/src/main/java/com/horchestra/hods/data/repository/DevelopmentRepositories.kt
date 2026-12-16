package com.horchestra.hods.data.repository

import com.horchestra.hods.data.DevelopmentProjectEntity
import com.horchestra.hods.data.DevelopmentTaskEntity
import com.horchestra.hods.data.dao.DevelopmentProjectDao
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationId
import com.horchestra.domain.LogLevel
import com.horchestra.logging.OperationContext

interface DevelopmentProjectRepository {
    fun observeAll(): Flow<List<DevelopmentProjectEntity>>
    suspend fun getById(id: String): DevelopmentProjectEntity?
    suspend fun createProject(
        name: String,
        description: String?,
        projectType: String,
        workspacePath: String,
        defaultBranch: String,
        repositoryId: String?,
        executionPolicy: String
    ): DevelopmentProjectEntity
    suspend fun deleteProject(id: String)
}

class DefaultDevelopmentProjectRepository(
    private val dao: DevelopmentProjectDao
) : DevelopmentProjectRepository {

    override fun observeAll(): Flow<List<DevelopmentProjectEntity>> = dao.observeAll()
    override suspend fun getById(id: String): DevelopmentProjectEntity? = dao.getById(id)

    override suspend fun createProject(
        name: String,
        description: String?,
        projectType: String,
        workspacePath: String,
        defaultBranch: String,
        repositoryId: String?,
        executionPolicy: String
    ): DevelopmentProjectEntity {
        val now = System.currentTimeMillis()
        val entity = DevelopmentProjectEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            description = description,
            projectType = projectType,
            workspacePath = workspacePath,
            defaultBranch = defaultBranch,
            repositoryId = repositoryId,
            executionPolicy = executionPolicy,
            createdAt = now,
            updatedAt = now
        )
        dao.upsert(entity)
        return entity
    }

    override suspend fun deleteProject(id: String) = dao.delete(id)
}

interface DevelopmentTaskRepository {
    fun observeForProject(projectId: String): Flow<List<DevelopmentTaskEntity>>
    suspend fun getById(id: String): DevelopmentTaskEntity?

    suspend fun createTask(
        projectId: String,
        parentTaskId: String?,
        title: String,
        description: String,
        priority: Int,
        executionMode: String,
        operationId: String? = null,
        operationContext: OperationContext? = null
    ): DevelopmentTaskEntity

    suspend fun createTaskFromOperation(
        operationContext: OperationContext,
        projectId: String,
        parentTaskId: String?,
        title: String,
        description: String,
        priority: Int,
        executionMode: String
    ): DevelopmentTaskEntity = createTask(
        projectId, parentTaskId, title, description, priority, executionMode,
        operationContext.operationId.value,
        operationContext
    )

    suspend fun updateStatus(id: String, status: String)
    suspend fun assignAgent(id: String, agentId: String?)
}

class DefaultDevelopmentTaskRepository(
    private val dao: DevelopmentTaskDao,
    private val centralLoggingManager: CentralLoggingManager? = null
) : DevelopmentTaskRepository {

    override fun observeForProject(projectId: String): Flow<List<DevelopmentTaskEntity>> = dao.observeForProject(projectId)
    override suspend fun getById(id: String): DevelopmentTaskEntity? = dao.getById(id)

    override suspend fun createTask(
        projectId: String,
        parentTaskId: String?,
        title: String,
        description: String,
        priority: Int,
        executionMode: String,
        operationId: String?,
        operationContext: OperationContext?
    ): DevelopmentTaskEntity {
        val parentOperationId = parentTaskId?.let { parentId ->
            val parent = dao.getById(parentId)
                ?: throw IllegalArgumentException("Parent HODS task not found: $parentId")
            parent.operationId?.let { OperationId.parse(it).value }
                ?: operationId?.let { OperationId.parse(it).value }
                    ?.also { inherited -> dao.updateOperationId(parentId, inherited) }
                ?: OperationId.create().value.also { generated -> dao.updateOperationId(parentId, generated) }
        }
        val effectiveOperationId = parentOperationId ?: operationId?.let { OperationId.parse(it).value }
            ?: OperationId.create().value
        val now = System.currentTimeMillis()
        val entity = DevelopmentTaskEntity(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            parentTaskId = parentTaskId,
            title = title,
            description = description,
            status = "PENDING",
            priority = priority,
            assignedAgentId = null,
            executionMode = executionMode,
            createdAt = now,
            updatedAt = now,
            operationId = effectiveOperationId
        )
        dao.upsert(entity)
        emitTaskEvent(
            entity, "hods.task.created", "Задача HODS создана", LogEventStatus.STARTED,
            operationContext?.copy(projectId = projectId, taskId = entity.id)
        )
        return entity
    }

    override suspend fun updateStatus(id: String, status: String) {
        val task = dao.getById(id) ?: return
        val operationId = task.operationId ?: OperationId.create().value.also { dao.updateOperationId(id, it) }
        dao.updateStatus(id, status, System.currentTimeMillis())
        val eventStatus = when (status.uppercase()) {
            "COMPLETED", "SUCCESS" -> LogEventStatus.SUCCESS
            "FAILED", "ERROR" -> LogEventStatus.FAILED
            "CANCELLED" -> LogEventStatus.CANCELLED
            else -> LogEventStatus.INFO
        }
        emitTaskEvent(task.copy(operationId = operationId), "hods.task.status_changed", "Изменён статус задачи HODS: ${status.take(48)}", eventStatus)
    }

    override suspend fun assignAgent(id: String, agentId: String?) {
        val task = dao.getById(id) ?: return
        val operationId = task.operationId ?: OperationId.create().value.also { dao.updateOperationId(id, it) }
        dao.assignAgent(id, agentId, System.currentTimeMillis())
        emitTaskEvent(task.copy(operationId = operationId, assignedAgentId = agentId),
            "hods.task.agent_assigned", "Изменено назначение агента HODS", LogEventStatus.INFO)
    }

    private suspend fun emitTaskEvent(
        task: DevelopmentTaskEntity,
        eventName: String,
        message: String,
        status: LogEventStatus,
        context: OperationContext? = null
    ) {
        val rawOperationId = task.operationId ?: return
        val operationId = runCatching { OperationId.parse(rawOperationId) }.getOrNull() ?: return
        try {
            val manager = centralLoggingManager ?: return
            manager.emit(
                LogEvent(
                    operationId = operationId,
                    traceId = context?.traceId ?: operationId.value,
                    parentOperationId = context?.parentOperationId,
                    conversationId = context?.conversationId,
                    projectId = context?.projectId ?: task.projectId,
                    taskId = context?.taskId ?: task.id,
                    requestId = context?.requestId,
                    agentId = task.assignedAgentId,
                    level = if (status == LogEventStatus.FAILED) LogLevel.ERROR else LogLevel.INFO,
                    category = LogEventCategory.HODS_TASK,
                    component = "HODS.DevelopmentTaskRepository",
                    eventName = eventName,
                    message = message,
                    status = status
                )
            )
            val terminal = status in setOf(LogEventStatus.SUCCESS, LogEventStatus.FAILED, LogEventStatus.CANCELLED)
            if (task.parentTaskId == null && terminal) {
                val history = manager.eventsForOperation(operationId)
                val hasCoreLifecycle = history.any { it.category == LogEventCategory.LIFECYCLE.name }
                val alreadyTerminal = history.any {
                    it.category == LogEventCategory.LIFECYCLE.name &&
                        it.status in setOf(LogEventStatus.SUCCESS.name, LogEventStatus.FAILED.name, LogEventStatus.CANCELLED.name)
                }
                if (!hasCoreLifecycle && !alreadyTerminal) {
                    manager.emit(
                        LogEvent(
                            operationId = operationId,
                            projectId = task.projectId,
                            taskId = task.id,
                            agentId = task.assignedAgentId,
                            level = if (status == LogEventStatus.FAILED) LogLevel.ERROR else LogLevel.INFO,
                            category = LogEventCategory.LIFECYCLE,
                            component = "HODS.DevelopmentTaskRepository",
                            eventName = "hods.operation.terminal",
                            message = "Самостоятельная операция HODS завершена: ${status.name}",
                            status = status
                        )
                    )
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Legacy task persistence remains available if a non-critical diagnostic write fails.
        }
    }
}
