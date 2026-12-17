package com.horchestra.embedding.model

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.embedding.local.RuntimeFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class EmbeddingModelImportState(val busy: Boolean = false, val message: String = "Выберите каталог пакета модели: manifest.json, model.onnx, vocab.txt.", val modelId: String? = null)

@HiltViewModel
class EmbeddingModelImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: EmbeddingModelManager,
    private val runtimeFactory: RuntimeFactory
) : ViewModel() {
    private val mutableState = MutableStateFlow(EmbeddingModelImportState())
    val state: StateFlow<EmbeddingModelImportState> = mutableState

    init {
        // Backup may restore this preference without the large app-private model package.
        // Validate the restored absolute path before treating it as an active model.
        val restoredPath = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ACTIVE_PACKAGE, null)
        if (restoredPath != null && !isCompleteModelPackage(File(restoredPath))) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_ACTIVE_PACKAGE)
                .apply()
            mutableState.value = EmbeddingModelImportState(
                message = "Локальная embedding-модель не найдена после восстановления данных. Импортируйте пакет заново: manifest.json, model.onnx, vocab.txt."
            )
        }
    }

    private fun isCompleteModelPackage(directory: File): Boolean =
        directory.isDirectory && listOf("manifest.json", "model.onnx", "vocab.txt").all { name ->
            File(directory, name).isFile && File(directory, name).length() > 0L
        }

    fun importTree(uri: Uri) {
        if (mutableState.value.busy) return
        viewModelScope.launch {
            mutableState.value = EmbeddingModelImportState(busy = true, message = "Копирование и проверка пакета…")
            try {
                val packageDir = withContext(Dispatchers.IO) { copyPackage(uri) }
                val result = withContext(Dispatchers.IO) { manager.importLocalModel(packageDir, runtimeFactory) }
                when (result) {
                    is ImportResult.Success -> {
                        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ACTIVE_PACKAGE, packageDir.absolutePath).apply()
                        mutableState.value = EmbeddingModelImportState(message = "Модель активирована: ${result.manifest.embeddingModelId} (${result.manifest.modelVersion}).", modelId = result.manifest.embeddingModelId)
                    }
                    is ImportResult.Rejected -> mutableState.value = EmbeddingModelImportState(message = "Импорт отклонён. Предыдущая модель не изменена. ${result.reason}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = EmbeddingModelImportState(message = "Не удалось импортировать пакет: ${e.javaClass.simpleName}. Предыдущая модель не изменена.")
            }
        }
    }

    private fun copyPackage(treeUri: Uri): File {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: error("Не удалось открыть выбранный каталог")
        require(tree.isDirectory) { "Выбранный объект не является каталогом" }
        val staging = File(context.filesDir, "embedding-models/${UUID.randomUUID()}")
        check(staging.mkdirs()) { "Не удалось создать каталог импорта" }
        val required = listOf("manifest.json", "model.onnx", "vocab.txt")
        required.forEach { name ->
            val document = tree.findFile(name) ?: error("В пакете отсутствует $name")
            require(document.isFile) { "$name не является файлом" }
            val target = File(staging, name)
            context.contentResolver.openInputStream(document.uri).use { input ->
                requireNotNull(input) { "Не удалось прочитать $name" }
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return staging
    }

    companion object {
        const val PREFS = "embedding_model_settings"
        const val KEY_ACTIVE_PACKAGE = "active_package_path"
    }
}