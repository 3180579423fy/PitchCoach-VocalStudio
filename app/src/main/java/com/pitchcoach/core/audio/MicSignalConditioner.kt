package com.pitchcoach.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Frontend microphone signal conditioner:
 * 1) Removes DC offset and sub-65 Hz rumble (AC hum, breath pops, handling noise) via a 2nd-order
 *    Butterworth high-pass filter without attenuating human vocal fundamentals or guitar E2 (82.4 Hz).
 * 2) Produces a gently boosted, soft-limited recording track so quiet takes play back cleanly.
 * 3) Produces an amplitude-normalized analysis track for YIN/MPM pitch detection so soft singing
 *    achieves full periodicity clarity without distorting the real RMS loudness readout.
 */
class MicSignalConditioner(
    sampleRate: Int = 44_100,
    highPassHz: Float = 65f,
) {
    private val hp = HighPassBiquad.create(sampleRate.toDouble(), highPassHz.toDouble(), q = 0.7071)

    data class ConditionedFrame(
        val filteredRms: Float,
        val recordingFrame: AudioFrame,
        val analysisFrame: AudioFrame,
    )

    fun process(
        rawFrame: AudioFrame,
        recordingGain: Float = 1.6f,
    ): ConditionedFrame {
        val src = rawFrame.samples
        if (src.isEmpty()) {
            return ConditionedFrame(
                filteredRms = 0f,
                recordingFrame = rawFrame,
                analysisFrame = rawFrame,
            )
        }

        // Remove per-frame DC bias + apply 65 Hz high-pass filter
        var meanAcc = 0.0
        for (s in src) {
            if (s.isFinite()) meanAcc += s
        }
        val mean = (meanAcc / src.size).toFloat()

        val filtered = FloatArray(src.size)
        for (i in src.indices) {
            val clean = if (src[i].isFinite()) src[i] - mean else 0f
            filtered[i] = hp.process(clean.toDouble()).toFloat()
        }

        val filteredRms = VolumeAnalyzer.rms(filtered)

        // 1) Gentle gain + soft limiter for pleasant saved WAV playback
        val recGain = recordingGain.coerceIn(0.5f, 4.0f)
        val recSamples = FloatArray(src.size) { i ->
            softLimit(filtered[i] * recGain)
        }
        val recRms = VolumeAnalyzer.rms(recSamples)

        // 2) Detection-only soft AGC normalization: lifts quiet voices cleanly for YIN/MPM
        //    without over-boosting pure silence/noise (capped at MAX_ANALYSIS_BOOST)
        val analysisGain = if (filteredRms > MIN_NORM_RMS) {
            (TARGET_ANALYSIS_RMS / filteredRms).coerceIn(1f, MAX_ANALYSIS_BOOST)
        } else {
            1f
        }
        val analysisSamples = if (analysisGain > 1.02f) {
            FloatArray(src.size) { i ->
                softLimit(filtered[i] * analysisGain)
            }
        } else {
            filtered
        }
        val analysisRms = if (analysisGain > 1.02f) VolumeAnalyzer.rms(analysisSamples) else filteredRms

        return ConditionedFrame(
            filteredRms = filteredRms,
            recordingFrame = rawFrame.copy(samples = recSamples, rms = recRms),
            analysisFrame = rawFrame.copy(samples = analysisSamples, rms = analysisRms),
        )
    }

    fun reset() {
        hp.reset()
    }

    private fun softLimit(x: Float): Float {
        return if (x > 0.88f || x < -0.88f) {
            tanh(x.toDouble()).toFloat()
        } else {
            x
        }
    }

    private class HighPassBiquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        companion object {
            fun create(sampleRate: Double, freqHz: Double, q: Double): HighPassBiquad {
                val w0 = 2.0 * PI * freqHz / sampleRate
                val c = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return HighPassBiquad(
                    b0 = ((1.0 + c) / 2.0) / a0,
                    b1 = (-(1.0 + c)) / a0,
                    b2 = ((1.0 + c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }
        }
    }

    companion object {
        private const val TARGET_ANALYSIS_RMS = 0.14f
        private const val MIN_NORM_RMS = 0.0005f
        private const val MAX_ANALYSIS_BOOST = 8.0f
    }
}
