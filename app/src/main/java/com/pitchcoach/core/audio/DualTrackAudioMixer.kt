package com.pitchcoach.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Sample-accurate dual-track real-time stereo audio mixer backed by Android AudioTrack.
 *
 * Features:
 * - Independent real-time gain sliders (0%..150%) with click-free gain ramping & soft limiting
 * - Native Android Sonic time-stretching (0.7x..1.2x) & pitch-shifting (-6..+6 semitones)
 * - Optional secondary track offset for synced follow-along recording + accompaniment replay
 * - AB loop playback, instant seek, AudioFocus & headphone-unplug auto-pause
 */
class DualTrackAudioMixer(
    private val scope: CoroutineScope,
    context: Context? = null,
) {
    private var primaryFile: File? = null
    private var secondaryFile: File? = null
    private var primaryInfo: WavInfo? = null
    private var secondaryInfo: WavInfo? = null
    private var isDualTrack: Boolean = false
    private var secondaryOffsetFrames: Long = 0L

    private val audioSystemController: AudioSystemController? = context?.let { ctx ->
        AudioSystemController(ctx.applicationContext) {
            scope.launch { pause() }
        }
    }

    @Volatile
    private var targetVocalGain: Float = 1.0f

    @Volatile
    private var targetAccompGain: Float = 1.0f

    @Volatile
    private var targetSpeed: Float = 1.0f

    @Volatile
    private var targetSemitoneShift: Int = 0

    @Volatile
    private var playbackParamsDirty: Boolean = false

    @Volatile
    private var currentFrame: Long = 0L

    @Volatile
    private var pendingSeekFrame: Long = -1L

    @Volatile
    private var loopStartFrame: Long = -1L

    @Volatile
    private var loopEndFrame: Long = -1L

    @Volatile
    private var shouldPlay: Boolean = false

    private var playbackJob: Job? = null
    private var onTrackCompleted: (() -> Unit)? = null

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    fun setOnTrackCompleted(listener: (() -> Unit)?) {
        onTrackCompleted = listener
    }

    suspend fun loadSingleTrack(file: File) {
        stop()
        val info = WavFileIo.readInfo(file)
        primaryFile = file
        secondaryFile = null
        primaryInfo = info
        secondaryInfo = null
        isDualTrack = false
        secondaryOffsetFrames = 0L
        currentFrame = 0L
        loopStartFrame = -1L
        loopEndFrame = -1L
        _positionMs.value = 0L
        _durationMs.value = info.durationMs
    }

    suspend fun loadSeparatedTracks(
        vocalsFile: File,
        accompanimentFile: File,
        secondaryStartOffsetMs: Long = 0L,
    ) {
        stop()
        val vInfo = WavFileIo.readInfo(vocalsFile)
        val aInfo = WavFileIo.readInfo(accompanimentFile)
        primaryFile = vocalsFile
        secondaryFile = accompanimentFile
        primaryInfo = vInfo
        secondaryInfo = aInfo
        isDualTrack = true
        secondaryOffsetFrames = (secondaryStartOffsetMs * aInfo.sampleRate) / 1000L
        currentFrame = 0L
        loopStartFrame = -1L
        loopEndFrame = -1L
        _positionMs.value = 0L
        _durationMs.value = if (secondaryStartOffsetMs == 0L) {
            min(vInfo.durationMs, aInfo.durationMs)
        } else {
            vInfo.durationMs
        }
    }

    fun setGains(vocalGain: Float, accompanimentGain: Float) {
        targetVocalGain = vocalGain.coerceIn(0f, 1.5f)
        targetAccompGain = accompanimentGain.coerceIn(0f, 1.5f)
    }

    fun setTempoAndPitch(speed: Float, semitoneShift: Int) {
        targetSpeed = speed.coerceIn(0.7f, 1.25f)
        targetSemitoneShift = semitoneShift.coerceIn(-6, 6)
        playbackParamsDirty = true
    }

    fun setLoopRange(startMs: Long?, endMs: Long?) {
        val info = primaryInfo ?: return
        if (startMs == null || endMs == null || endMs <= startMs + 300L) {
            loopStartFrame = -1L
            loopEndFrame = -1L
        } else {
            loopStartFrame = ((startMs * info.sampleRate) / 1000L).coerceIn(0L, info.totalFrames)
            loopEndFrame = ((endMs * info.sampleRate) / 1000L).coerceIn(loopStartFrame + 1, info.totalFrames)
        }
    }

    fun seekTo(positionMs: Long) {
        val info = primaryInfo ?: return
        val clampedMs = positionMs.coerceIn(0L, _durationMs.value)
        val targetFrame = ((clampedMs * info.sampleRate) / 1000L).coerceIn(0L, info.totalFrames)
        currentFrame = targetFrame
        pendingSeekFrame = targetFrame
        _positionMs.value = clampedMs
    }

    fun play() {
        val pFile = primaryFile ?: return
        val pInfo = primaryInfo ?: return
        if (playbackJob?.isActive == true) return

        val totalFrames = if (isDualTrack && secondaryOffsetFrames == 0L) {
            min(pInfo.totalFrames, secondaryInfo?.totalFrames ?: pInfo.totalFrames)
        } else {
            pInfo.totalFrames
        }
        if (currentFrame >= totalFrames) {
            currentFrame = 0L
            _positionMs.value = 0L
        }

        audioSystemController?.requestFocusAndListen()
        shouldPlay = true
        _isPlaying.value = true

        playbackJob = scope.launch(Dispatchers.IO) {
            val sampleRate = pInfo.sampleRate
            val minBufBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufferBytes = max(minBufBytes * 2, CHUNK_FRAMES * 4 * 2)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val vocalL = FloatArray(CHUNK_FRAMES)
            val vocalR = FloatArray(CHUNK_FRAMES)
            val accompL = FloatArray(CHUNK_FRAMES)
            val accompR = FloatArray(CHUNK_FRAMES)
            val readBuf1 = ByteArray(CHUNK_FRAMES * pInfo.bytesPerFrame)
            val readBuf2 = ByteArray(CHUNK_FRAMES * (secondaryInfo?.bytesPerFrame ?: 4))
            val outShorts = ShortArray(CHUNK_FRAMES * 2)

            var smoothVocalGain = targetVocalGain
            var smoothAccompGain = targetAccompGain
            var completedNaturally = false

            var raf1: RandomAccessFile? = null
            var raf2: RandomAccessFile? = null
            try {
                raf1 = RandomAccessFile(pFile, "r")
                if (isDualTrack && secondaryFile != null) {
                    raf2 = RandomAccessFile(secondaryFile, "r")
                }

                applyPlaybackParams(track)
                playbackParamsDirty = false
                track.play()
                var frameCursor = currentFrame

                while (isActive && shouldPlay) {
                    if (playbackParamsDirty) {
                        playbackParamsDirty = false
                        applyPlaybackParams(track)
                    }

                    val seekReq = pendingSeekFrame
                    if (seekReq >= 0L) {
                        pendingSeekFrame = -1L
                        frameCursor = seekReq
                        runCatching {
                            track.pause()
                            track.flush()
                            applyPlaybackParams(track)
                            track.play()
                        }
                    }

                    val loopStart = loopStartFrame
                    val loopEnd = loopEndFrame
                    val effectiveEnd = if (loopStart >= 0L && loopEnd > loopStart) {
                        min(loopEnd, totalFrames)
                    } else {
                        totalFrames
                    }

                    if (frameCursor >= effectiveEnd) {
                        if (loopStart >= 0L && loopEnd > loopStart) {
                            frameCursor = loopStart
                            continue
                        } else {
                            completedNaturally = true
                            break
                        }
                    }

                    val framesToRead = min(CHUNK_FRAMES.toLong(), effectiveEnd - frameCursor).toInt()
                    val read1 = WavFileIo.readStereoChunk(
                        raf = raf1,
                        info = pInfo,
                        startFrame = frameCursor,
                        frameCount = framesToRead,
                        leftOut = vocalL,
                        rightOut = vocalR,
                        byteBuffer = readBuf1,
                    )
                    if (read1 <= 0) {
                        completedNaturally = true
                        break
                    }

                    if (isDualTrack && raf2 != null && secondaryInfo != null) {
                        WavFileIo.readStereoChunk(
                            raf = raf2,
                            info = secondaryInfo!!,
                            startFrame = frameCursor + secondaryOffsetFrames,
                            frameCount = read1,
                            leftOut = accompL,
                            rightOut = accompR,
                            byteBuffer = readBuf2,
                        )
                    }

                    val tgtV = targetVocalGain
                    val tgtA = targetAccompGain
                    var outIdx = 0
                    if (isDualTrack) {
                        for (i in 0 until read1) {
                            smoothVocalGain += (tgtV - smoothVocalGain) * GAIN_SMOOTH_ALPHA
                            smoothAccompGain += (tgtA - smoothAccompGain) * GAIN_SMOOTH_ALPHA
                            val mixL = softLimit(vocalL[i] * smoothVocalGain + accompL[i] * smoothAccompGain)
                            val mixR = softLimit(vocalR[i] * smoothVocalGain + accompR[i] * smoothAccompGain)
                            outShorts[outIdx++] = (mixL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            outShorts[outIdx++] = (mixR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        }
                    } else {
                        val master = max(tgtV, tgtA).coerceIn(0f, 1.5f)
                        for (i in 0 until read1) {
                            smoothVocalGain += (master - smoothVocalGain) * GAIN_SMOOTH_ALPHA
                            val mixL = softLimit(vocalL[i] * smoothVocalGain)
                            val mixR = softLimit(vocalR[i] * smoothVocalGain)
                            outShorts[outIdx++] = (mixL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            outShorts[outIdx++] = (mixR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        }
                    }

                    track.write(outShorts, 0, read1 * 2, AudioTrack.WRITE_BLOCKING)
                    frameCursor += read1
                    currentFrame = frameCursor
                    _positionMs.value = (frameCursor * 1000L) / sampleRate
                }
            } finally {
                shouldPlay = false
                _isPlaying.value = false
                audioSystemController?.abandonFocus()
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                    track.release()
                }
                runCatching { raf1?.close() }
                runCatching { raf2?.close() }
                if (completedNaturally) {
                    currentFrame = 0L
                    _positionMs.value = 0L
                    onTrackCompleted?.invoke()
                }
            }
        }
    }

    suspend fun pause() {
        shouldPlay = false
        playbackJob?.cancelAndJoin()
        playbackJob = null
        _isPlaying.value = false
        audioSystemController?.abandonFocus()
    }

    suspend fun stop() {
        pause()
        currentFrame = 0L
        pendingSeekFrame = -1L
        _positionMs.value = 0L
    }

    private fun applyPlaybackParams(track: AudioTrack) {
        val pitchFactor = 2.0.pow(targetSemitoneShift / 12.0).toFloat().coerceIn(0.5f, 2.0f)
        val speed = targetSpeed.coerceIn(0.7f, 1.25f)
        runCatching {
            val params = PlaybackParams()
                .setSpeed(speed)
                .setPitch(pitchFactor)
            track.playbackParams = params
        }
    }

    private fun softLimit(x: Float): Float {
        return if (x > 0.92f || x < -0.92f) {
            tanh(x.toDouble()).toFloat()
        } else {
            x
        }
    }

    companion object {
        private const val CHUNK_FRAMES = 2_048 // ~46 ms low-latency mixer block
        private const val GAIN_SMOOTH_ALPHA = 0.004f
    }
}
