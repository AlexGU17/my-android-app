package com.horchestra.routing

import com.horchestra.domain.Category
import com.horchestra.domain.SemanticStatus
import com.horchestra.embedding.api.EmbeddingProvider
import com.horchestra.embedding.processing.VectorSimilarity
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class LabeledEmbeddingExample(val sampleId: String, val text: String, val category: Category, val split: DatasetSplit)
data class SemanticArtifactBuildResult(val prototypeCount: Int, val calibration: CalibrationTrainingResult, val embeddingModelId: String, val modelVersion: String, val prototypeSetVersion: String)

/** Builds train-only exemplars, scores all splits against them, fits calibration on VALIDATION, reports VALIDATION/TEST. */
class SemanticArtifactPipeline(private val provider: EmbeddingProvider) {
    suspend fun build(
        examples: List<LabeledEmbeddingExample>,
        outputDirectory: File,
        prototypeSetVersion: String,
        calibrationVersion: String,
        maxPrototypesPerCategory: Int = 32
    ): SemanticArtifactBuildResult {
        require(prototypeSetVersion.isNotBlank() && calibrationVersion.isNotBlank())
        require(maxPrototypesPerCategory > 0)
        require(examples.isNotEmpty() && examples.map { it.sampleId }.toSet().size == examples.size)
        require(examples.all { it.sampleId.isNotBlank() && it.text.isNotBlank() && it.category != Category.UNKNOWN })
        require(examples.map { it.sampleId }.toSet().size == examples.size)
        val groups = examples.groupBy { it.sampleId }
        require(groups.values.all { it.size == 1 })

        val embedded = examples.associate { example ->
            val result = provider.generateEmbedding(example.text)
            require(result.status == SemanticStatus.OK && result.vector != null && result.normalized) { "Embedding failed for sample ${example.sampleId}: ${result.status}" }
            example.sampleId to result
        }
        val descriptors = embedded.values.map { Triple(it.modelId, it.modelVersion, it.dimensions) }.toSet()
        require(descriptors.size == 1) { "Dataset embeddings contain mixed model identities or dimensions" }
        val (modelId, modelVersion, dimensions) = descriptors.single()

        val train = examples.filter { it.split == DatasetSplit.TRAIN }
        val requiredCategories = Category.values().filter { it != Category.UNKNOWN }.toSet()
        require(train.map { it.category }.toSet().containsAll(requiredCategories)) { "TRAIN must contain examples for every supported category" }
        val exemplars = train.groupBy { it.category }.mapValues { (_, rows) -> rows.take(maxPrototypesPerCategory) }
        val prototypes = exemplars.flatMap { (category, rows) -> rows.map { row ->
            CategoryPrototype(category, row.sampleId, row.text, prototypeSetVersion, embedded.getValue(row.sampleId).vector!!)
        } }

        val calibrationRows = examples.flatMap { example ->
            val queryVector = embedded.getValue(example.sampleId).vector!!
            prototypes.groupBy { it.categoryId }.map { (category, categoryPrototypes) ->
                val score = VectorSimilarity.maxSimilarity(queryVector, categoryPrototypes.map { it.vector })
                require(score.value != null) { "Cannot score calibration sample ${example.sampleId}" }
                CalibrationObservation(
                    sampleId = "${example.sampleId}:${category.name}",
                    groupId = example.sampleId,
                    rawScore = score.value,
                    isCorrect = example.category == category,
                    split = example.split
                )
            }
        }
        val calibration = PlattCalibrationTrainer.train(
            observations = calibrationRows, calibrationVersion = calibrationVersion,
            embeddingModelId = modelId, modelVersion = modelVersion, prototypeSetVersion = prototypeSetVersion
        )

        val prototypeJson = buildJsonObject {
            put("schemaVersion", 1)
            put("embeddingModelId", modelId)
            put("modelVersion", modelVersion)
            put("prototypeSetVersion", prototypeSetVersion)
            putJsonArray("prototypes") {
                prototypes.forEach { prototype -> add(buildJsonObject {
                    put("categoryId", prototype.categoryId.name)
                    put("prototypeId", prototype.prototypeId)
                    put("text", prototype.text)
                    put("vector", JsonArray(prototype.vector.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                }) }
            }
        }
        val calibrationJson = buildJsonObject {
            put("schemaVersion", 1)
            put("embeddingModelId", modelId)
            put("modelVersion", modelVersion)
            put("prototypeSetVersion", prototypeSetVersion)
            put("calibrationVersion", calibration.function.calibrationVersion)
            val platt = calibration.function as PlattCalibrationFunction
            put("slope", platt.slope)
            put("intercept", platt.intercept)
            putJsonObject("validationMetrics") {
                put("sampleCount", calibration.validation.sampleCount)
                put("brierScore", calibration.validation.brierScore)
                put("ece", calibration.validation.expectedCalibrationError)
                put("accuracyAtHalf", calibration.validation.accuracyAtHalf)
            }
            putJsonObject("independentTestMetrics") {
                put("sampleCount", calibration.independentTest.sampleCount)
                put("brierScore", calibration.independentTest.brierScore)
                put("ece", calibration.independentTest.expectedCalibrationError)
                put("accuracyAtHalf", calibration.independentTest.accuracyAtHalf)
            }
        }

        check(outputDirectory.exists() || outputDirectory.mkdirs())
        val json = Json { prettyPrint = true }
        atomicWrite(File(outputDirectory, "prototypes.json"), json.encodeToString(JsonObject.serializer(), prototypeJson))
        atomicWrite(File(outputDirectory, "calibration.json"), json.encodeToString(JsonObject.serializer(), calibrationJson))
        return SemanticArtifactBuildResult(prototypes.size, calibration, modelId, modelVersion, prototypeSetVersion)
    }

    private fun atomicWrite(target: File, content: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(content)
        if (target.exists()) check(target.delete())
        check(temp.renameTo(target)) { "Atomic artifact replacement failed for ${target.name}" }
    }
}