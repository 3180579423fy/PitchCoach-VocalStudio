package com.pitchcoach.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Lightweight 2nd-order Butterworth bandpass filter tuned to human singing vocal fundamentals
 * (~70 Hz to ~1,150 Hz) plus RMS-to-dBFS loudness conversion.
 */
class VocalBandpassFilter(
    sampleRate: Int = 44_100,
    highPassHz: Float = 70f,
    lowPassHz: Float = 1_150f,
) {
    private val hp = Biquad.highPass(sampleRate.toDouble(), highPassHz.toDouble(), q = 0.7071)
    private val lp = Biquad.lowPass(sampleRate.toDouble(), lowPassHz.toDouble(), q = 0.7071)

    fun process(samples: FloatArray): FloatArray {
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            val h = hp.process(samples[i].toDouble())
            out[i] = lp.process(h).toFloat()
        }
        return out
    }

    fun reset() {
        hp.reset()
        lp.reset()
    }

    private class Biquad(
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
            fun highPass(sampleRate: Double, freqHz: Double, q: Double): Biquad {
                val w0 = 2.0 * PI * freqHz / sampleRate
                val c = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 + c) / 2.0) / a0,
                    b1 = (-(1.0 + c)) / a0,
                    b2 = ((1.0 + c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }

            fun lowPass(sampleRate: Double, freqHz: Double, q: Double): Biquad {
                val w0 = 2.0 * PI * freqHz / sampleRate
                val c = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 - c) / 2.0) / a0,
                    b1 = (1.0 - c) / a0,
                    b2 = ((1.0 - c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }
        }
    }

    companion object {
        const val MIN_DB = -60f

        fun rmsToDb(rms: Float): Float {
            if (!rms.isFinite() || rms <= 1e-6f) return MIN_DB
            return (20.0 * log10(rms.toDouble())).toFloat().coerceIn(MIN_DB, 0f)
        }

        /** Maps dBFS [-60..0] to a visually intuitive 0..100 meter percentage. */
        fun dbToMeterPercent(db: Float): Int {
            return (((db - MIN_DB) / (0f - MIN_DB)) * 100f).toInt().coerceIn(0, 100)
        }
    }
}
