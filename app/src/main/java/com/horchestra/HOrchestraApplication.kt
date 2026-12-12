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

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()

        // Keep Application startup lightweight. Model restoration and WorkManager
        // initialization both run off the main thread to avoid startup ANRs on
        // slower devices and software-emulated Android instrumentation runners.
        applicationScope.launch {
            runCatching { embeddingModelBootstrapper.restoreLastModel() }
            runCatching {
                val request = PeriodicWorkRequestBuilder<ErrorLogRetentionWorker>(
                    1,
                    TimeUnit.DAYS
                ).build()
                WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
                    "h-orchestra-error-log-retention",
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }
    }
}
