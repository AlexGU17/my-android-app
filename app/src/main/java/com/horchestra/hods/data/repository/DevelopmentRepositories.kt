package com.horchestra.hods.data.repository

import com.horchestra.hods.data.DevelopmentProjectEntity
import com.horchestra.hods.data.DevelopmentTaskEntity
import com.horchestra.hods.data.dao.DevelopmentProjectDao
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import kotlinx.coroutines.flow.Flow
import java.util.UUID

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
        executionMode: String
    ): DevelopmentTaskEntity

    suspend fun updateStatus(id: String, status: String)
    suspend fun assignAgent(id: String, agentId: String?)
}

class DefaultDevelopmentTaskRepository(
    private val dao: DevelopmentTaskDao
) : DevelopmentTaskRepository {

    override fun observeForProject(projectId: String): Flow<List<DevelopmentTaskEntity>> = dao.observeForProject(projectId)
    override suspend fun getById(id: String): DevelopmentTaskEntity? = dao.getById(id)

    override suspend fun createTask(
        projectId: String,
        parentTaskId: String?,
        title: String,
        description: String,
        priority: Int,
        executionMode: String
    ): DevelopmentTaskEntity {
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
            updatedAt = now
        )
        dao.upsert(entity)
        return entity
    }

    override suspend fun updateStatus(id: String, status: String) =
        dao.updateStatus(id, status, System.currentTimeMillis())

    override suspend fun assignAgent(id: String, agentId: String?) =
        dao.assignAgent(id, agentId, System.currentTimeMillis())
}
