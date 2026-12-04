package com.pitchcoach.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Crisp woodblock-style metronome supporting 40..200 BPM and 3/4 or 4/4 time signatures.
 */
class MetronomePlayer(
    private val scope: CoroutineScope,
) {
    @Volatile
    private var bpm: Int = 90

    @Volatile
    private var beatsPerBar: Int = 4

    private var job: Job? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _currentBeat = MutableStateFlow(0)
    val currentBeat: StateFlow<Int> = _currentBeat.asStateFlow()

    private val accentClick: ShortArray = buildWoodblockClick(freqHz = 1_550.0, gain = 0.65)
    private val normalClick: ShortArray = buildWoodblockClick(freqHz = 1_050.0, gain = 0.42)

    fun setBpm(newBpm: Int) {
        bpm = newBpm.coerceIn(40, 200)
    }

    fun setBeatsPerBar(beats: Int) {
        beatsPerBar = beats.coerceIn(2, 6)
    }

    fun toggle() {
        if (_isRunning.value) stop() else start()
    }

    fun start() {
        if (job?.isActive == true) return
        _isRunning.value = true
        job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(max(minBuf, accentClick.size * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            try {
                track.play()
                var beatIndex = 0
                while (isActive) {
                    val barLen = beatsPerBar
                    val beatNum = (beatIndex % barLen) + 1
                    _currentBeat.value = beatNum

                    val click = if (beatNum == 1) accentClick else normalClick
                    val startMs = System.currentTimeMillis()
                    track.write(click, 0, click.size, AudioTrack.WRITE_BLOCKING)
                    beatIndex++

                    val intervalMs = (60_000L / bpm.coerceIn(40, 200))
                    val elapsed = System.currentTimeMillis() - startMs
                    val sleepMs = (intervalMs - elapsed).coerceAtLeast(20L)
                    delay(sleepMs)
                }
            } finally {
                _isRunning.value = false
                _currentBeat.value = 0
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                    track.release()
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _isRunning.value = false
        _currentBeat.value = 0
    }

    private fun buildWoodblockClick(freqHz: Double, gain: Double): ShortArray {
        val len = (SAMPLE_RATE * 0.032).toInt() // 32 ms crisp click
        return ShortArray(len) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-120.0 * t)
            val s = (sin(2.0 * PI * freqHz * t) + 0.35 * sin(2.0 * PI * freqHz * 2.1 * t)) * gain * env
            (s * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 44_100
    }
}
