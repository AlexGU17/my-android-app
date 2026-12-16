package com.horchestra

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Точка инициализации приложения. Здесь же (на следующих этапах) планируется:
 * - периодическая задача WorkManager для RetentionManager (§24) и ротации error_logs (§39.5),
 * - фоновый прогрев локальной embedding-модели без блокировки главного экрана (§9.1).
 */
@HiltAndroidApp
class HOrchestraApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // TODO: WorkManager.getInstance(this).enqueueUniquePeriodicWork(... RetentionWorker ...)
    }
}
