package com.horchestra.hods.application

import com.horchestra.hods.agent.HodsAgentClient
import com.horchestra.hods.agent.HodsAgentExecutionRequest
import com.horchestra.hods.agent.HodsAgentExecutionResult
import com.horchestra.hods.data.BuildExecutionEntity
import com.horchestra.hods.data.CodeChangeEntity
import com.horchestra.hods.data.TestExecutionEntity
import com.horchestra.hods.data.dao.DevelopmentAgentDao
import com.horchestra.hods.data.dao.DevelopmentProjectDao
import com.horchestra.hods.data.dao.DevelopmentTaskDao
import com.horchestra.hods.data.repository.HodsExecutionRecorder
import com.horchestra.hods.security.HodsAuthorizationGate
import com.horchestra.logging.OperationContext
import com.horchestra.data.AppDatabase
import com.horchestra.logging.OperationId
import com.horchestra.logging.LogEventStatus
import kotlinx.coroutines.CancellationException
import com.horchestra.security.SecurityManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * The only application-layer entry point for remote HODS code/build/test execution.
 * Authorization is durably audited before the network request. Missing policy,
 * agent, approval, or operation correlation fails closed.
 */
class RunHodsAgentExecutionUseCase @Inject constructor(
    private val database: AppDatabase,
    private val projects: DevelopmentProjectDao,
    private val tasks: DevelopmentTaskDao,
    private val agents: DevelopmentAgentDao,
    private val authorization: HodsAuthorizationGate,
    private val client: HodsAgentClient,
    private val securityManager: SecurityManager,
    private val recorder: HodsExecutionRecorder
) {
    suspend operator fun invoke(
        operationContext: OperationContext,
        taskId: String,
        agentId: String,
        action: String,
        parameters: JSONObject = JSONObject(),
        userConfirmed: Boolean = false,
        approvalId: String? = null,
        timeoutSeconds: Int = 900
    ): HodsAgentExecutionResult {
        require(action in ACTIONS) { "Unsupported HODS execution action" }
        val task = tasks.getById(taskId) ?: throw IllegalArgumentException("HODS task not found")
        val project = projects.getById(task.projectId) ?: throw IllegalArgumentException("HODS project not found")
        val agent = agents.getById(agentId) ?: throw IllegalArgumentException("HODS agent not registered")
        val suppliedOperationId = runCatching {
            OperationId.parse(operationContext.operationId.value)
        }.getOrNull()
        // The task's persisted operation_id is authoritative. If Core supplies a
        // missing/malformed/mismatched context, record the denial against the
        // task's canonical operation before rejecting the request.
        val canonicalOperationId = runCatching {
            task.operationId?.let { OperationId.parse(it) }
        }.getOrNull() ?: OperationId.parse(operationContext.operationId.value)
        val canonicalPersistedOperation = database.logEventDao().operation(canonicalOperationId.value)
        val canonicalContext = OperationContext(
            operationId = canonicalOperationId,
            traceId = canonicalPersistedOperation?.traceId ?: canonicalOperationId.value,
            parentOperationId = canonicalPersistedOperation?.parentOperationId?.let { OperationId.parse(it) },
            conversationId = canonicalPersistedOperation?.conversationId,
            projectId = project.id,
            taskId = task.id,
            requestId = canonicalPersistedOperation?.requestId
        )
        if (task.operationId.isNullOrBlank() || suppliedOperationId != canonicalOperationId ||
            runCatching { OperationId.parse(task.operationId.orEmpty()) }.isFailure) {
            authorization.recordDecision(
                operationId = canonicalOperationId,
                taskId = task.id,
                agentId = agent.id,
                action = "agent.execute.$action",
                safeParametersSummary = "typed_action=$action",
                decision = HodsAuthorizationGate.Decision.DENIED,
                safeReason = if (task.operationId.isNullOrBlank()) {
                    "У задачи отсутствует канонический operation_id"
                } else {
                    "Core OperationContext operation_id не совпадает с HODS task operation_id"
                },
                context = canonicalContext
            )
            throw IllegalArgumentException("Core OperationContext does not match HODS task operation_id")
        }
        if (operationContext.projectId != null && operationContext.projectId != project.id) {
            authorization.recordDecision(
                operationId = canonicalOperationId,
                taskId = task.id,
                agentId = agent.id,
                action = "agent.execute.$action",
                safeParametersSummary = "typed_action=$action",
                decision = HodsAuthorizationGate.Decision.DENIED,
                safeReason = "Core OperationContext project does not match HODS task project",
                context = canonicalContext
            )
            throw IllegalArgumentException("Core OperationContext project does not match HODS task project")
        }
        val operationId = canonicalOperationId
        val persistedOperation = database.logEventDao().operation(operationId.value)
        val fullContext = operationContext.copy(
            traceId = if (operationContext.traceId == operationId.value) {
                persistedOperation?.traceId ?: operationId.value
            } else operationContext.traceId,
            parentOperationId = operationContext.parentOperationId
                ?: persistedOperation?.parentOperationId?.let { OperationId.parse(it) },
            conversationId = operationContext.conversationId ?: persistedOperation?.conversationId,
            projectId = project.id,
            taskId = task.id,
            requestId = operationContext.requestId ?: persistedOperation?.requestId
        )
        require(task.assignedAgentId == agent.id) { "HODS task is not assigned to this agent" }
        require(agent.platform.equals("ASTRA_LINUX", true) || agent.platform.equals("LINUX", true)) {
            "This execution profile requires the Astra Linux agent"
        }

        val agentMetadata = runCatching { JSONObject(agent.capabilitiesJson) }.getOrNull()
        val capabilities = agentMetadata?.optJSONArray("capabilities")
            ?: runCatching { JSONArray(agent.capabilitiesJson) }.getOrElse { JSONArray() }
        require((0 until capabilities.length()).any { capabilities.optString(it) == action }) {
            "Agent does not advertise capability $action"
        }
        val baseUrl = agentMetadata?.optString("base_url").orEmpty()
        val certificatePin = agentMetadata?.optString("certificate_pin").orEmpty()
        require(baseUrl.isNotBlank() && certificatePin.isNotBlank()) {
            "HODS Agent endpoint or TLS pin is not configured"
        }
        val connection = client.connectionFor(baseUrl, agent.id, certificatePin, securityManager)
        val policy = JSONObject(project.executionPolicy)
        val allowedActions = resolveAllowedActions(policy)
        val policyAllowed = action in allowedActions
        val confirmationValid = action != "CODE_CHANGE" ||
            (userConfirmed && !approvalId.isNullOrBlank() && isUuid(approvalId))
        val allowed = policyAllowed && confirmationValid
        val decision = when {
            !allowed -> HodsAuthorizationGate.Decision.DENIED
            action == "CODE_CHANGE" -> HodsAuthorizationGate.Decision.CONFIRMED_BY_USER
            else -> HodsAuthorizationGate.Decision.ALLOWED
        }
        authorization.recordDecision(
            operationId = operationId,
            taskId = task.id,
            agentId = agent.id,
            action = "agent.execute.$action",
            safeParametersSummary = buildString { append("typed_action=$action"); approvalId?.let { append("; approval_id=$it") } },
            decision = decision,
            safeReason = when {
                !policyAllowed -> "Действие отсутствует в execution policy проекта"
                !confirmationValid -> "Для изменения кода требуется подтверждение пользователя"
                else -> "Действие разрешено execution policy; аудит записан до запуска"
            },
            context = fullContext
        )
        check(allowed) { "HODS authorization denied: $action" }

        val policySnapshot = JSONObject()
            .put("policy_id", policy.optString("policy_id").ifBlank { project.id })
            .put("policy_version", policy.optString("policy_version").ifBlank { project.updatedAt.toString() })
            .put("allowed_actions", JSONArray(allowedActions))
            .put("approval_id", if (action == "CODE_CHANGE") approvalId else JSONObject.NULL)
        val executionId = UUID.randomUUID().toString()
        val executionStartedAt = System.currentTimeMillis()
        runCatching {
            recorder.recordAgentExecutionLifecycle(
                taskId = task.id, agentId = agent.id, executionId = executionId,
                action = action, phase = "started", status = LogEventStatus.STARTED,
                context = fullContext
            )
        }
        val result = try {
            client.execute(
                connection,
                HodsAgentExecutionRequest(
                    executionId = executionId,
                    taskId = task.id,
                    projectId = project.id,
                    operationId = operationId.value,
                    traceId = fullContext.traceId,
                    parentOperationId = fullContext.parentOperationId?.value,
                    conversationId = fullContext.conversationId,
                    requestId = fullContext.requestId,
                    agentId = agent.id,
                    action = action,
                    workspaceRef = project.id,
                    parameters = parameters,
                    timeoutSeconds = timeoutSeconds.coerceIn(1, 86400),
                    policySnapshot = policySnapshot
                )
            ).also {
                agents.updateHeartbeat(agent.id, "ONLINE", System.currentTimeMillis())
            }
        } catch (cancelled: CancellationException) {
            agents.updateHeartbeat(agent.id, "OFFLINE", System.currentTimeMillis())
            runCatching {
                recorder.recordAgentExecutionLifecycle(
                    taskId = task.id, agentId = agent.id, executionId = executionId,
                    action = action, phase = "cancelled", status = LogEventStatus.CANCELLED,
                    durationMs = (System.currentTimeMillis() - executionStartedAt).coerceAtLeast(0L),
                    failureType = "CancellationException",
                    context = fullContext
                )
            }
            throw cancelled
        } catch (error: Exception) {
            agents.updateHeartbeat(agent.id, "OFFLINE", System.currentTimeMillis())
            runCatching {
                recorder.recordAgentExecutionLifecycle(
                    taskId = task.id, agentId = agent.id, executionId = executionId,
                    action = action, phase = "failed", status = LogEventStatus.FAILED,
                    durationMs = (System.currentTimeMillis() - executionStartedAt).coerceAtLeast(0L),
                    failureType = error::class.java.simpleName,
                    context = fullContext
                )
            }
            throw error
        }
        if (!(result.operationId == operationId.value &&
                result.traceId == fullContext.traceId &&
                result.parentOperationId == fullContext.parentOperationId?.value &&
                result.conversationId == fullContext.conversationId &&
                result.requestId == fullContext.requestId
        )) {
            runCatching {
                recorder.recordAgentExecutionLifecycle(
                    taskId = task.id, agentId = agent.id, executionId = executionId,
                    action = action, phase = "failed", status = LogEventStatus.FAILED,
                    durationMs = (System.currentTimeMillis() - executionStartedAt).coerceAtLeast(0L),
                    failureType = "OperationContextMismatch",
                    context = fullContext
                )
            }
            throw IllegalStateException("HODS Agent result has a mismatched or incomplete OperationContext")
        }
        try {
            persistActualResult(result, task.id, agent.id, action, parameters, fullContext)
            authorization.recordAgentExecutionResult(
                operationId = operationId,
                taskId = task.id,
                agentId = agent.id,
                action = action,
                executionId = result.executionId,
                finalState = result.finalState,
                safeSummary = result.summary,
                context = fullContext
            )
        } catch (error: Exception) {
            runCatching {
                recorder.recordAgentExecutionLifecycle(
                    taskId = task.id, agentId = agent.id, executionId = executionId,
                    action = action, phase = "failed", status = LogEventStatus.FAILED,
                    durationMs = (System.currentTimeMillis() - executionStartedAt).coerceAtLeast(0L),
                    failureType = error::class.java.simpleName,
                    context = fullContext
                )
            }
            throw error
        }
        val terminalStatus = when (result.finalState) {
            "SUCCEEDED" -> LogEventStatus.SUCCESS
            "CANCELLED" -> LogEventStatus.CANCELLED
            "REJECTED" -> LogEventStatus.REJECTED
            else -> LogEventStatus.FAILED
        }
        runCatching {
            recorder.recordAgentExecutionLifecycle(
                taskId = task.id, agentId = agent.id, executionId = executionId,
                action = action, phase = "finished", status = terminalStatus,
                durationMs = (System.currentTimeMillis() - executionStartedAt).coerceAtLeast(0L),
                context = fullContext
            )
        }
        return result
    }

    private suspend fun persistActualResult(
        result: HodsAgentExecutionResult,
        taskId: String,
        agentId: String,
        action: String,
        parameters: JSONObject,
        operationContext: OperationContext
    ) {
        val finishedAt = epoch(result.finishedAt)
        val startedAt = epoch(result.startedAt)
        when (action) {
            "CODE_CHANGE" -> {
                val files = result.metrics.optJSONArray("files")
                if (result.finalState == "SUCCEEDED" && (files == null || files.length() == 0)) {
                    throw IllegalStateException("Agent omitted actual changed-file results")
                }
                val changes = (0 until (files?.length() ?: 0)).map { index ->
                    val file = files!!.getJSONObject(index)
                    val path = file.getString("path")
                    val changeType = file.getString("change_type")
                    require(path.isNotBlank() && changeType in setOf("ADD", "MODIFY", "DELETE")) {
                        "Agent returned an invalid changed-file record"
                    }
                    CodeChangeEntity(
                        id = UUID.randomUUID().toString(),
                        taskId = taskId,
                        filePath = path,
                        changeType = changeType,
                        diff = file.optString("diff").take(32768),
                        // Applying a patch is not the same as validating it with a build/test.
                        validationStatus = "PENDING",
                        createdAt = finishedAt
                    )
                }
                recorder.recordCodeChanges(changes, operationContext)
            }
            "BUILD" -> recorder.recordBuild(
                BuildExecutionEntity(
                    id = result.executionId,
                    taskId = taskId,
                    agentId = agentId,
                    command = "./gradlew --no-daemon --offline assembleDebug",
                    exitCode = result.exitCode,
                    status = buildStatus(result.finalState),
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    logReference = result.metrics.optString("log_reference").takeIf { it.isNotBlank() }
                ),
                operationContext
            )
            "TEST" -> {
                val buildId = parameters.optString("build_execution_id")
                require(buildId.isNotBlank()) { "TEST requires build_execution_id of a recorded build" }
                require(
                    result.metrics.has("total_tests") &&
                        result.metrics.has("passed_tests") &&
                        result.metrics.has("failed_tests") &&
                        result.metrics.has("skipped_tests")
                ) { "Agent omitted parsed test report counts" }
                val total = result.metrics.optInt("total_tests", -1)
                val passed = result.metrics.optInt("passed_tests", -1)
                val failed = result.metrics.optInt("failed_tests", -1)
                val skipped = result.metrics.optInt("skipped_tests", -1)
                require(total > 0 && passed >= 0 && failed >= 0 && skipped >= 0 &&
                    total == passed + failed + skipped) {
                    "Agent returned inconsistent test report counts"
                }
                recorder.recordTest(
                    buildId,
                    TestExecutionEntity(
                        id = result.executionId,
                        buildId = buildId,
                        testFramework = "Gradle/JUnit XML",
                        totalTests = total,
                        passedTests = passed,
                        failedTests = failed,
                        skippedTests = skipped,
                        resultReference = result.metrics.optString("log_reference").takeIf { it.isNotBlank() }
                    ),
                    operationContext
                )
            }
        }
    }

    private fun resolveAllowedActions(policy: JSONObject): List<String> {
        val explicit = policy.optJSONArray("allowed_actions")
        if (explicit != null) {
            return (0 until explicit.length()).mapNotNull { index ->
                when (explicit.optString(index)) {
                    "READ" -> "WORKSPACE_INSPECT"
                    "EDIT" -> "CODE_CHANGE"
                    "WORKSPACE_INSPECT", "CODE_CHANGE", "BUILD", "TEST" -> explicit.optString(index)
                    else -> null
                }
            }.distinct()
        }
        val levels = policy.optJSONObject("permissions") ?: policy
        return buildList {
            if (levels.optBoolean("READ", false)) add("WORKSPACE_INSPECT")
            if (levels.optBoolean("EDIT", false)) add("CODE_CHANGE")
            if (levels.optBoolean("BUILD", false)) add("BUILD")
            if (levels.optBoolean("TEST", false)) add("TEST")
        }
    }

    private fun buildStatus(state: String): String = when (state) {
        "SUCCEEDED" -> "SUCCESS"
        "TIMED_OUT" -> "TIMEOUT"
        "CANCELLED" -> "CANCELLED"
        else -> "FAILED"
    }

    private fun epoch(value: String): Long = Instant.parse(value).toEpochMilli()
    private fun isUuid(value: String): Boolean = runCatching { UUID.fromString(value) }.isSuccess

    private companion object {
        val ACTIONS = setOf("WORKSPACE_INSPECT", "CODE_CHANGE", "BUILD", "TEST")
    }
}
