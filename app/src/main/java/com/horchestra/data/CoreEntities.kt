package com.horchestra.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// Полный список таблиц Room (§23):
// conversations, requests, providers, models, model_responses, routing_decisions,
// classification_results, complexity_scores, model_claims, claim_conflicts,
// numeric_checks, judge_results, usage_records, quality_reports, audit_logs, error_logs.
// routing_decisions / classification_results / error_logs см. отдельные файлы.

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val title: String?,
    // Диалоги — не удаляются автоматически (§24); архивация — отдельный статус,
    // не являющийся удалением (добавлено по явному запросу пользователя: "отдельные
    // чаты" с архивацией и экспортом — сверх базового перечня §23).
    @ColumnInfo(name = "archived", defaultValue = "0") val archived: Boolean = false,
    @ColumnInfo(name = "archived_at") val archivedAt: Long? = null,
    @ColumnInfo(name = "is_pinned", defaultValue = "0") val isPinned: Boolean = false,
    @ColumnInfo(name = "project_id") val projectId: String? = null
)

@Entity(
    tableName = "requests",
    indices = [Index(value = ["conversation_id", "created_at"])]
)
data class RequestEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    // Текст запроса хранится в этой таблице (НЕ в error_logs, §39.3). Поле было
    // пропущено в черновике схемы — OrchestrationRepository.saveRequest уже
    // принимал query, но Entity его не хранила; исправлено здесь.
    val query: String
)

@Entity(tableName = "providers")
data class ProviderEntity(
    @PrimaryKey @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    val endpoint: String,
    @ColumnInfo(name = "auth_type") val authType: String,
    @ColumnInfo(name = "connection_state") val connectionState: String,
    @ColumnInfo(name = "metadata_json") val metadataJson: String? = null
    // API-ключи хранятся отдельно через SecurityManager/Keystore, не в этой таблице (§25).
)

@Entity(
    tableName = "models",
    indices = [Index(value = ["provider_id"])]
)
data class ModelEntity(
    @PrimaryKey @ColumnInfo(name = "model_key") val modelKey: String, // providerId:modelId
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "display_name") val displayName: String
)

@Entity(tableName = "model_responses")
data class ModelResponseEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    val status: String, // ResponseStatus enum-код
    @ColumnInfo(name = "raw_text") val rawText: String?, // исходный ответ — отдельно от нормализованного (§14)
    @ColumnInfo(name = "normalized_text") val normalizedText: String?,
    @ColumnInfo(name = "input_tokens") val inputTokens: Int?,
    @ColumnInfo(name = "output_tokens") val outputTokens: Int?,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long?
    // Хранится 90 дней (§24); удаление исходных ответов не удаляет историю диалога.
)

@Entity(tableName = "complexity_scores")
data class ComplexityScoreEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    val score: Double, // C
    @ColumnInfo(name = "uses_extended_route") val usesExtendedRoute: Boolean
)

@Entity(tableName = "model_claims")
data class ModelClaimEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    val text: String,
    val position: Int, // позиция в исходном ответе
    val category: String?
)

@Entity(tableName = "claim_conflicts")
data class ClaimConflictEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "claim_a_id") val claimAId: String,
    @ColumnInfo(name = "claim_b_id") val claimBId: String,
    val status: String // ConflictStatus enum-код
)

@Entity(tableName = "numeric_checks")
data class NumericCheckEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "claim_a_id") val claimAId: String,
    @ColumnInfo(name = "claim_b_id") val claimBId: String,
    val status: String, // NumericStatus enum-код
    @ColumnInfo(name = "relative_diff") val relativeDiff: Double?
)

@Entity(tableName = "judge_results")
data class JudgeResultEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "judge_provider_id") val judgeProviderId: String,
    @ColumnInfo(name = "judge_model_id") val judgeModelId: String,
    val verdict: String,
    @ColumnInfo(name = "matches_participant", defaultValue = "0")
    val matchesParticipant: Boolean // совпадение арбитра с участником отмечается предупреждением (§20)
)

@Entity(tableName = "usage_records")
data class UsageRecordEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "input_tokens") val inputTokens: Int?, // null — неизвестно (§22)
    @ColumnInfo(name = "output_tokens") val outputTokens: Int?,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long?,
    val status: String
    // Хранится 180 дней (§24). Полноценный биллинг не реализуется (§22).
)

@Entity(tableName = "quality_reports")
data class QualityReportEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "final_response") val finalResponse: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
    // Хранится 90 дней (§24); итоговый ответ сохраняется отдельно как часть истории диалога.
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val timestamp: Long,
    val action: String, // например: изменение настроек, добавление провайдера, импорт модели (§39.7)
    val details: String?
)
