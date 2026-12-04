package com.pitchcoach.core.pitch

import com.pitchcoach.core.audio.AudioFrame
import com.pitchcoach.core.audio.VocalBandpassFilter
import com.pitchcoach.core.audio.VolumeAnalyzer
import com.pitchcoach.core.audio.WavFileIo
import com.pitchcoach.core.music.NoteMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * One timestamped pitch + loudness observation from a song track or user vocal take.
 */
data class TimedPitchPoint(
    val timeMs: Long,
    val frequencyHz: Float?,
    val midi: Float?,
    val noteName: String?,
    val rms: Float,
    val db: Float,
    val confidence: Float,
    val isVoiced: Boolean,
)

/**
 * Extracts a vocal-focused pitch & loudness timeline from a WAV track (ideally the separated vocals stem)
 * using bandpass filtering (70 Hz - 1,150 Hz) + Hybrid YIN/MPM detection.
 */
object TrackPitchExtractor {
    private const val WINDOW_SAMPLES = 4_096
    private const val HOP_SAMPLES = 2_205 // 50 ms at 44.1 kHz
    private const val VOCAL_MIN_HZ = 65f
    private const val VOCAL_MAX_HZ = 1_150f

    suspend fun extract(
        wavFile: File,
        onProgress: (Float) -> Unit = {},
    ): List<TimedPitchPoint> = withContext(Dispatchers.Default) {
        val info = WavFileIo.readInfo(wavFile)
        val totalFrames = info.totalFrames
        if (totalFrames < WINDOW_SAMPLES) return@withContext emptyList()

        val detector = HybridPitchDetector(
            yinDetector = YinPitchDetector(
                minFrequencyHz = VOCAL_MIN_HZ,
                maxFrequencyHz = VOCAL_MAX_HZ,
                threshold = 0.16f,
                silenceRmsThreshold = 0.008f,
                minConfidence = 0.55f,
            ),
            mpmDetector = MpmPitchDetector(
                minFrequencyHz = VOCAL_MIN_HZ,
                maxFrequencyHz = VOCAL_MAX_HZ,
                silenceRmsThreshold = 0.008f,
                minClarity = 0.68f,
            ),
        )
        val smoother = PitchSmoother()
        val bandpass = VocalBandpassFilter(sampleRate = info.sampleRate)
        val points = ArrayList<TimedPitchPoint>((totalFrames / HOP_SAMPLES).toInt() + 1)

        val monoWindow = FloatArray(WINDOW_SAMPLES)
        val readBuf = ByteArray(WINDOW_SAMPLES * info.bytesPerFrame)

        RandomAccessFile(wavFile, "r").use { raf ->
            var pos = 0L
            while (pos + WINDOW_SAMPLES <= totalFrames) {
                currentCoroutineContext().ensureActive()

                val read = WavFileIo.readMonoChunk(
                    raf = raf,
                    info = info,
                    startFrame = pos,
                    frameCount = WINDOW_SAMPLES,
                    monoOut = monoWindow,
                    byteBuffer = readBuf,
                )
                if (read < WINDOW_SAMPLES / 2) break

                val rawRms = VolumeAnalyzer.rms(monoWindow)
                val db = VocalBandpassFilter.rmsToDb(rawRms)
                val timeMs = ((pos + WINDOW_SAMPLES / 2) * 1000L) / info.sampleRate

                if (rawRms < 0.009f) {
                    smoother.reset()
                    points.add(
                        TimedPitchPoint(
                            timeMs = timeMs,
                            frequencyHz = null,
                            midi = null,
                            noteName = null,
                            rms = rawRms,
                            db = db,
                            confidence = 0f,
                            isVoiced = false,
                        )
                    )
                } else {
                    bandpass.reset()
                    val filtered = bandpass.process(monoWindow)
                    val filteredRms = VolumeAnalyzer.rms(filtered)
                    val frame = AudioFrame(
                        samples = filtered,
                        sampleRate = info.sampleRate,
                        timestampMs = timeMs,
                        rms = filteredRms,
                    )
                    val detected = detector.detect(frame)
                    val smoothed = smoother.smooth(detected)
                    val note = smoothed.frequencyHz?.let(NoteMapper::estimate)
                    val voiced = smoothed.isVoiced && note != null
                    points.add(
                        TimedPitchPoint(
                            timeMs = timeMs,
                            frequencyHz = if (voiced) smoothed.frequencyHz else null,
                            midi = if (voiced && note != null) note.midi + note.cents / 100f else null,
                            noteName = if (voiced && note != null) "${note.noteName}${note.octave}" else null,
                            rms = rawRms,
                            db = db,
                            confidence = smoothed.confidence,
                            isVoiced = voiced,
                        )
                    )
                }

                pos += HOP_SAMPLES
                if (points.size % 25 == 0) {
                    onProgress((pos.toFloat() / totalFrames).coerceIn(0f, 0.99f))
                }
            }
        }
        onProgress(1f)
        points
    }

    /** Binary-searches the nearest reference pitch point within [toleranceMs]. */
    fun findAtTime(points: List<TimedPitchPoint>, timeMs: Long, toleranceMs: Long = 120L): TimedPitchPoint? {
        if (points.isEmpty()) return null
        var low = 0
        var high = points.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val t = points[mid].timeMs
            when {
                t < timeMs -> low = mid + 1
                t > timeMs -> high = mid - 1
                else -> return points[mid]
            }
        }
        val candidates = listOfNotNull(
            points.getOrNull(low),
            points.getOrNull(low - 1),
        )
        return candidates
            .minByOrNull { kotlin.math.abs(it.timeMs - timeMs) }
            ?.takeIf { kotlin.math.abs(it.timeMs - timeMs) <= toleranceMs }
    }
}
