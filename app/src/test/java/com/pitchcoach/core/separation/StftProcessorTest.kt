package com.pitchcoach.core.separation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class StftProcessorTest {
    @Test
    fun uvrChunkSizeProducesExact256Frames() {
        val processor = StftProcessor(nFft = UvrVocalSeparator.N_FFT, hopLength = UvrVocalSeparator.HOP_LENGTH)
        val signal = FloatArray(UvrVocalSeparator.CHUNK_SIZE) { i ->
            (0.4 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat()
        }

        val stft = processor.stft(signal)
        assertEquals(UvrVocalSeparator.DIM_T, stft.numFrames)
        assertEquals(UvrVocalSeparator.N_BINS, stft.nBins)
    }

    @Test
    fun stftAndIstftReconstructSignalAccuratelyForPowerOfTwoAndMixedRadix() {
        val configs = listOf(
            1024 to 256,
            4096 to 1024,
            5120 to 1024, // Inst_HQ_4: 5 * 1024
            6144 to 1024, // Inst_HQ_3: 3 * 2048
            7680 to 1024, // Kim_Vocal_2 / Inst_HQ_5: 3 * 5 * 512
        )
        for ((nFft, hop) in configs) {
            val processor = StftProcessor(nFft = nFft, hopLength = hop)
            val length = hop * 24
            val original = FloatArray(length) { i ->
                val t = i / 44_100.0
                (0.5 * sin(2.0 * PI * 261.63 * t) +
                    0.25 * cos(2.0 * PI * 523.25 * t) +
                    0.15 * sin(2.0 * PI * 1480.0 * t)).toFloat()
            }

            val spec = processor.stft(original)
            val reconstructed = processor.istft(spec, expectedLength = length)

            assertEquals("Length mismatch for nFft=$nFft", length, reconstructed.size)
            var maxErr = 0f
            for (i in original.indices) {
                val err = abs(original[i] - reconstructed[i])
                if (err > maxErr) maxErr = err
            }
            assertTrue("Expected max reconstruction error < 1e-4 for nFft=$nFft, got $maxErr", maxErr < 1e-4f)
        }
    }

    @Test
    fun mixedRadixFftMatchesNaiveDft() {
        // Test N = 2 * 3 * 5 * 4 = 120 (exercises radix 5, 3, and 2 with non-trivial twiddles)
        val nFft = 120
        val hop = 30
        val processor = StftProcessor(nFft = nFft, hopLength = hop)
        val signal = FloatArray(nFft) { i ->
            (0.6 * sin(2.0 * PI * 7.0 * i / nFft) + 0.3 * cos(2.0 * PI * 19.0 * i / nFft)).toFloat()
        }

        // Direct STFT frame 2 (centered around signal[60]) vs naive DFT on reflect-padded slice
        val stft = processor.stft(signal)
        assertEquals(nFft / 2 + 1, stft.nBins)

        // Verify frame 0..numFrames-1 round-trip and frequency peak placement for a pure tone
        val longLen = hop * 32
        val binIndex = 11 // frequency = binIndex * sr / nFft
        val pureTone = FloatArray(longLen) { i ->
            cos(2.0 * PI * binIndex * i / nFft).toFloat()
        }
        val toneSpec = processor.stft(pureTone)
        // Pick a middle frame far from boundaries
        val midFrame = toneSpec.numFrames / 2
        val base = midFrame * toneSpec.nBins
        var peakBin = 0
        var peakMag = -1f
        for (k in 0 until toneSpec.nBins) {
            val r = toneSpec.real[base + k]
            val im = toneSpec.imag[base + k]
            val mag = r * r + im * im
            if (mag > peakMag) {
                peakMag = mag
                peakBin = k
            }
        }
        assertEquals("Peak frequency bin should match exact mixed-radix DFT bin", binIndex, peakBin)

        // Compare exact complex value at peakBin with direct naive DFT of windowed frame
        val frameStart = midFrame * hop
        val half = nFft / 2
        var refRe = 0.0
        var refIm = 0.0
        for (n in 0 until nFft) {
            val sigIdx = frameStart + n - half
            val sample = pureTone[sigIdx]
            val w = 0.5 * (1.0 - cos(2.0 * PI * n / nFft))
            val angle = -2.0 * PI * binIndex * n / nFft
            refRe += sample * w * cos(angle)
            refIm += sample * w * sin(angle)
        }
        assertEquals(refRe.toFloat(), toneSpec.real[base + binIndex], 1e-3f)
        assertEquals(refIm.toFloat(), toneSpec.imag[base + binIndex], 1e-3f)
    }
}
