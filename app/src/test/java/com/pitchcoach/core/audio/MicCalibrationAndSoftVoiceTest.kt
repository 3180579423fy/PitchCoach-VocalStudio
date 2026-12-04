package com.pitchcoach.core.audio

import com.pitchcoach.core.pitch.PitchAnalyzer
import com.pitchcoach.data.song.MicCalibrationConfig
import com.pitchcoach.data.song.MicCalibrationStore
import com.pitchcoach.data.song.MicSensitivityPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MicCalibrationAndSoftVoiceTest {
    @Test
    fun quietVoiceWithDcAndHumIsDetectedAccuratelyByVocalAnalyzer() {
        val sampleRate = 44_100
        val frameSize = 2_048
        val targetHz = 261.63f // C4
        val conditioner = MicSignalConditioner(sampleRate = sampleRate, highPassHz = 65f)
        val gate = AdaptiveNoiseGate(
            MicCalibrationConfig(
                preset = MicSensitivityPreset.STANDARD,
                calibratedNoiseFloorRms = 0.0005f,
            )
        )
        val analyzer = PitchAnalyzer.forVocal(gate)

        var lastVoicedFreq: Float? = null
        var lastNoteName: String? = null
        var sampleCursor = 0

        // Feed 6 consecutive frames (~278ms) of quiet C4 singing (amplitude 0.0038 -> RMS ~0.0027)
        // contaminated with DC bias (0.04) and 30Hz low-frequency rumble (0.005)
        for (f in 0 until 6) {
            val samples = FloatArray(frameSize) { i ->
                val t = (sampleCursor + i) / sampleRate.toDouble()
                val voice = 0.0038 * sin(2.0 * PI * targetHz * t)
                val rumble = 0.0050 * sin(2.0 * PI * 30.0 * t)
                (0.04 + voice + rumble).toFloat()
            }
            sampleCursor += frameSize
            val rawFrame = AudioFrame(
                samples = samples,
                sampleRate = sampleRate,
                timestampMs = f * 46L,
                rms = VolumeAnalyzer.rms(samples),
            )
            val conditioned = conditioner.process(rawFrame, recordingGain = MicSensitivityPreset.STANDARD.recordingGain)
            val analysis = analyzer.analyze(conditioned.analysisFrame, measuredRms = conditioned.filteredRms)
            if (analysis.isVoiced && analysis.frequencyHz != null) {
                lastVoicedFreq = analysis.frequencyHz
                lastNoteName = analysis.note?.let { "${it.noteName}${it.octave}" }
            }
        }

        assertNotNull("Expected quiet singing (~0.0027 RMS) to be detected as voiced", lastVoicedFreq)
        assertEquals("C4", lastNoteName)
        assertTrue(
            "Expected detected freq near $targetHz Hz, got $lastVoicedFreq",
            abs(lastVoicedFreq!! - targetHz) < 2.5f,
        )
    }

    @Test
    fun adaptiveNoiseGateHysteresisAndHangoverPreserveSoftTails() {
        val gate = AdaptiveNoiseGate(
            initialConfig = MicCalibrationConfig(
                preset = MicSensitivityPreset.STANDARD,
                calibratedNoiseFloorRms = 0.0006f,
            ),
            maxHangoverFrames = 3,
        )

        // Quiet background stays inactive
        assertFalse(gate.evaluate(0.0006f).isActive)
        // Voice onset above minOnsetRms (0.0022) triggers active
        assertTrue(gate.evaluate(0.0050f).isActive)
        // Soft tail (0.0016) is below onset (0.0022) but above hold (~0.0013) -> remains active!
        assertTrue(gate.evaluate(0.0016f).isActive)
        assertTrue(gate.evaluate(0.0015f).isActive)
        // Brief 2-frame breath dip stays active thanks to 3-frame hangover
        assertTrue(gate.evaluate(0.0003f).isActive)
        assertTrue(gate.evaluate(0.0003f).isActive)
        assertTrue(gate.evaluate(0.0003f).isActive)
        // 4th consecutive silent frame cleanly closes the gate
        assertFalse(gate.evaluate(0.0003f).isActive)
    }

    @Test
    fun calibratedFloorIgnoresStartupClicksAndAccidentalSpikes() {
        val samples = mutableListOf<Float>()
        // 3 startup click frames
        samples.addAll(listOf(0.08f, 0.05f, 0.02f))
        // 27 calm room frames (~0.00065 .. 0.00075)
        repeat(27) { i -> samples.add(0.00065f + (i % 5) * 0.000025f) }
        // 2 accidental desk bumps / coughs
        samples.addAll(listOf(0.06f, 0.09f))

        val floor = AdaptiveNoiseGate.computeCalibratedFloor(samples, skipWarmupFrames = 3)
        assertTrue("Expected robust calibrated floor near 0.0007, got $floor", floor in 0.0006f..0.0009f)
    }

    @Test
    fun micCalibrationStorePersistsPresetAndNoiseFloor() {
        val dir = Files.createTempDirectory("pitchcoach_mic_store").toFile()
        try {
            val file = File(dir, "mic_calibration.properties")
            val store1 = MicCalibrationStore(file)
            store1.setPreset(MicSensitivityPreset.HIGH)
            store1.saveCalibration(0.00055f)

            val store2 = MicCalibrationStore(file)
            assertEquals(MicSensitivityPreset.HIGH, store2.config.value.preset)
            assertNotNull(store2.config.value.calibratedNoiseFloorRms)
            assertEquals(0.00055f, store2.config.value.calibratedNoiseFloorRms!!, 1e-6f)
        } finally {
            dir.deleteRecursively()
        }
    }
}
