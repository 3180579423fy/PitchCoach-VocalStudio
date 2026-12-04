package com.pitchcoach.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WavFileIoTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stereoStreamingWriteAndRandomAccessChunkReadRoundTrip() {
        val wavFile = tempFolder.newFile("stereo_test.wav")
        val totalFrames = 4_410 // 100 ms
        val left = FloatArray(totalFrames) { i -> (0.5 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat() }
        val right = FloatArray(totalFrames) { i -> (0.4 * sin(2.0 * PI * 880.0 * i / 44_100.0)).toFloat() }

        WavFileIo.StreamingWriter(wavFile, sampleRate = 44_100, channels = 2).use { writer ->
            writer.writeStereo(left, right)
        }

        val info = WavFileIo.readInfo(wavFile)
        assertEquals(44_100, info.sampleRate)
        assertEquals(2, info.channels)
        assertEquals(totalFrames.toLong(), info.totalFrames)
        assertEquals(100L, info.durationMs)

        // Read with negative startFrame to verify boundary zero-padding used by UVR trim
        val outL = FloatArray(600)
        val outR = FloatArray(600)
        RandomAccessFile(wavFile, "r").use { raf ->
            val read = WavFileIo.readStereoChunk(raf, info, startFrame = -100L, frameCount = 600, outL, outR)
            assertEquals(500, read)
        }
        assertEquals(0f, outL[0], 1e-6f)
        assertEquals(0f, outL[99], 1e-6f)
        assertTrue(abs(outL[150] - left[50]) < 1e-3f)
        assertTrue(abs(outR[150] - right[50]) < 1e-3f)
    }
}
