package com.horchestra.routing

import kotlin.math.exp

enum class DatasetSplit { TRAIN, VALIDATION, TEST }

data class CalibrationObservation(
    val sampleId: String,
    val groupId: String,
    val rawScore: Double,
    val isCorrect: Boolean,
    val split: DatasetSplit
)

data class CalibrationMetrics(
    val sampleCount: Int,
    val brierScore: Double,
    val expectedCalibrationError: Double,
    val accuracyAtHalf: Double
)

data class CalibrationTrainingResult(
    val function: CalibrationFunction,
    val validation: CalibrationMetrics,
    val independentTest: CalibrationMetrics
)

/** Platt scaling is fitted on VALIDATION; TRAIN is reserved for prototypes and TEST remains untouched. */
object PlattCalibrationTrainer {
    fun train(
        observations: List<CalibrationObservation>,
        calibrationVersion: String,
        embeddingModelId: String,
        modelVersion: String,
        prototypeSetVersion: String,
        epochs: Int = 1500,
        learningRate: Double = 0.03,
        l2: Double = 0.001
    ): CalibrationTrainingResult {
        require(calibrationVersion.isNotBlank() && embeddingModelId.isNotBlank() && modelVersion.isNotBlank() && prototypeSetVersion.isNotBlank())
        require(epochs > 0 && learningRate > 0.0 && l2 >= 0.0)
        require(observations.map { it.sampleId }.toSet().size == observations.size) { "sampleId must be unique" }
        require(observations.all { it.rawScore.isFinite() && it.rawScore in -1.0..1.0 && it.sampleId.isNotBlank() && it.groupId.isNotBlank() })
        val groupSplits = observations.groupBy { it.groupId }.values.map { rows -> rows.map { it.split }.toSet() }
        require(groupSplits.all { it.size == 1 }) { "Group leakage: one groupId appears in multiple splits" }
        val train = observations.filter { it.split == DatasetSplit.TRAIN }
        val validation = observations.filter { it.split == DatasetSplit.VALIDATION }
        val test = observations.filter { it.split == DatasetSplit.TEST }
        requireBinaryCoverage(train, "TRAIN")
        requireBinaryCoverage(validation, "VALIDATION")
        requireBinaryCoverage(test, "TEST")

        var slope = 1.0
        var intercept = 0.0
        repeat(epochs) {
            var slopeGradient = 0.0
            var interceptGradient = 0.0
            validation.forEach { row ->
                val error = sigmoid(slope * row.rawScore + intercept) - if (row.isCorrect) 1.0 else 0.0
                slopeGradient += error * row.rawScore
                interceptGradient += error
            }
            slope = (slope - learningRate * (slopeGradient / validation.size + l2 * slope)).coerceIn(-50.0, 50.0)
            intercept = (intercept - learningRate * interceptGradient / validation.size).coerceIn(-50.0, 50.0)
        }
        val function = PlattCalibrationFunction(calibrationVersion, embeddingModelId, modelVersion, prototypeSetVersion, slope, intercept)
        return CalibrationTrainingResult(function, metrics(validation, function), metrics(test, function))
    }

    private fun requireBinaryCoverage(rows: List<CalibrationObservation>, name: String) {
        require(rows.isNotEmpty() && rows.any { it.isCorrect } && rows.any { !it.isCorrect }) { "$name must contain both positive and negative samples" }
    }

    private fun metrics(rows: List<CalibrationObservation>, function: CalibrationFunction): CalibrationMetrics {
        val predictions = rows.map { function.calibrate(it.rawScore) to it.isCorrect }
        val brier = predictions.sumOf { (p, label) -> (p - if (label) 1.0 else 0.0).let { it * it } } / predictions.size
        val ece = (0 until 10).sumOf { bin ->
            val lower = bin / 10.0
            val upper = (bin + 1) / 10.0
            val inBin = predictions.filter { (p, _) -> p >= lower && (p < upper || bin == 9 && p <= upper) }
            if (inBin.isEmpty()) 0.0 else {
                val confidence = inBin.map { it.first }.average()
                val accuracy = inBin.count { it.second }.toDouble() / inBin.size
                inBin.size.toDouble() / predictions.size * kotlin.math.abs(confidence - accuracy)
            }
        }
        val accuracy = predictions.count { (p, label) -> (p >= 0.5) == label }.toDouble() / predictions.size
        return CalibrationMetrics(predictions.size, brier, ece, accuracy)
    }

    private fun sigmoid(value: Double): Double = if (value >= 0.0) 1.0 / (1.0 + exp(-value)) else exp(value) / (1.0 + exp(value))
}

data class PlattCalibrationFunction(
    override val calibrationVersion: String,
    override val embeddingModelId: String,
    override val modelVersion: String,
    override val prototypeSetVersion: String,
    val slope: Double,
    val intercept: Double
) : CalibrationFunction {
    init { require(slope.isFinite() && intercept.isFinite()) }
    override fun calibrate(rawScore: Double): Double {
        require(rawScore.isFinite() && rawScore in -1.0..1.0)
        val z = (slope * rawScore + intercept).coerceIn(-50.0, 50.0)
        return if (z >= 0.0) 1.0 / (1.0 + exp(-z)) else exp(z) / (1.0 + exp(z))
    }
}