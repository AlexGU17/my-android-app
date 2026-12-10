package com.horchestra.logging

import android.content.Context
import androidx.room.Room
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel

/** Daily maintenance; defaults are 30 days and 10 MiB. */
class ErrorLogRetentionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val prefs = applicationContext.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val days = prefs.getInt("retention_days", 30).coerceIn(1, 365)
        val maxBytes = prefs.getLong("retention_max_bytes", 10L * 1024L * 1024L).coerceIn(256L * 1024L, 100L * 1024L * 1024L)
        val db = Room.databaseBuilder(applicationContext, AppDatabase::class.java, "h-orchestra.db").build()
        try {
            val dao = db.errorLogDao()
            dao.deleteOlderThan(System.currentTimeMillis() - days * 86_400_000L)
            var size = dao.estimatedTotalBytes()
            val priority = listOf(LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARNING, LogLevel.ERROR, LogLevel.CRITICAL).map { it.name }
            var index = 0
            while (size > maxBytes && index < priority.size) {
                val ids = dao.getOldestIdsByLevels(listOf(priority[index]), 100)
                if (ids.isEmpty()) index++ else dao.deleteByIds(ids)
                size = dao.estimatedTotalBytes()
            }
        } finally { db.close() }
        Result.success()
    } catch (_: Exception) { Result.retry() }
}