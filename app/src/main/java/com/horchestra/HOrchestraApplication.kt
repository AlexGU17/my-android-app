package com.horchestra

import android.app.Application
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.horchestra.embedding.model.EmbeddingRuntimeEntryPoint
import com.horchestra.logging.ErrorLogRetentionWorker
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

@HiltAndroidApp
class HOrchestraApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            runCatching {
                val entryPoint = EntryPointAccessors.fromApplication(
                    applicationContext,
                    EmbeddingRuntimeEntryPoint::class.java
                )
                entryPoint.embeddingModelBootstrapper().restoreLastModel()
            }.onFailure {
                Log.e(TAG, "Startup embedding model restoration failed", it)
            }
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
            }.onFailure {
                Log.e(TAG, "Unable to schedule error log retention worker", it)
            }
        }
    }

    private companion object {
        const val TAG = "HOrchestraApplication"
    }
}
