package com.horchestra.hods.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.hods.application.RunHodsAgentExecutionUseCase
import com.horchestra.hods.data.DevelopmentAgentEntity
import com.horchestra.hods.data.DevelopmentProjectEntity
import com.horchestra.hods.data.DevelopmentTaskEntity
import com.horchestra.hods.data.DevelopmentProjectEntity
import com.horchestra.hods.data.dao.DevelopmentAgentDao
import com.horchestra.hods.data.dao.DevelopmentProjectDao
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import com.horchestra.logging.OperationContext
import com.horchestra.logging.OperationId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject

data class HodsExecutionUiState(
    val action: String = "BUILD",
    val parametersJson: String = "",
    val running: Boolean = false,
    val confirmationRequired: Boolean = false,
    val message: String? = null,
    val error: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HodsExecutionViewModel @Inject constructor(
    private val projectsDao: DevelopmentProjectDao,
    private val tasksDao: DevelopmentTaskDao,
    private val agentsDao: DevelopmentAgentDao,
    private val runExecution: RunHodsAgentExecutionUseCase
) : ViewModel() {
    val projects: StateFlow<List<DevelopmentProjectEntity>> = projectsDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val agents: StateFlow<List<DevelopmentAgentEntity>> = agentsDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _projectId = MutableStateFlow<String?>(null)
    val selectedProjectId: StateFlow<String?> = _projectId.asStateFlow()
    private val _taskId = MutableStateFlow<String?>(null)
    val selectedTaskId: StateFlow<String?> = _taskId.asStateFlow()
    private val _agentId = MutableStateFlow<String?>(null)
    val selectedAgentId: StateFlow<String?> = _agentId.asStateFlow()

    val tasks: StateFlow<List<DevelopmentTaskEntity>> = _projectId.flatMapLatest { id ->
        if (id.isNullOrBlank()) flowOf(emptyList()) else tasksDao.observeForProject(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _state = MutableStateFlow(HodsExecutionUiState())
    val state: StateFlow<HodsExecutionUiState> = _state.asStateFlow()

    fun createProject(name: String, allowedActions: Set<String>) {
        val safeName = name.trim().take(120)
        if (safeName.isBlank() || allowedActions.isEmpty()) {
            _state.value = _state.value.copy(error = "Укажите название проекта и хотя бы одно разрешённое действие")
            return
        }
        val id = UUID.randomUUID().toString()
        val timestamp = System.currentTimeMillis()
        val project = DevelopmentProjectEntity(
            id = id,
            name = safeName,
            description = "Удалённое рабочее пространство HODS Agent",
            projectType = "KOTLIN",
            workspacePath = "agent-workspace://$id",
            defaultBranch = "main",
            repositoryId = null,
            executionPolicy = JSONObject()
                .put("policy_id", id)
                .put("policy_version", "1")
                .put("allowed_actions", org.json.JSONArray(allowedActions.toList()))
                .toString(),
            createdAt = timestamp,
            updatedAt = timestamp
        )
        viewModelScope.launch {
            try {
                projectsDao.upsert(project)
                _projectId.value = project.id
                _state.value = _state.value.copy(message = "Проект создан. Создайте на Astra Linux каталог workspaces/$id", error = null)
            } catch (error: Exception) {
                _state.value = _state.value.copy(error = error.message ?: "Не удалось создать проект")
            }
        }
    }

    fun selectProject(project: DevelopmentProjectEntity) {
        _projectId.value = project.id
        _taskId.value = null
        _state.value = _state.value.copy(message = null, error = null)
    }
    fun selectTask(task: DevelopmentTaskEntity) { _taskId.value = task.id }
    fun selectAgent(agent: DevelopmentAgentEntity) { _agentId.value = agent.id }
    fun selectAction(action: String) { _state.value = _state.value.copy(action = action, error = null) }
    fun changeParameters(value: String) { _state.value = _state.value.copy(parametersJson = value, error = null) }

    fun assignAgent() {
        val taskId = _taskId.value ?: return
        val agentId = _agentId.value ?: return
        viewModelScope.launch {
            try {
                tasksDao.assignAgent(taskId, agentId, System.currentTimeMillis())
                _state.value = _state.value.copy(message = "Агент назначен задаче", error = null)
            } catch (error: Exception) {
                _state.value = _state.value.copy(error = error.message ?: "Не удалось назначить агента")
            }
        }
    }

    fun requestRun() {
        if (_state.value.action == "CODE_CHANGE") {
            _state.value = _state.value.copy(confirmationRequired = true, error = null)
        } else {
            execute(confirmed = false, approvalId = null)
        }
    }

    fun confirmCodeChange() {
        _state.value = _state.value.copy(confirmationRequired = false)
        execute(confirmed = true, approvalId = UUID.randomUUID().toString())
    }

    fun dismissConfirmation() {
        _state.value = _state.value.copy(confirmationRequired = false)
    }

    private fun execute(confirmed: Boolean, approvalId: String?) {
        val taskId = _taskId.value
        val agentId = _agentId.value
        val projectId = _projectId.value
        val current = _state.value
        if (taskId == null || agentId == null || projectId == null) {
            _state.value = current.copy(error = "Выберите проект, задачу и агента")
            return
        }
        val project = projects.value.firstOrNull { it.id == projectId }
        val task = tasks.value.firstOrNull { it.id == taskId }
        if (project == null || task == null) {
            _state.value = current.copy(error = "Выбранный проект или задача больше не доступны")
            return
        }
        val operationId = task.operationId
        if (operationId.isNullOrBlank()) {
            _state.value = current.copy(error = "У задачи отсутствует operation_id; запуск запрещён")
            return
        }
        val parameters = try {
            if (current.parametersJson.isBlank()) JSONObject() else JSONObject(current.parametersJson)
        } catch (_: Exception) {
            _state.value = current.copy(error = "Параметры должны быть корректным JSON-объектом")
            return
        }
        _state.value = current.copy(running = true, error = null, message = null)
        viewModelScope.launch {
            try {
                val result = runExecution(
                    operationContext = OperationContext(
                        operationId = OperationId.parse(operationId),
                        projectId = project.id,
                        taskId = task.id
                    ),
                    taskId = task.id,
                    agentId = agentId,
                    action = current.action,
                    parameters = parameters,
                    userConfirmed = confirmed,
                    approvalId = approvalId,
                    timeoutSeconds = 1800
                )
                _state.value = _state.value.copy(
                    running = false,
                    message = "${result.finalState}: ${result.summary}",
                    error = null
                )
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    running = false,
                    error = error.message?.take(512) ?: "Ошибка выполнения HODS"
                )
            }
        }
    }
}
