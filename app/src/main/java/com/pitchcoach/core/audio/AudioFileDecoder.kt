package com.pitchcoach.core.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Decodes local Android audio URIs (MP3, WAV, M4A/AAC, FLAC, OGG, OPUS) to a normalized
 * 44,100 Hz 16-bit stereo PCM WAV file using platform MediaExtractor + MediaCodec.
 */
object AudioFileDecoder {
    const val TARGET_SAMPLE_RATE = WavFileIo.STANDARD_SAMPLE_RATE
    private const val CODEC_TIMEOUT_US = 10_000L

    data class DecodedAudioInfo(
        val displayName: String,
        val wavFile: File,
        val durationMs: Long,
        val sampleRate: Int,
        val channels: Int,
    )

    fun queryDisplayName(context: Context, uri: Uri): String {
        val cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = it.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "未命名音频"
    }

    suspend fun decodeToStereo44kWav(
        context: Context,
        uri: Uri,
        outputWavFile: File,
        onProgress: (Float) -> Unit = {},
    ): DecodedAudioInfo = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(context, uri)
        val tempFile = File(outputWavFile.parentFile, "${outputWavFile.name}.tmp")
        tempFile.delete()

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = format
                    break
                }
            }
            require(audioTrackIndex >= 0 && inputFormat != null) { "所选文件中未找到可解码的音频轨道" }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            val estimatedDurationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            var srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(inputFormat, null, null, 0)
                start()
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var resampler = StreamingStereoResampler(srcSampleRate, TARGET_SAMPLE_RATE)

            WavFileIo.StreamingWriter(tempFile, TARGET_SAMPLE_RATE, channels = 2).use { writer ->
                while (!outputEos) {
                    currentCoroutineContext().ensureActive()

                    if (!inputEos) {
                        val inIdx = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                val pts = extractor.sampleTime
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                                if (estimatedDurationUs > 0L && pts >= 0L) {
                                    onProgress((pts.toFloat() / estimatedDurationUs).coerceIn(0f, 0.98f))
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            val newRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            val newCh = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (newRate != srcSampleRate) {
                                srcSampleRate = newRate
                                resampler = StreamingStereoResampler(srcSampleRate, TARGET_SAMPLE_RATE)
                            }
                            srcChannels = newCh
                        }
                        outIdx >= 0 -> {
                            if (bufferInfo.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)!!
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val totalShorts = shortBuf.remaining()
                                val pcmShorts = ShortArray(totalShorts)
                                shortBuf.get(pcmShorts)

                                val frames = totalShorts / srcChannels.coerceAtLeast(1)
                                if (frames > 0) {
                                    val left = FloatArray(frames)
                                    val right = FloatArray(frames)
                                    if (srcChannels == 1) {
                                        for (f in 0 until frames) {
                                            val v = (pcmShorts[f] / 32768f).coerceIn(-1f, 1f)
                                            left[f] = v
                                            right[f] = v
                                        }
                                    } else {
                                        var idx = 0
                                        for (f in 0 until frames) {
                                            left[f] = (pcmShorts[idx] / 32768f).coerceIn(-1f, 1f)
                                            right[f] = (pcmShorts[idx + 1] / 32768f).coerceIn(-1f, 1f)
                                            idx += srcChannels
                                        }
                                    }
                                    if (srcSampleRate == TARGET_SAMPLE_RATE) {
                                        writer.writeStereo(left, right, 0, frames)
                                    } else {
                                        val (rL, rR, count) = resampler.process(left, right, frames)
                                        if (count > 0) {
                                            writer.writeStereo(rL, rR, 0, count)
                                        }
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputEos = true
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }

        if (outputWavFile.exists()) outputWavFile.delete()
        check(tempFile.renameTo(outputWavFile)) { "保存解码音频失败" }

        val info = WavFileIo.readInfo(outputWavFile)
        onProgress(1f)
        DecodedAudioInfo(
            displayName = displayName,
            wavFile = outputWavFile,
            durationMs = info.durationMs,
            sampleRate = info.sampleRate,
            channels = info.channels,
        )
    }

    /**
     * Stateful linear resampler for smooth cross-chunk resampling from arbitrary rates (e.g. 48kHz / 32kHz / 22.05kHz)
     * to 44,100 Hz without boundary clicks.
     */
    private class StreamingStereoResampler(
        srcRate: Int,
        dstRate: Int,
    ) {
        private val ratio = srcRate.toDouble() / dstRate.toDouble()
        private var fracPos = 0.0
        private var prevL = 0f
        private var prevR = 0f
        private var hasPrev = false

        fun process(inL: FloatArray, inR: FloatArray, frameCount: Int): Triple<FloatArray, FloatArray, Int> {
            if (frameCount <= 0) return Triple(FloatArray(0), FloatArray(0), 0)
            val estOut = ((frameCount / ratio) + 4).toInt().coerceAtLeast(1)
            val outL = FloatArray(estOut)
            val outR = FloatArray(estOut)
            var outCount = 0

            var pos = fracPos
            while (pos < frameCount - 1) {
                val i0 = floor(pos).toInt()
                val alpha = (pos - i0).toFloat()
                val l0 = if (i0 < 0) prevL else inL[i0]
                val r0 = if (i0 < 0) prevR else inR[i0]
                val l1 = inL[i0 + 1]
                val r1 = inR[i0 + 1]

                if (outCount < outL.size) {
                    outL[outCount] = l0 + (l1 - l0) * alpha
                    outR[outCount] = r0 + (r1 - r0) * alpha
                    outCount++
                }
                pos += ratio
            }

            prevL = inL[frameCount - 1]
            prevR = inR[frameCount - 1]
            hasPrev = true
            fracPos = pos - frameCount
            return Triple(outL, outR, outCount)
        }
    }
}
