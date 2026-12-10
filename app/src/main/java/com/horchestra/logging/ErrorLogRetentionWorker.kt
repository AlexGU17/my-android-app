package com.horchestra.logging

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.room.Room
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel

/** Daily maintenance. Defaults: 30 days and 10 MiB; user settings are stored in app preferences. */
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
            if (size > maxBytes) {
                val lowPriority = listOf(LogLevel.DEBUG.name, LogLevel.INFO.name, LogLevel.WARNING.name)
                while (size > maxBytes) {
                    val ids = dao.getOldestIdsByLevels(lowPriority, 100)
                    if (ids.isEmpty()) break
                    dao.deleteByIds(ids)
                    size = dao.estimatedTotalBytes()
                }
            }
        } finally { db.close() }
        Result.success()
    } catch (_: Exception) { Result.retry() }
}
