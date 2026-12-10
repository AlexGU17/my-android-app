package com.horchestra.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Плоская, хронологическая история одного чата — то, что реально показывается
 * пользователю и экспортируется в файл. Это ДОПОЛНЕНИЕ сверх перечня 16 таблиц
 * из §23: там сам текст диалога размазан по requests.query и
 * quality_reports.final_response, что неудобно для UI и экспорта (нужен JOIN +
 * сортировка + интерливинг ролей). Добавлено по явному запросу пользователя
 * ("отдельные чаты" с архивацией и выгрузкой в Word/Excel) — НЕ дублирует
 * данные для анализа (claims/conflicts/usage и т.д. остаются только в своих
 * таблицах), а служит исключительно читаемым представлением переписки.
 *
 * role: "user" | "assistant" — простая строка, а не enum-таблица, т.к. ролей
 * ровно две и расширение не предполагается (в отличие от ErrorCode/ConflictStatus
 * и т.п., которые уже зафиксированы как Kotlin enum в domain/ErrorCode.kt).
 */
@Entity(
    tableName = "conversation_messages",
    indices = [Index(value = ["conversation_id", "created_at"])]
)
data class ConversationMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    /** Связывает сообщение с операцией Orchestrator'а (requests.id) — nullable на
     * случай служебных сообщений без соответствующего запроса к LLM. */
    @ColumnInfo(name = "request_id") val requestId: String?,
    val role: String,
    val content: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)
