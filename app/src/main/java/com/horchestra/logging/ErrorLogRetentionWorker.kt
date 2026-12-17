package com.horchestra.logging

import android.content.Context
import androidx.room.Room
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.horchestra.data.AppDatabase
import com.horchestra.di.DatabaseModule
import com.horchestra.domain.LogLevel
import com.horchestra.logging.mechanisms.LogRetentionCoordinator

/** Daily maintenance; defaults are 30 days and 10 MiB. */
class ErrorLogRetentionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val prefs = applicationContext.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val days = prefs.getInt("retention_days", 30).coerceIn(1, 365)
        val maxBytes = prefs.getLong("retention_max_bytes", 10L * 1024L * 1024L).coerceIn(256L * 1024L, 100L * 1024L * 1024L)
        val db = Room.databaseBuilder(applicationContext, AppDatabase::class.java, "h-orchestra.db")
            .addMigrations(
                DatabaseModule.MIGRATION_1_2, DatabaseModule.MIGRATION_2_3,
                DatabaseModule.MIGRATION_3_4, DatabaseModule.MIGRATION_4_5,
                DatabaseModule.MIGRATION_5_6
            )
            .build()
        try {
            val dao = db.errorLogDao()
            dao.deleteOlderThan(System.currentTimeMillis() - days * 86_400_000L)
            val eventDao = db.logEventDao()
            val now = System.currentTimeMillis()
            val retentionAgeMs = days * 86_400_000L
            // The coordinator owns canonical log_events/log_operations age retention;
            // this worker continues to enforce the combined byte budget for both stores.
            LogRetentionCoordinator(eventDao).prune(
                nowMillis = now,
                maxAgeMillis = retentionAgeMs,
                maxEvents = Long.MAX_VALUE
            )
            var eventSize = eventDao.estimatedBytes()
            var errorSize = dao.estimatedTotalBytes()
            val priority = listOf(LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARNING, LogLevel.ERROR).map { it.name }
            for (level in priority) {
                while (eventSize + errorSize > maxBytes) {
                    val errorIds = dao.getOldestIdsByLevels(listOf(level), 100)
                    val eventIds = eventDao.oldestEventIdsByLevels(listOf(level), 100)
                    if (errorIds.isEmpty() && eventIds.isEmpty()) break
                    if (errorIds.isNotEmpty()) dao.deleteByIds(errorIds)
                    if (eventIds.isNotEmpty()) eventDao.deleteEventsByIds(eventIds)
                    errorSize = dao.estimatedTotalBytes()
                    eventSize = eventDao.estimatedBytes()
                }
                if (eventSize + errorSize <= maxBytes) break
            }
            eventDao.recalculateOperationEventCounts()
        } finally { db.close() }
        Result.success()
    } catch (_: Exception) { Result.retry() }
}