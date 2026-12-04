package com.pitchcoach.core.music

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.pitchcoach.core.pitch.TimedPitchPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

enum class VocalExerciseType(
    val title: String,
    val description: String,
    val semitoneOffsets: List<Int>,
    val noteDurationMs: Long,
) {
    FIVE_NOTE_SCALE(
        title = "五度音阶爬音",
        description = "1-2-3-4-5-4-3-2-1 经典开声",
        semitoneOffsets = listOf(0, 2, 4, 5, 7, 5, 4, 2, 0),
        noteDurationMs = 750L,
    ),
    MAJOR_ARPEGGIO(
        title = "大三和弦琶音",
        description = "1-3-5-8-5-3-1 音准与共鸣切换",
        semitoneOffsets = listOf(0, 4, 7, 12, 7, 4, 0),
        noteDurationMs = 850L,
    ),
    OCTAVE_JUMP(
        title = "八度跳进",
        description = "低音到高音快速精准落点",
        semitoneOffsets = listOf(0, 12, 0, 12, 0),
        noteDurationMs = 1_000L,
    ),
    SUSTAIN_BREATH(
        title = "长音稳气挑战",
        description = "连续 5 秒保持音准与气息平稳",
        semitoneOffsets = listOf(0, 0, 0, 0, 0),
        noteDurationMs = 1_000L,
    ),
}

data class ExerciseNoteStep(
    val startMs: Long,
    val endMs: Long,
    val midi: Int,
    val frequencyHz: Float,
    val noteName: String,
)

object VocalExerciseEngine {
    val ROOT_OPTIONS: List<Pair<Int, String>> = listOf(
        53 to "F3",
        55 to "G3",
        57 to "A3",
        60 to "C4",
        62 to "D4",
        64 to "E4",
    )

    fun midiToFrequencyHz(midi: Int): Float = (440.0 * 2.0.pow((midi - 69) / 12.0)).toFloat()

    fun buildSteps(
        type: VocalExerciseType,
        rootMidi: Int = 60,
    ): List<ExerciseNoteStep> {
        var cursor = 0L
        return type.semitoneOffsets.map { offset ->
            val midi = (rootMidi + offset).coerceIn(36, 84)
            val start = cursor
            val end = cursor + type.noteDurationMs
            cursor = end
            ExerciseNoteStep(
                startMs = start,
                endMs = end,
                midi = midi,
                frequencyHz = midiToFrequencyHz(midi),
                noteName = NoteMapper.noteNameWithOctave(midi),
            )
        }
    }

    /** Converts exercise steps into dense 50 ms TimedPitchPoints for PitchTimelineCanvas. */
    fun buildReferenceTimeline(
        steps: List<ExerciseNoteStep>,
        timeOffsetMs: Long = 0L,
        stepMs: Long = 50L,
    ): List<TimedPitchPoint> {
        val points = ArrayList<TimedPitchPoint>()
        for (step in steps) {
            var t = step.startMs
            while (t < step.endMs - 20L) {
                points.add(
                    TimedPitchPoint(
                        timeMs = timeOffsetMs + t,
                        frequencyHz = step.frequencyHz,
                        midi = step.midi.toFloat(),
                        noteName = step.noteName,
                        rms = 0.25f,
                        db = -12f,
                        confidence = 1f,
                        isVoiced = true,
                    )
                )
                t += stepMs
            }
        }
        return points
    }
}

/**
 * Warm multi-harmonic piano tone synthesizer for guided vocal warmup playback.
 */
object PianoSynthPlayer {
    private const val SAMPLE_RATE = 44_100

    suspend fun playExercise(
        steps: List<ExerciseNoteStep>,
        onStepChanged: (ExerciseNoteStep, Long) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        if (steps.isEmpty()) return@withContext
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf * 2, 8_192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        try {
            track.play()
            for (step in steps) {
                currentCoroutineContext().ensureActive()
                onStepChanged(step, step.startMs)
                val durationSamples = (((step.endMs - step.startMs) * SAMPLE_RATE) / 1000L).toInt().coerceAtLeast(1)
                val pcm = synthesizePianoNote(step.frequencyHz, durationSamples)
                var offset = 0
                val chunk = 2_048
                while (offset < pcm.size) {
                    currentCoroutineContext().ensureActive()
                    val count = minOf(chunk, pcm.size - offset)
                    track.write(pcm, offset, count, AudioTrack.WRITE_BLOCKING)
                    offset += count
                }
            }
        } finally {
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
        }
    }

    private fun synthesizePianoNote(freqHz: Float, numSamples: Int): ShortArray {
        val out = ShortArray(numSamples)
        val attackSamples = (SAMPLE_RATE * 0.015f).toInt().coerceAtLeast(1)
        val releaseSamples = (SAMPLE_RATE * 0.06f).toInt().coerceAtLeast(1)
        val omega = 2.0 * PI * freqHz / SAMPLE_RATE

        for (i in 0 until numSamples) {
            val tSec = i.toDouble() / SAMPLE_RATE
            val decay = exp(-2.4 * tSec)
            val env = when {
                i < attackSamples -> i.toDouble() / attackSamples
                i > numSamples - releaseSamples -> ((numSamples - i).toDouble() / releaseSamples).coerceAtLeast(0.0)
                else -> 1.0
            } * decay

            // Warm piano-like additive harmonics (fundamental + 2nd + 3rd + soft 4th)
            val wave = (
                1.00 * sin(omega * i) +
                    0.42 * sin(2.0 * omega * i) * exp(-1.5 * tSec) +
                    0.18 * sin(3.0 * omega * i) * exp(-2.8 * tSec) +
                    0.07 * sin(4.0 * omega * i) * exp(-4.0 * tSec)
                ) * 0.28 * env

            out[i] = (wave * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
