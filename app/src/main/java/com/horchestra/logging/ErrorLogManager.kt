package com.horchestra.logging

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel

/**
 * Запись журнала ошибок (§39.2). НЕ должна содержать тексты пользовательских запросов
 * и фрагменты ответов моделей (§39.3) — связь с операцией только через requestId.
 */
data class LogEntry(
    val id: String,
    val timestamp: Long,
    val level: LogLevel,
    val errorCode: ErrorCode,
    val component: String,
    val providerId: String? = null,
    val modelId: String? = null,
    val requestId: String? = null,
    val message: String,
    val exceptionClass: String? = null,
    /** Уже санитизированное сообщение исключения (без URL-параметров, заголовков, секретов). */
    val sanitizedExceptionMessage: String? = null,
    val stackSummary: String? = null,
    val appVersion: String,
    val relatedToUserOperation: Boolean
)

/**
 * Единая точка регистрации ошибок всех модулей (§39.1). Дублирующие журналы не создаются —
 * события EmbeddingHealthMonitor тоже идут через этот интерфейс.
 *
 * Запись выполняется асинхронно и не блокирует критический путь запроса (§39.4).
 * Ошибка записи не должна вызывать аварийное завершение и не должна порождать
 * рекурсивное логирование.
 */
interface ErrorLogManager {
    /** Fire-and-forget: ошибка самой записи не пробрасывается наверх (§39.4). */
    fun log(entry: LogEntry)

    suspend fun query(
        from: Long,
        to: Long,
        levels: Set<LogLevel> = setOf(LogLevel.WARNING, LogLevel.ERROR, LogLevel.CRITICAL)
    ): List<LogEntry>

    /** Ручная выгрузка по явному действию пользователя (§39.6). Секреты и тексты запросов исключены всегда. */
    suspend fun export(
        from: Long,
        to: Long,
        levels: Set<LogLevel>,
        format: ExportFormat,
        includeDebugAndTechnicalContext: Boolean = false
    ): ExportResult
}

enum class ExportFormat { JSON, TXT }

data class ExportResult(
    val fileName: String, // содержит имя приложения, версию и дату выгрузки (§39.6)
    val schemaVersion: String,
    val appVersion: String,
    val exportDateIso8601: String,
    val content: ByteArray
)

/**
 * Санитизация сообщений исключений перед записью/выгрузкой (§39.3): удаляются параметры
 * URL, значения заголовков и любые строки, совпадающие с сохранёнными секретами.
 * Если стектрейс нельзя гарантированно санитизировать — сохраняются только имя класса
 * исключения и безопасное обобщённое сообщение.
 */
interface ExceptionSanitizer {
    fun sanitizeMessage(raw: String, knownSecrets: Set<String>): String
    fun sanitizeStackSummary(raw: String): String?
}
