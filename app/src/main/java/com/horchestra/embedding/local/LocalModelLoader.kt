package com.horchestra.embedding.local

import android.os.Build
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

interface LocalModelLoader {
    suspend fun validate(packageDir: File): LocalModelValidationResult
    suspend fun load(packageDir: File, manifest: LocalModelManifest, runtimeFactory: RuntimeFactory): EmbeddingRuntime
}

fun interface RuntimeFactory {
    suspend fun create(packageDir: File, manifest: LocalModelManifest): EmbeddingRuntime
}

class DefaultLocalModelLoader(
    private val manifestFileName: String = "manifest.json",
    private val modelFileName: String = "model.onnx"
) : LocalModelLoader {

    override suspend fun validate(packageDir: File): LocalModelValidationResult {
        if (!packageDir.isDirectory) return invalid("Указанный путь не является каталогом пакета модели")

        val manifestFile = File(packageDir, manifestFileName)
        if (!manifestFile.isFile || manifestFile.length() !in 1..MAX_MANIFEST_BYTES) {
            return invalid("Отсутствует manifest.json или его размер недопустим")
        }

        val manifest = try {
            parseManifest(manifestFile.readText())
        } catch (e: Exception) {
            return invalid("Manifest повреждён или не соответствует формату: ${e.message}")
        }

        val modelFile = File(packageDir, modelFileName)
        if (!isSafePackageFile(packageDir, modelFile) || modelFile.length() !in 1..MAX_MODEL_BYTES) {
            return invalid("В пакете отсутствует корректный файл модели $modelFileName")
        }
        val vocabularyFile = File(packageDir, "vocab.txt")
        if (!isSafePackageFile(packageDir, vocabularyFile) || vocabularyFile.length() !in 1..MAX_VOCAB_BYTES) {
            return invalid("В пакете отсутствует корректный токенизатор vocab.txt")
        }

        if (manifest.embeddingModelId.isBlank() || manifest.modelVersion.isBlank()) {
            return invalid("Manifest содержит пустую идентичность модели")
        }
        if (!isSha256(manifest.sha256) || !isSha256(manifest.vocabSha256)) {
            return invalid("Manifest должен содержать корректные SHA-256 модели и vocab.txt")
        }
        if (manifest.outputName.isBlank()) return invalid("Manifest не задаёт outputName")
        if (manifest.pooling !in SUPPORTED_POOLING) return invalid("Неподдерживаемый pooling: ${manifest.pooling}")
        if (!manifest.tokenizer.equals("WordPiece", ignoreCase = true)) {
            return invalid("Неподдерживаемый tokenizer: ${manifest.tokenizer}")
        }
        if (manifest.dimensions <= 0 || manifest.maxInputTokens <= 0) {
            return invalid("Manifest содержит некорректные dimensions/maxInputTokens")
        }
        if (manifest.minApiLevel < 35 || Build.VERSION.SDK_INT < manifest.minApiLevel) {
            return invalid("Пакет требует API ${manifest.minApiLevel}, устройство — ${Build.VERSION.SDK_INT}")
        }
        if (manifest.license.isNullOrBlank()) return invalid("В пакете отсутствует указание лицензии")

        val actualModelHash = computeSha256(modelFile)
        if (!actualModelHash.equals(manifest.sha256, ignoreCase = true)) {
            return invalid("Несовпадение SHA-256 model.onnx")
        }
        val actualVocabHash = computeSha256(vocabularyFile)
        if (!actualVocabHash.equals(manifest.vocabSha256, ignoreCase = true)) {
            return invalid("Несовпадение SHA-256 vocab.txt")
        }

        return LocalModelValidationResult.Valid(manifest)
    }

    override suspend fun load(
        packageDir: File,
        manifest: LocalModelManifest,
        runtimeFactory: RuntimeFactory
    ): EmbeddingRuntime = runtimeFactory.create(packageDir, manifest)

    private fun isSafePackageFile(packageDir: File, file: File): Boolean =
        file.isFile && file.canonicalFile.parentFile == packageDir.canonicalFile

    private fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in "0123456789abcdefABCDEF" }

    private fun invalid(reason: String) = LocalModelValidationResult.Invalid(reason)

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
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
            preparedAtIso8601 = obj["preparedAt"]?.jsonPrimitive?.content,
            vocabSha256 = obj.getValue("vocabSha256").jsonPrimitive.content,
            outputName = obj.getValue("outputName").jsonPrimitive.content,
            pooling = obj.getValue("pooling").jsonPrimitive.content,
            tokenizer = obj.getValue("tokenizer").jsonPrimitive.content
        )
    }

    companion object {
        private const val MAX_MANIFEST_BYTES = 64L * 1024
        private const val MAX_MODEL_BYTES = 512L * 1024 * 1024
        private const val MAX_VOCAB_BYTES = 32L * 1024 * 1024
        private val SUPPORTED_POOLING = setOf("CLS", "MEAN")
    }
}
