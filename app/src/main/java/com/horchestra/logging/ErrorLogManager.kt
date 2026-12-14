package com.horchestra.logging

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel

data class LogEntry(
    val id: String, val timestamp: Long, val level: LogLevel, val errorCode: ErrorCode,
    val component: String, val providerId: String? = null, val modelId: String? = null,
    val requestId: String? = null, val message: String, val exceptionClass: String? = null,
    val sanitizedExceptionMessage: String? = null, val stackSummary: String? = null,
    val appVersion: String, val relatedToUserOperation: Boolean,
    val operationStage: String? = null, val httpStatus: Int? = null,
    val serverCode: String? = null, val safeServerDescription: String? = null,
    val causeCategory: String? = null, val diagnosisConfidence: String? = null,
    val attemptCount: Int? = null, val durationMs: Long? = null,
    val attemptSequence: String? = null, val recommendation: String? = null
)

interface ErrorLogManager {
    fun log(entry: LogEntry)
    /** Persists a user-critical event before the caller proceeds with navigation. */
    suspend fun logAndAwait(entry: LogEntry) { log(entry) }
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
