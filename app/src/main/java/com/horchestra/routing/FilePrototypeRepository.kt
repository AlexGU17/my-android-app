package com.horchestra.routing

import android.content.Context
import com.horchestra.domain.Category
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Reads only local identity-matched artifacts. Missing, partial or incompatible files fail closed. */
@Singleton
class FilePrototypeRepository @Inject constructor(@ApplicationContext context: Context) : PrototypeRepository {
    private val directory = File(context.filesDir, "semantic-artifacts")
    private val json = Json { ignoreUnknownKeys = false }

    override fun loadPrototypes(embeddingModelId: String, modelVersion: String): Map<Category, List<CategoryPrototype>>? {
        return try {
            val file = File(directory, "prototypes.json")
            if (!file.isFile || file.length() !in 1..MAX_ARTIFACT_BYTES) return null
            val root = json.parseToJsonElement(file.readText()).jsonObject
            if (root.getValue("embeddingModelId").jsonPrimitive.content != embeddingModelId) return null
            if (root.getValue("modelVersion").jsonPrimitive.content != modelVersion) return null
            val setVersion = root.getValue("prototypeSetVersion").jsonPrimitive.content
            if (setVersion.isBlank()) return null
            val grouped = root.getValue("prototypes").jsonArray.map { element ->
                val item = element.jsonObject
                val category = Category.valueOf(item.getValue("categoryId").jsonPrimitive.content)
                val vector = item.getValue("vector").jsonArray.map { it.jsonPrimitive.content.toFloat() }.toFloatArray()
                CategoryPrototype(category, item.getValue("prototypeId").jsonPrimitive.content, item.getValue("text").jsonPrimitive.content, setVersion, vector)
            }.groupBy { it.categoryId }
            val required = Category.values().filter { it != Category.UNKNOWN }.toSet()
            if (!grouped.keys.containsAll(required) || grouped.values.any { it.isEmpty() }) return null
            if (grouped.values.flatten().any { it.prototypeId.isBlank() || it.vector.isEmpty() || it.vector.any { v -> !v.isFinite() } }) return null
            grouped
        } catch (_: Exception) { null }
    }

    override fun loadCalibration(embeddingModelId: String, modelVersion: String, prototypeSetVersion: String): CalibrationFunction? {
        return try {
            val file = File(directory, "calibration.json")
            if (!file.isFile || file.length() !in 1..MAX_ARTIFACT_BYTES) return null
            val root = json.parseToJsonElement(file.readText()).jsonObject
            if (root.getValue("embeddingModelId").jsonPrimitive.content != embeddingModelId) return null
            if (root.getValue("modelVersion").jsonPrimitive.content != modelVersion) return null
            if (root.getValue("prototypeSetVersion").jsonPrimitive.content != prototypeSetVersion) return null
            PlattCalibrationFunction(
                calibrationVersion = root.getValue("calibrationVersion").jsonPrimitive.content,
                embeddingModelId = embeddingModelId,
                modelVersion = modelVersion,
                prototypeSetVersion = prototypeSetVersion,
                slope = root.getValue("slope").jsonPrimitive.content.toDouble(),
                intercept = root.getValue("intercept").jsonPrimitive.content.toDouble()
            )
        } catch (_: Exception) { null }
    }

    companion object { private const val MAX_ARTIFACT_BYTES = 16L * 1024 * 1024 }
}