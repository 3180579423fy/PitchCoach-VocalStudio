package com.pitchcoach.core.separation

import com.pitchcoach.core.audio.WavFileIo
import com.pitchcoach.data.song.SongLibraryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

class SeparationPipelineTest {
    @Test
    fun bothModelSpecsProduceExact256StftFrames() {
        for (spec in listOf(MdxModelSpec.VOCALS_9703, MdxModelSpec.INST_HQ_4)) {
            val stft = StftProcessor(nFft = spec.nFft, hopLength = spec.hopLength)
            val signal = FloatArray(spec.chunkSize) { i ->
                (0.35 * sin(2.0 * PI * 330.0 * i / 44_100.0)).toFloat()
            }
            val result = stft.stft(signal)
            assertEquals("dimT mismatch for ${spec.id}", spec.dimT, result.numFrames)
            assertEquals("nBins mismatch for ${spec.id}", spec.nBins, result.nBins)
            assertTrue("nBins must be >= dimF for ${spec.id}", result.nBins >= spec.dimF)
        }
    }

    @Test
    fun overlapAddSinkPreservesExactLengthAndSampleAlignmentAcrossBothModels() {
        val testLengths = listOf(
            500,
            2_048,
            MdxModelSpec.INST_HQ_4.genSize,
            MdxModelSpec.INST_HQ_4.genSize + 1,
            MdxModelSpec.VOCALS_9703.genSize,
            MdxModelSpec.VOCALS_9703.genSize + 1,
            600_123,
        )

        for (totalFrames in testLengths) {
            val srcL = FloatArray(totalFrames) { i -> (0.6 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat() }
            val srcR = FloatArray(totalFrames) { i -> (0.5 * sin(2.0 * PI * 660.0 * i / 44_100.0)).toFloat() }

            val outVocals = runIdentityOverlapAdd(srcL, srcR, MdxModelSpec.VOCALS_9703)
            val outInst = runIdentityOverlapAdd(srcL, srcR, MdxModelSpec.INST_HQ_4)

            assertEquals("Vocals frame count mismatch for len=$totalFrames", totalFrames, outVocals.first.size)
            assertEquals("Inst frame count mismatch for len=$totalFrames", totalFrames, outInst.first.size)

            var maxErrV = 0f
            var maxErrI = 0f
            for (i in 0 until totalFrames) {
                maxErrV = maxOf(maxErrV, abs(outVocals.first[i] - srcL[i]), abs(outVocals.second[i] - srcR[i]))
                maxErrI = maxOf(maxErrI, abs(outInst.first[i] - srcL[i]), abs(outInst.second[i] - srcR[i]))
            }
            assertTrue("Vocals overlap-add drift for len=$totalFrames: $maxErrV", maxErrV < 1e-5f)
            assertTrue("Inst overlap-add drift for len=$totalFrames: $maxErrI", maxErrI < 1e-5f)
        }
    }

    @Test
    fun songLibraryCleansOrphanTmpAndSupportsSafeOriginalCacheCleanup() = runBlocking {
        val root = Files.createTempDirectory("pitchcoach_repo_test").toFile()
        try {
            // Create a dummy song with an orphan .tmp file before repo init
            val preSongId = "song_1"
            val songDir = File(root, preSongId).apply { mkdirs() }
            val origFile = File(songDir, "original.wav")
            val vocalsFile = File(songDir, "vocals.wav")
            val accompFile = File(songDir, "accompaniment.wav")
            val orphanTmp = File(songDir, "accompaniment.wav.tmp")

            writeDummyStereoWav(origFile, frames = 4096)
            orphanTmp.writeText("partial garbage")

            val repo = SongLibraryRepository(root)
            assertFalse("Orphan .tmp should be cleaned on repository init", orphanTmp.exists())

            repo.saveSongMetadata(
                songId = preSongId,
                title = "Test Song",
                durationMs = 100L,
                isSeparated = false,
            )

            // Must refuse to delete original.wav when stems are not yet generated
            val refusedBytes = repo.clearOriginalCache(preSongId)
            assertEquals(0L, refusedBytes)
            assertTrue("Original WAV must remain when not separated", origFile.exists())

            // Now simulate completed Dual-HQ separation
            writeDummyStereoWav(vocalsFile, frames = 4096)
            writeDummyStereoWav(accompFile, frames = 4096)
            val separated = repo.saveSongMetadata(
                songId = preSongId,
                title = "Test Song",
                durationMs = 100L,
                isSeparated = true,
                separationModeId = SeparationMode.DUAL_HQ.id,
            )
            assertTrue(separated.isSeparated)
            assertEquals("纯净双轨", separated.separationModeLabel)
            assertTrue(separated.hasOriginalCache)

            // Clear original.wav cache and verify song remains valid & scannable
            val freed = repo.clearOriginalCache(preSongId)
            assertTrue("Expected freed bytes > 0, got $freed", freed > 44L)
            assertFalse(origFile.exists())

            val reloadedRepo = SongLibraryRepository(root)
            val reloadedSong = reloadedRepo.getSong(preSongId)
            assertNotNull("Song must still load after clearing original.wav cache", reloadedSong)
            assertTrue(reloadedSong!!.isSeparated)
            assertFalse(reloadedSong.hasOriginalCache)
            assertEquals("纯净双轨", reloadedSong.separationModeLabel)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun runIdentityOverlapAdd(
        srcL: FloatArray,
        srcR: FloatArray,
        spec: MdxModelSpec,
    ): Pair<FloatArray, FloatArray> {
        val totalFrames = srcL.size.toLong()
        val genSize = spec.genSize
        val trim = spec.trim
        val chunkSize = spec.chunkSize
        val fadeFrames = UvrVocalSeparator.OVERLAP_FADE_FRAMES.coerceAtMost(genSize / 4)
        val stride = (genSize - fadeFrames).coerceAtLeast(1)
        val expectedSegs = UvrVocalSeparator.computeSegmentCount(totalFrames, genSize, stride)

        val outL = FloatArray(srcL.size)
        val outR = FloatArray(srcR.size)
        var outCursor = 0

        val sink = OverlapAddStereoSink(fadeFrames) { l, r, off, cnt ->
            l.copyInto(outL, destinationOffset = outCursor, startIndex = off, endIndex = off + cnt)
            r.copyInto(outR, destinationOffset = outCursor, startIndex = off, endIndex = off + cnt)
            outCursor += cnt
        }

        val chunkL = FloatArray(chunkSize)
        val chunkR = FloatArray(chunkSize)
        var framePos = 0L
        var actualSegs = 0
        while (framePos < totalFrames) {
            actualSegs += 1
            chunkL.fill(0f)
            chunkR.fill(0f)
            for (i in 0 until chunkSize) {
                val srcIdx = (framePos - trim + i).toInt()
                if (srcIdx in srcL.indices) {
                    chunkL[i] = srcL[srcIdx]
                    chunkR[i] = srcR[srcIdx]
                }
            }
            val validFrames = min(genSize.toLong(), totalFrames - framePos).toInt()
            val isLast = (framePos + validFrames >= totalFrames)
            sink.pushSegment(chunkL, chunkR, offset = trim, validFrames = validFrames, isLast = isLast)
            if (isLast) break
            framePos += stride
        }

        assertEquals("Segment count prediction mismatch for ${spec.id} len=$totalFrames", expectedSegs, actualSegs)
        assertEquals(totalFrames, sink.writtenFrames)
        assertEquals(srcL.size, outCursor)
        return outL to outR
    }

    private fun writeDummyStereoWav(file: File, frames: Int) {
        WavFileIo.StreamingWriter(file, sampleRate = 44_100, channels = 2).use { writer ->
            val l = FloatArray(frames) { 0.1f }
            val r = FloatArray(frames) { -0.1f }
            writer.writeStereo(l, r)
        }
    }
}
