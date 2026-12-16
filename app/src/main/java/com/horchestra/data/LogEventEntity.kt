package com.horchestra.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "log_events",
    indices = [
        Index(value = ["operation_id", "timestamp"]),
        Index(value = ["trace_id", "timestamp"]),
        Index(value = ["category", "timestamp"]),
        Index(value = ["component", "timestamp"]),
        Index(value = ["level", "timestamp"]),
        Index(value = ["task_id"]),
        Index(value = ["parent_operation_id"])
    ]
)
data class LogEventEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    @ColumnInfo(name = "operation_id") val operationId: String,
    val timestamp: Long,
    val level: String,
    val category: String,
    val component: String,
    @ColumnInfo(name = "event_name") val eventName: String,
    val message: String,
    val status: String,
    @ColumnInfo(name = "parent_event_id") val parentEventId: String?,
    @ColumnInfo(name = "parent_operation_id") val parentOperationId: String?,
    @ColumnInfo(name = "trace_id") val traceId: String,
    @ColumnInfo(name = "span_id") val spanId: String?,
    @ColumnInfo(name = "request_id") val requestId: String?,
    @ColumnInfo(name = "conversation_id") val conversationId: String?,
    @ColumnInfo(name = "project_id") val projectId: String?,
    @ColumnInfo(name = "task_id") val taskId: String?,
    @ColumnInfo(name = "agent_id") val agentId: String?,
    @ColumnInfo(name = "provider_id") val providerId: String?,
    @ColumnInfo(name = "model_id") val modelId: String?,
    @ColumnInfo(name = "build_id") val buildId: String?,
    @ColumnInfo(name = "test_execution_id") val testExecutionId: String?,
    @ColumnInfo(name = "git_operation_id") val gitOperationId: String?,
    @ColumnInfo(name = "duration_ms") val durationMs: Long?,
    @ColumnInfo(name = "error_code") val errorCode: String?,
    @ColumnInfo(name = "exception_class") val exceptionClass: String?,
    @ColumnInfo(name = "operation_stage") val operationStage: String?,
    @ColumnInfo(name = "attributes_json") val attributesJson: String,
    @ColumnInfo(name = "schema_version") val schemaVersion: Int
)

@Entity(
    tableName = "log_operations",
    indices = [
        Index(value = ["started_at"]),
        Index(value = ["status", "updated_at"]),
        Index(value = ["trace_id"]),
        Index(value = ["task_id"])
    ]
)
data class LogOperationEntity(
    @PrimaryKey @ColumnInfo(name = "operation_id") val operationId: String,
    @ColumnInfo(name = "trace_id") val traceId: String,
    @ColumnInfo(name = "parent_operation_id") val parentOperationId: String?,
    @ColumnInfo(name = "conversation_id") val conversationId: String?,
    @ColumnInfo(name = "project_id") val projectId: String?,
    @ColumnInfo(name = "task_id") val taskId: String?,
    @ColumnInfo(name = "request_id") val requestId: String?,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long?,
    val status: String,
    @ColumnInfo(name = "last_component") val lastComponent: String?,
    @ColumnInfo(name = "last_event_name") val lastEventName: String?,
    @ColumnInfo(name = "event_count") val eventCount: Long
)
