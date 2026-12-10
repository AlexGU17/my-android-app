package com.horchestra

import android.app.Application
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import com.horchestra.embedding.model.EmbeddingModelBootstrapper
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import androidx.work.WorkManager
import com.horchestra.logging.ErrorLogRetentionWorker
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.TimeUnit

@HiltAndroidApp
class HOrchestraApplication : Application() {
    @Inject lateinit var embeddingModelBootstrapper: EmbeddingModelBootstrapper
    override fun onCreate() {
        super.onCreate()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { embeddingModelBootstrapper.restoreLastModel() }
        }
        val request = PeriodicWorkRequestBuilder<ErrorLogRetentionWorker>(1, TimeUnit.DAYS).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "h-orchestra-error-log-retention",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}