package com.horchestra.embedding.model

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.embedding.api.EmbeddingModelDescriptor
import com.horchestra.embedding.local.EmbeddingRuntime
import com.horchestra.embedding.local.LocalEmbeddingProvider
import com.horchestra.embedding.local.LocalModelLoader
import com.horchestra.embedding.local.LocalModelManifest
import com.horchestra.embedding.local.LocalModelValidationResult
import com.horchestra.embedding.local.RuntimeFactory
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.LogEntry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException

sealed class ImportResult {
    data class Success(val manifest: LocalModelManifest) : ImportResult()
    /** §36: пакет отклонён, предыдущая модель НЕ переключается и остаётся активной. */
    data class Rejected(val reason: String) : ImportResult()
}

/**
 * EmbeddingModelManager (§3) — управляет жизненным циклом локальной embedding-модели:
 * импорт пакета, выбранного пользователем через SAF (§36), его проверка через
 * [LocalModelLoader] и переключение [LocalEmbeddingProvider] ТОЛЬКО после успешной
 * проверки и инициализации (§34: "переключение на новую модель только после
 * успешной проверки и инициализации"; "сохранение ранее установленной модели при
 * ошибке импорта/проверки").
 */
interface EmbeddingModelManager {
    suspend fun currentModelInfo(): EmbeddingModelDescriptor?
    suspend fun importLocalModel(packageDir: File, runtimeFactory: RuntimeFactory): ImportResult
}

class DefaultEmbeddingModelManager(
    private val loader: LocalModelLoader,
    private val provider: LocalEmbeddingProvider,
    private val errorLogManager: ErrorLogManager,
    private val appVersion: String
) : EmbeddingModelManager {

    override suspend fun currentModelInfo(): EmbeddingModelDescriptor? =
        try {
            provider.getModelInfo()
        } catch (e: IllegalStateException) {
            null // модель ещё не установлена — не ошибка
        }

    override suspend fun importLocalModel(packageDir: File, runtimeFactory: RuntimeFactory): ImportResult {
        return when (val validation = loader.validate(packageDir)) {
            is LocalModelValidationResult.Invalid -> {
                log(ErrorCode.MODEL_INCOMPATIBLE, "Импорт отклонён: ${validation.reason}")
                // Предыдущая модель НЕ трогается — LocalEmbeddingProvider.switchRuntime() не вызывается (§36).
                ImportResult.Rejected(validation.reason)
            }

            is LocalModelValidationResult.Valid -> {
                var candidate: EmbeddingRuntime? = null
                try {
                    val loadedRuntime = loader.load(packageDir, validation.manifest, runtimeFactory)
                    candidate = loadedRuntime
                    // Инициализация (прогрев) ДО переключения — чтобы переключать только
                    // полностью готовый runtime, а не создавать окно с нерабочей моделью.
                    loadedRuntime.warmUp()
                    provider.switchRuntime(loadedRuntime)
                    candidate = null // ownership transferred to provider
                    ImportResult.Success(validation.manifest)
                } catch (e: CancellationException) {
                    candidate?.release()
                    throw e
                } catch (e: Exception) {
                    candidate?.release()
                    log(ErrorCode.MODEL_LOAD_ERROR, "Инициализация runtime не удалась: ${e.message}")
                    ImportResult.Rejected("Инициализация модели не удалась — предыдущая модель сохранена")
                }
            }
        }
    }

    private fun log(code: ErrorCode, message: String) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.ERROR,
                errorCode = code,
                component = "EmbeddingModelManager",
                message = code.name,
                sanitizedExceptionMessage = message,
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}
