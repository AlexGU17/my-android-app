package com.horchestra.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Таблица error_logs (§23). Для request_id, provider_id и model_id допускается NULL.
 * Нет жёстких внешних ключей к requests/conversations: запись сохраняется даже при
 * удалении связанного диалога (§23).
 * Индексы: по (timestamp, level) — для ротации/фильтрации выгрузки; по request_id —
 * для связи с операцией.
 */
@Entity(
    tableName = "error_logs",
    indices = [
        Index(value = ["timestamp", "level"]),
        Index(value = ["request_id"])
    ]
)
data class ErrorLogEntity(
    @PrimaryKey val id: String,
    val timestamp: Long,
    val level: String, // LogLevel enum-код
    @androidx.room.ColumnInfo(name = "error_code") val errorCode: String, // ErrorCode enum-код
    val component: String,
    @androidx.room.ColumnInfo(name = "provider_id") val providerId: String?,
    @androidx.room.ColumnInfo(name = "model_id") val modelId: String?,
    @androidx.room.ColumnInfo(name = "request_id") val requestId: String?,
    val message: String,
    @androidx.room.ColumnInfo(name = "exception_class") val exceptionClass: String?,
    @androidx.room.ColumnInfo(name = "exception_message") val exceptionMessage: String?, // уже санитизированное
    @androidx.room.ColumnInfo(name = "stack_summary") val stackSummary: String?,
    @androidx.room.ColumnInfo(name = "app_version") val appVersion: String,
    @androidx.room.ColumnInfo(name = "related_to_user_operation") val relatedToUserOperation: Boolean,
    @androidx.room.ColumnInfo(name = "operation_stage") val operationStage: String? = null,
    @androidx.room.ColumnInfo(name = "http_status") val httpStatus: Int? = null,
    @androidx.room.ColumnInfo(name = "server_code") val serverCode: String? = null,
    @androidx.room.ColumnInfo(name = "safe_server_description") val safeServerDescription: String? = null,
    @androidx.room.ColumnInfo(name = "cause_category") val causeCategory: String? = null,
    @androidx.room.ColumnInfo(name = "diagnosis_confidence") val diagnosisConfidence: String? = null,
    @androidx.room.ColumnInfo(name = "attempt_count") val attemptCount: Int? = null,
    @androidx.room.ColumnInfo(name = "duration_ms") val durationMs: Long? = null,
    @androidx.room.ColumnInfo(name = "attempt_sequence") val attemptSequence: String? = null,
    @androidx.room.ColumnInfo(name = "recommendation") val recommendation: String? = null
)
