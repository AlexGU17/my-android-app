package com.horchestra

import android.app.Application
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.horchestra.embedding.model.EmbeddingRuntimeEntryPoint
import com.horchestra.logging.ErrorLogRetentionWorker
import com.horchestra.data.AppDatabase
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import com.horchestra.domain.LogLevel
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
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
                    applicationContext, LoggingEntryPoint::class.java
                )
                val logging = entryPoint.centralLoggingManager()
                val operation = OperationContext.newSystemOperation()
                logging.emit(LogEvent(
                    operationId = operation.operationId,
                    traceId = operation.traceId,
                    level = LogLevel.INFO,
                    category = LogEventCategory.LIFECYCLE,
                    component = "SystemLogger",
                    eventName = "system.application.started",
                    message = "H-Orchestra application process started",
                    status = LogEventStatus.SUCCESS,
                    attributes = mapOf(
                        "process_id" to android.os.Process.myPid().toString(),
                        "android_sdk" to android.os.Build.VERSION.SDK_INT.toString(),
                        "process_cpu_ms" to android.os.Process.getElapsedCpuTime().toString()
                    )
                ))
                val schemaVersion = entryPoint.appDatabase().openHelper.readableDatabase.version
                logging.emit(LogEvent(
                    operationId = operation.operationId,
                    traceId = operation.traceId,
                    level = LogLevel.INFO,
                    category = LogEventCategory.STORAGE,
                    component = "DatabaseLogger",
                    eventName = "database.opened",
                    message = "H-Orchestra Room database opened",
                    status = LogEventStatus.SUCCESS,
                    attributes = mapOf(
                        "schema_version" to schemaVersion.toString(),
                        "database_name" to "h-orchestra.db",
                        "process_id" to android.os.Process.myPid().toString()
                    )
                ))
            }.onFailure {
                Log.e(TAG, "Unable to record application startup", it)
            }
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

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LoggingEntryPoint {
    fun centralLoggingManager(): CentralLoggingManager
    fun appDatabase(): AppDatabase
}
