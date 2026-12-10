package com.horchestra.routing

import org.junit.Assert.*
import org.junit.Test

class CalibrationTrainingTest {
    @Test fun `trainer creates bounded calibrator and independent test metrics`() {
        val rows = listOf(
            CalibrationObservation("tr1", "g1", 0.9, true, DatasetSplit.TRAIN),
            CalibrationObservation("tr2", "g2", 0.8, true, DatasetSplit.TRAIN),
            CalibrationObservation("tr3", "g3", -0.5, false, DatasetSplit.TRAIN),
            CalibrationObservation("tr4", "g4", -0.8, false, DatasetSplit.TRAIN),
            CalibrationObservation("va1", "g5", 0.7, true, DatasetSplit.VALIDATION),
            CalibrationObservation("va2", "g6", -0.4, false, DatasetSplit.VALIDATION),
            CalibrationObservation("te1", "g7", 0.6, true, DatasetSplit.TEST),
            CalibrationObservation("te2", "g8", -0.6, false, DatasetSplit.TEST)
        )
        val result = PlattCalibrationTrainer.train(rows, "cal-1", "embed", "1", "proto-1")
        assertTrue(result.function.calibrate(0.7) > result.function.calibrate(-0.4))
        assertTrue(result.function.calibrate(0.7) in 0.0..1.0)
        assertEquals(2, result.validation.sampleCount)
        assertEquals(2, result.independentTest.sampleCount)
        assertTrue(result.validation.brierScore.isFinite())
        assertTrue(result.independentTest.expectedCalibrationError.isFinite())
    }

    @Test fun `calibration parameters depend on VALIDATION and not TRAIN labels`() {
        val validationAndTest = listOf(
            CalibrationObservation("va1", "v1", 0.75, true, DatasetSplit.VALIDATION),
            CalibrationObservation("va2", "v2", -0.45, false, DatasetSplit.VALIDATION),
            CalibrationObservation("te1", "t1", 0.65, true, DatasetSplit.TEST),
            CalibrationObservation("te2", "t2", -0.55, false, DatasetSplit.TEST)
        )
        val trainA = listOf(
            CalibrationObservation("a1", "a1", 0.9, true, DatasetSplit.TRAIN),
            CalibrationObservation("a2", "a2", -0.8, false, DatasetSplit.TRAIN)
        )
        val trainB = listOf(
            CalibrationObservation("b1", "b1", -0.95, false, DatasetSplit.TRAIN),
            CalibrationObservation("b2", "b2", 0.95, true, DatasetSplit.TRAIN)
        )
        val first = PlattCalibrationTrainer.train(trainA + validationAndTest, "cal-1", "embed", "1", "proto-1")
        val second = PlattCalibrationTrainer.train(trainB + validationAndTest, "cal-1", "embed", "1", "proto-1")
        val firstPlatt = first.function as PlattCalibrationFunction
        val secondPlatt = second.function as PlattCalibrationFunction
        assertEquals(firstPlatt.slope, secondPlatt.slope, 1e-12)
        assertEquals(firstPlatt.intercept, secondPlatt.intercept, 1e-12)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `group leakage across splits is rejected`() {
        PlattCalibrationTrainer.train(listOf(
            CalibrationObservation("a", "same", 0.8, true, DatasetSplit.TRAIN),
            CalibrationObservation("b", "same", 0.2, false, DatasetSplit.TEST),
            CalibrationObservation("c", "v1", 0.7, true, DatasetSplit.VALIDATION),
            CalibrationObservation("d", "v2", 0.1, false, DatasetSplit.VALIDATION),
            CalibrationObservation("e", "t1", 0.6, true, DatasetSplit.TEST),
            CalibrationObservation("f", "t2", 0.1, false, DatasetSplit.TRAIN)
        ), "c", "m", "1", "p")
    }
}