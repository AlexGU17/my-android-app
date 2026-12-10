package com.horchestra.logging

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel

data class LogEntry(
    val id: String, val timestamp: Long, val level: LogLevel, val errorCode: ErrorCode,
    val component: String, val providerId: String? = null, val modelId: String? = null,
    val requestId: String? = null, val message: String, val exceptionClass: String? = null,
    val sanitizedExceptionMessage: String? = null, val stackSummary: String? = null,
    val appVersion: String, val relatedToUserOperation: Boolean
)

interface ErrorLogManager {
    fun log(entry: LogEntry)
    suspend fun query(
        from: Long, to: Long,
        levels: Set<LogLevel> = setOf(LogLevel.WARNING, LogLevel.ERROR, LogLevel.CRITICAL),
        component: String? = null, providerId: String? = null
    ): List<LogEntry>
    suspend fun components(): List<String>
    suspend fun providers(): List<String>
    suspend fun clear(): Int
    suspend fun export(
        from: Long, to: Long, levels: Set<LogLevel>, format: ExportFormat,
        includeDebugAndTechnicalContext: Boolean = false,
        component: String? = null, providerId: String? = null
    ): ExportResult
}

enum class ExportFormat { JSON, TXT }

data class ExportResult(
    val fileName: String, val schemaVersion: String, val appVersion: String,
    val exportDateIso8601: String, val content: ByteArray
)

interface ExceptionSanitizer {
    fun sanitizeMessage(raw: String, knownSecrets: Set<String>): String
    fun sanitizeStackSummary(raw: String): String?
}
