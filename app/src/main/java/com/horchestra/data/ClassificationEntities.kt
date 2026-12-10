package com.horchestra.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Таблица classification_results (§23).
 * semantic_score хранит калиброванную S_cal_c основной категории (НЕ сырой S_c).
 * hybrid_score хранит H_c основной категории; если HYBRID не применял семантический
 * вклад — хранится лексический балл основной категории; если категория не определена — NULL.
 * prototype_set_version/calibration_version фиксируют версии РЕАЛЬНО использованных
 * ресурсов; NULL, если семантическая классификация не выполнялась/калибровка не применялась.
 */
@Entity(tableName = "classification_results")
data class ClassificationResultEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "primary_category") val primaryCategory: String,
    @ColumnInfo(name = "lexical_score") val lexicalScore: Double?,
    @ColumnInfo(name = "semantic_score") val semanticScore: Double?, // S_cal_c основной категории
    @ColumnInfo(name = "hybrid_score") val hybridScore: Double?, // H_c, либо лексический fallback
    @ColumnInfo(name = "semantic_confidence") val semanticConfidence: String?,
    @ColumnInfo(name = "semantic_status") val semanticStatus: String?, // SemanticStatus enum-код
    @ColumnInfo(name = "embedding_model_id") val embeddingModelId: String?,
    @ColumnInfo(name = "embedding_model_version") val embeddingModelVersion: String?,
    @ColumnInfo(name = "prototype_set_version") val prototypeSetVersion: String?,
    @ColumnInfo(name = "calibration_version") val calibrationVersion: String?,
    /**
     * true, если оба классификатора доступны и выбрали разные известные категории,
     * либо один вернул unknown, а другой — известную категорию. Если оба вернули
     * unknown, или один недоступен — false (причина недоступности — отдельно).
     */
    @ColumnInfo(name = "classifiers_disagree", defaultValue = "0")
    val classifiersDisagree: Boolean
)

/**
 * Таблица routing_decisions (§23). semantic_override=true только при фактической
 * замене lexical unknown/LOW на семантическую категорию по §9.5; иначе false.
 */
@Entity(tableName = "routing_decisions")
data class RoutingDecisionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    @ColumnInfo(name = "routing_mode") val routingMode: String, // RouteMode enum-код
    @ColumnInfo(name = "lexical_available") val lexicalAvailable: Boolean,
    @ColumnInfo(name = "semantic_available") val semanticAvailable: Boolean,
    @ColumnInfo(name = "fallback_used") val fallbackUsed: Boolean,
    @ColumnInfo(name = "fallback_reason") val fallbackReason: String?, // FallbackReason enum-код, nullable
    @ColumnInfo(name = "semantic_override", defaultValue = "0")
    val semanticOverride: Boolean
)
