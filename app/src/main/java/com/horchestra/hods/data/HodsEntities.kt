package com.horchestra.hods.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room-сущности HODS (§10). Как и в основной схеме H-Orchestra (data/CoreEntities.kt),
 * enum-подобные поля (status, changeType, providerType и т.п.) хранятся как
 * String с .name/.valueOf в слое репозитория — не TypeConverter'ы, для
 * единообразия со всем остальным проектом.
 *
 * §10: "Все сущности должны иметь миграции Room. Деструктивные миграции без
 * сохранения данных запрещены." Эта схема, как и основная (см. KDoc
 * data/AppDatabase.kt), ещё не поставлялась пользователям — версия входит в
 * версию 1 AppDatabase напрямую, миграции начнутся с первого релиза.
 */

@Entity(tableName = "development_projects")
data class DevelopmentProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String?,
    @ColumnInfo(name = "project_type") val projectType: String, // языки §6.2: KOTLIN/JAVA/PYTHON/... /UNKNOWN
    @ColumnInfo(name = "workspace_path") val workspacePath: String,
    @ColumnInfo(name = "default_branch") val defaultBranch: String,
    @ColumnInfo(name = "repository_id") val repositoryId: String?, // ссылка на GitConnectionEntity.id + репозиторий внутри него
    @ColumnInfo(name = "execution_policy") val executionPolicy: String, // JSON: разрешённые уровни §12.2 (READ/EDIT/BUILD/TEST/GIT_WRITE/PULL_REQUEST/RELEASE)
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(tableName = "git_connections")
data class GitConnectionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "provider_type") val providerType: String, // GitPlatformType.name
    @ColumnInfo(name = "server_url") val serverUrl: String,
    @ColumnInfo(name = "account_name") val accountName: String?,
    /** Указывает на SecretStore (HodsSecrets.tokenSecretId(id)) — сам токен сюда никогда не попадает (§7.6, §12.5). */
    @ColumnInfo(name = "credential_reference") val credentialReference: String,
    @ColumnInfo(name = "permissions_json") val permissionsJson: String?,
    @ColumnInfo(name = "connection_status") val connectionStatus: String
)

@Entity(
    tableName = "development_tasks",
    indices = [Index("project_id"), Index("parent_task_id"), Index("operation_id")]
)
data class DevelopmentTaskEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "project_id") val projectId: String,
    @ColumnInfo(name = "parent_task_id") val parentTaskId: String?,
    val title: String,
    val description: String,
    val status: String, // PENDING/PLANNING/IN_PROGRESS/WAITING_APPROVAL/COMPLETED/FAILED/CANCELLED
    val priority: Int,
    @ColumnInfo(name = "assigned_agent_id") val assignedAgentId: String?,
    @ColumnInfo(name = "execution_mode") val executionMode: String, // SEQUENTIAL/PARALLEL (§6.3)
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "operation_id") val operationId: String? = null
)

@Entity(tableName = "development_agents")
data class DevelopmentAgentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "agent_type") val agentType: String, // ARCHITECT/PLANNER/DEVELOPER/TEST/DEBUG/REVIEWER/DOCUMENTATION/RELEASE (§8.1)
    @ColumnInfo(name = "runtime_id") val runtimeId: String, // идентификатор экземпляра Local/Server Agent
    val platform: String, // LINUX/WINDOWS/ANDROID
    @ColumnInfo(name = "capabilities_json") val capabilitiesJson: String, // доступные SDK/компиляторы — результат инвентаризации (§14)
    val status: String, // ONLINE/OFFLINE/BUSY
    @ColumnInfo(name = "last_heartbeat") val lastHeartbeat: Long
)

@Entity(
    tableName = "workspace_snapshots",
    indices = [Index("project_id"), Index("task_id")]
)
data class WorkspaceSnapshotEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "project_id") val projectId: String,
    @ColumnInfo(name = "task_id") val taskId: String?,
    @ColumnInfo(name = "git_commit") val gitCommit: String?,
    @ColumnInfo(name = "branch_name") val branchName: String,
    @ColumnInfo(name = "snapshot_path") val snapshotPath: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(
    tableName = "code_changes",
    indices = [Index("task_id")]
)
data class CodeChangeEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "change_type") val changeType: String, // FileChangeType.name (ADD/MODIFY/DELETE)
    val diff: String,
    @ColumnInfo(name = "validation_status") val validationStatus: String, // PENDING/VALIDATED/REJECTED
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(
    tableName = "build_executions",
    indices = [Index("task_id")]
)
data class BuildExecutionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "agent_id") val agentId: String,
    val command: String,
    @ColumnInfo(name = "exit_code") val exitCode: Int?, // null — ещё выполняется/прервано (§2.9: "нельзя считать сборку успешной, если фактически не выполнялась")
    val status: String, // QUEUED/RUNNING/SUCCESS/FAILED/CANCELLED/TIMEOUT
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long?,
    @ColumnInfo(name = "log_reference") val logReference: String?
)

@Entity(
    tableName = "test_executions",
    indices = [Index("build_id")]
)
data class TestExecutionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "build_id") val buildId: String,
    @ColumnInfo(name = "test_framework") val testFramework: String,
    @ColumnInfo(name = "total_tests") val totalTests: Int,
    @ColumnInfo(name = "passed_tests") val passedTests: Int,
    @ColumnInfo(name = "failed_tests") val failedTests: Int,
    @ColumnInfo(name = "skipped_tests") val skippedTests: Int,
    @ColumnInfo(name = "result_reference") val resultReference: String?
)

@Entity(
    tableName = "pull_requests",
    indices = [Index("task_id")]
)
data class PullRequestEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    val provider: String, // GitPlatformType.name
    val repository: String, // fullName
    @ColumnInfo(name = "source_branch") val sourceBranch: String,
    @ColumnInfo(name = "target_branch") val targetBranch: String,
    @ColumnInfo(name = "external_url") val externalUrl: String,
    val status: String, // OPEN/MERGED/CLOSED
    @ColumnInfo(name = "created_at") val createdAt: Long
)

/**
 * Аудит действий агентов (§8.2, §12.3, §17.2). Как и error_logs в основной
 * схеме — отдельная таблица без жёстких внешних ключей к task/agent, чтобы
 * запись аудита не исчезала при удалении связанной задачи.
 */
@Entity(
    tableName = "agent_audit",
    indices = [Index("task_id"), Index("timestamp"), Index("operation_id")]
)
data class AgentAuditEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String?,
    @ColumnInfo(name = "agent_id") val agentId: String?,
    val operation: String,
    @ColumnInfo(name = "parameters_summary") val parametersSummary: String?, // краткое описание, НЕ секреты (§12.5)
    @ColumnInfo(name = "authorization_decision") val authorizationDecision: String, // ALLOWED/DENIED/REQUIRES_CONFIRMATION/CONFIRMED_BY_USER
    @ColumnInfo(name = "execution_result") val executionResult: String?,
    val timestamp: Long,
    @ColumnInfo(name = "operation_id") val operationId: String? = null,
    @ColumnInfo(name = "event_id") val eventId: String? = null
)
