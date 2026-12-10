package com.horchestra.embedding.local

import android.os.Build
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

/**
 * Проверяет пакет локальной embedding-модели ПЕРЕД его активацией (§36): формат,
 * совместимость runtime/API, manifest, лицензия, SHA-256. Пакет включает модель,
 * manifest, лицензию, SHA-256 и инструкцию (§36). Пользователь устанавливает пакет
 * через экран импорта, выбирая файл из локального хранилища устройства —
 * автоматическое скачивание модельных файлов приложением в версии 2.7 НЕ
 * реализуется (§36); поэтому [validate] принимает уже скопированный на устройство
 * каталог пакета, а не URL.
 */
interface LocalModelLoader {
    suspend fun validate(packageDir: File): LocalModelValidationResult

    /** Создаёт runtime из УЖЕ провалидированного пакета (вызывать только после Valid). */
    suspend fun load(packageDir: File, manifest: LocalModelManifest, runtimeFactory: RuntimeFactory): EmbeddingRuntime
    companion object {
        private const val MAX_MANIFEST_BYTES = 64L * 1024
        private const val MAX_MODEL_BYTES = 512L * 1024 * 1024
        private const val MAX_VOCAB_BYTES = 32L * 1024 * 1024
    }
}

/**
 * Собирает конкретный [EmbeddingRuntime] (ONNX/TFLite/др.) из файлов пакета.
 * Вынесено отдельным интерфейсом, т.к. выбор runtime — вне рамок ТЗ 2.7 (см. KDoc
 * [EmbeddingRuntime]) и подключается конкретным приложением отдельно.
 */
fun interface RuntimeFactory {
    suspend fun create(packageDir: File, manifest: LocalModelManifest): EmbeddingRuntime
}

class DefaultLocalModelLoader(
    private val manifestFileName: String = "manifest.json",
    /** Имя файла весов модели внутри пакета, по которому считается SHA-256 (§36). */
    private val modelFileName: String = "model.onnx"
) : LocalModelLoader {

    override suspend fun validate(packageDir: File): LocalModelValidationResult {
        if (!packageDir.isDirectory) {
            return LocalModelValidationResult.Invalid("Указанный путь не является каталогом пакета модели")
        }

        val manifestFile = File(packageDir, manifestFileName)
        if (!manifestFile.exists()) {
            return LocalModelValidationResult.Invalid("В пакете отсутствует $manifestFileName")
        }

        if (manifestFile.length() !in 1..MAX_MANIFEST_BYTES) {
            return LocalModelValidationResult.Invalid("Размер manifest.json недопустим")
        }

        val manifest = try {
            parseManifest(manifestFile.readText())
        } catch (e: Exception) {
            return LocalModelValidationResult.Invalid("Manifest повреждён или не соответствует формату: ${e.message}")
        }

        val modelFile = File(packageDir, modelFileName)
        if (!modelFile.isFile || modelFile.canonicalFile.parentFile != packageDir.canonicalFile) {
            return LocalModelValidationResult.Invalid("В пакете отсутствует корректный файл модели $modelFileName")
        }

        if (modelFile.length() !in 1..MAX_MODEL_BYTES) {
            return LocalModelValidationResult.Invalid("Размер model.onnx превышает допустимый предел")
        }
        val vocabularyFile = File(packageDir, "vocab.txt")
        if (!vocabularyFile.isFile || vocabularyFile.canonicalFile.parentFile != packageDir.canonicalFile || vocabularyFile.length() !in 1..MAX_VOCAB_BYTES) {
            return LocalModelValidationResult.Invalid("В пакете отсутствует корректный токенизатор vocab.txt")
        }
        if (manifest.embeddingModelId.isBlank() || manifest.modelVersion.isBlank() ||
            manifest.sha256.length != 64 || manifest.sha256.any { it !in "0123456789abcdefABCDEF" }) {
            return LocalModelValidationResult.Invalid("Manifest содержит некорректную идентичность модели или SHA-256")
        }

        val vocabularyFile = File(packageDir, "vocab.txt")
        if (!vocabularyFile.isFile || vocabularyFile.canonicalFile.parentFile != packageDir.canonicalFile) {
            return LocalModelValidationResult.Invalid("В пакете отсутствует корректный токенизатор vocab.txt")
        }
        if (manifest.embeddingModelId.isBlank() || manifest.modelVersion.isBlank() ||
            manifest.sha256.length != 64 || manifest.sha256.any { it !in "0123456789abcdefABCDEF" }) {
            return LocalModelValidationResult.Invalid("Manifest содержит некорректную идентичность модели или SHA-256")
        }

        // SHA-256 — отклонение пакета с неверной контрольной суммой (§34, §36).
        val actualSha256 = computeSha256(modelFile)
        if (!actualSha256.equals(manifest.sha256, ignoreCase = true)) {
            return LocalModelValidationResult.Invalid(
                "Несовпадение SHA-256: manifest заявляет ${manifest.sha256}, фактически $actualSha256"
            )
        }

        // Совместимость runtime/API (§34, §36) — текущий API устройства должен быть >= заявленного минимума,
        // и не ниже minSdk приложения (35, §2).
        if (Build.VERSION.SDK_INT < manifest.minApiLevel) {
            return LocalModelValidationResult.Invalid(
                "Пакет требует API ${manifest.minApiLevel}, устройство — ${Build.VERSION.SDK_INT}"
            )
        }
        if (manifest.minApiLevel < 35) {
            return LocalModelValidationResult.Invalid(
                "Manifest заявляет minApiLevel=${manifest.minApiLevel} < 35 — несовместимо с minSdk приложения (§2)"
            )
        }

        if (manifest.dimensions <= 0 || manifest.maxInputTokens <= 0) {
            return LocalModelValidationResult.Invalid("Manifest содержит некорректные dimensions/maxInputTokens")
        }

        if (manifest.license.isNullOrBlank()) {
            return LocalModelValidationResult.Invalid("В пакете отсутствует указание лицензии (§36)")
        }

        return LocalModelValidationResult.Valid(manifest)
    }

    override suspend fun load(
        packageDir: File,
        manifest: LocalModelManifest,
        runtimeFactory: RuntimeFactory
    ): EmbeddingRuntime = runtimeFactory.create(packageDir, manifest)

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun parseManifest(raw: String): LocalModelManifest {
        val obj = Json.parseToJsonElement(raw).jsonObject
        return LocalModelManifest(
            embeddingModelId = obj.getValue("embeddingModelId").jsonPrimitive.content,
            modelVersion = obj.getValue("modelVersion").jsonPrimitive.content,
            dimensions = obj.getValue("dimensions").jsonPrimitive.int,
            maxInputTokens = obj.getValue("maxInputTokens").jsonPrimitive.int,
            sha256 = obj.getValue("sha256").jsonPrimitive.content,
            minApiLevel = obj.getValue("minApiLevel").jsonPrimitive.int,
            license = obj["license"]?.jsonPrimitive?.content,
            preparedAtIso8601 = obj["preparedAt"]?.jsonPrimitive?.content
        )
    }
}
