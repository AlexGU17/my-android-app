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