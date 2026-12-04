package com.pitchcoach.core.audio

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.min

data class WavInfo(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataOffsetBytes: Long,
    val dataSizeBytes: Long,
) {
    val bytesPerFrame: Int get() = channels * (bitsPerSample / 8)
    val totalFrames: Long get() = if (bytesPerFrame > 0) dataSizeBytes / bytesPerFrame else 0L
    val durationMs: Long get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
}

object WavFileIo {
    const val STANDARD_SAMPLE_RATE = 44_100
    private const val HEADER_SIZE = 44

    fun readInfo(file: File): WavInfo {
        RandomAccessFile(file, "r").use { raf ->
            require(raf.length() >= HEADER_SIZE) { "Invalid WAV file: too short (${file.name})" }
            val riff = readAscii(raf, 4)
            require(riff == "RIFF") { "Not a RIFF WAV file: $riff" }
            raf.skipBytes(4) // chunk size
            val wave = readAscii(raf, 4)
            require(wave == "WAVE") { "Not a WAVE file: $wave" }

            var sampleRate = STANDARD_SAMPLE_RATE
            var channels = 1
            var bitsPerSample = 16
            var dataOffset = -1L
            var dataSize = 0L

            while (raf.filePointer + 8 <= raf.length()) {
                val chunkId = readAscii(raf, 4)
                val chunkSize = readIntLe(raf).toLong() and 0xFFFFFFFFL
                val chunkDataStart = raf.filePointer
                when (chunkId) {
                    "fmt " -> {
                        val audioFormat = readShortLe(raf)
                        require(audioFormat == 1) { "Unsupported WAV audio format: $audioFormat (PCM required)" }
                        channels = readShortLe(raf)
                        sampleRate = readIntLe(raf)
                        raf.skipBytes(6) // byteRate + blockAlign
                        bitsPerSample = readShortLe(raf)
                    }
                    "data" -> {
                        dataOffset = chunkDataStart
                        dataSize = min(chunkSize, raf.length() - chunkDataStart)
                        break
                    }
                }
                val nextPos = chunkDataStart + chunkSize + (chunkSize and 1L)
                if (nextPos > raf.length()) break
                raf.seek(nextPos)
            }

            require(dataOffset >= 0) { "WAV file missing data chunk: ${file.name}" }
            require(bitsPerSample == 16) { "Only 16-bit PCM WAV supported, got $bitsPerSample" }
            return WavInfo(
                sampleRate = sampleRate,
                channels = channels,
                bitsPerSample = bitsPerSample,
                dataOffsetBytes = dataOffset,
                dataSizeBytes = dataSize,
            )
        }
    }

    /**
     * Reads [frameCount] frames starting from [startFrame] into stereo [leftOut] and [rightOut].
     * Frames outside [0, info.totalFrames) are zero-filled.
     * Returns actual number of in-range frames read.
     */
    fun readStereoChunk(
        raf: RandomAccessFile,
        info: WavInfo,
        startFrame: Long,
        frameCount: Int,
        leftOut: FloatArray,
        rightOut: FloatArray,
        byteBuffer: ByteArray = ByteArray(frameCount * info.bytesPerFrame),
    ): Int {
        leftOut.fill(0f, 0, min(frameCount, leftOut.size))
        rightOut.fill(0f, 0, min(frameCount, rightOut.size))

        if (frameCount <= 0 || startFrame >= info.totalFrames) return 0

        val validStart = startFrame.coerceAtLeast(0L)
        val outOffset = (validStart - startFrame).toInt()
        val availableFrames = (info.totalFrames - validStart).coerceAtMost((frameCount - outOffset).toLong()).toInt()
        if (availableFrames <= 0) return 0

        val bytesToRead = availableFrames * info.bytesPerFrame
        val buf = if (byteBuffer.size >= bytesToRead) byteBuffer else ByteArray(bytesToRead)

        raf.seek(info.dataOffsetBytes + validStart * info.bytesPerFrame)
        var totalRead = 0
        while (totalRead < bytesToRead) {
            val r = raf.read(buf, totalRead, bytesToRead - totalRead)
            if (r <= 0) break
            totalRead += r
        }

        val framesRead = totalRead / info.bytesPerFrame
        if (info.channels == 1) {
            var bi = 0
            for (i in 0 until framesRead) {
                val sample = pcm16ToFloat(buf[bi], buf[bi + 1])
                leftOut[outOffset + i] = sample
                rightOut[outOffset + i] = sample
                bi += 2
            }
        } else {
            var bi = 0
            val stride = info.bytesPerFrame
            for (i in 0 until framesRead) {
                leftOut[outOffset + i] = pcm16ToFloat(buf[bi], buf[bi + 1])
                rightOut[outOffset + i] = pcm16ToFloat(buf[bi + 2], buf[bi + 3])
                bi += stride
            }
        }
        return framesRead
    }

    /**
     * Reads [frameCount] mono-downmixed frames starting from [startFrame].
     */
    fun readMonoChunk(
        raf: RandomAccessFile,
        info: WavInfo,
        startFrame: Long,
        frameCount: Int,
        monoOut: FloatArray,
        byteBuffer: ByteArray = ByteArray(frameCount * info.bytesPerFrame),
    ): Int {
        monoOut.fill(0f, 0, min(frameCount, monoOut.size))
        if (frameCount <= 0 || startFrame >= info.totalFrames) return 0

        val validStart = startFrame.coerceAtLeast(0L)
        val outOffset = (validStart - startFrame).toInt()
        val availableFrames = (info.totalFrames - validStart).coerceAtMost((frameCount - outOffset).toLong()).toInt()
        if (availableFrames <= 0) return 0

        val bytesToRead = availableFrames * info.bytesPerFrame
        val buf = if (byteBuffer.size >= bytesToRead) byteBuffer else ByteArray(bytesToRead)

        raf.seek(info.dataOffsetBytes + validStart * info.bytesPerFrame)
        var totalRead = 0
        while (totalRead < bytesToRead) {
            val r = raf.read(buf, totalRead, bytesToRead - totalRead)
            if (r <= 0) break
            totalRead += r
        }

        val framesRead = totalRead / info.bytesPerFrame
        if (info.channels == 1) {
            var bi = 0
            for (i in 0 until framesRead) {
                monoOut[outOffset + i] = pcm16ToFloat(buf[bi], buf[bi + 1])
                bi += 2
            }
        } else {
            var bi = 0
            val stride = info.bytesPerFrame
            for (i in 0 until framesRead) {
                val l = pcm16ToFloat(buf[bi], buf[bi + 1])
                val r = pcm16ToFloat(buf[bi + 2], buf[bi + 3])
                monoOut[outOffset + i] = (l + r) * 0.5f
                bi += stride
            }
        }
        return framesRead
    }

    class StreamingWriter(
        private val file: File,
        private val sampleRate: Int = STANDARD_SAMPLE_RATE,
        private val channels: Int = 2,
    ) : AutoCloseable {
        private val out: BufferedOutputStream
        private var dataBytesWritten: Long = 0L

        init {
            file.parentFile?.mkdirs()
            out = BufferedOutputStream(FileOutputStream(file), 65_536)
            out.write(buildHeader(sampleRate, channels, 0))
        }

        fun writeStereo(left: FloatArray, right: FloatArray, offset: Int = 0, count: Int = left.size - offset) {
            require(channels == 2) { "Writer configured for $channels channels" }
            val buf = ByteArray(count * 4)
            var bi = 0
            for (i in 0 until count) {
                val li = floatToPcm16(left[offset + i])
                val ri = floatToPcm16(right[offset + i])
                buf[bi++] = (li and 0xFF).toByte()
                buf[bi++] = ((li shr 8) and 0xFF).toByte()
                buf[bi++] = (ri and 0xFF).toByte()
                buf[bi++] = ((ri shr 8) and 0xFF).toByte()
            }
            out.write(buf)
            dataBytesWritten += buf.size
        }

        fun writeMono(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset) {
            require(channels == 1) { "Writer configured for $channels channels" }
            val buf = ByteArray(count * 2)
            var bi = 0
            for (i in 0 until count) {
                val s = floatToPcm16(samples[offset + i])
                buf[bi++] = (s and 0xFF).toByte()
                buf[bi++] = ((s shr 8) and 0xFF).toByte()
            }
            out.write(buf)
            dataBytesWritten += buf.size
        }

        fun writeInterleavedPcm16(shorts: ShortArray, count: Int = shorts.size) {
            val buf = ByteArray(count * 2)
            var bi = 0
            for (i in 0 until count) {
                val s = shorts[i].toInt()
                buf[bi++] = (s and 0xFF).toByte()
                buf[bi++] = ((s shr 8) and 0xFF).toByte()
            }
            out.write(buf)
            dataBytesWritten += buf.size
        }

        override fun close() {
            out.flush()
            out.close()
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0L)
                raf.write(buildHeader(sampleRate, channels, dataBytesWritten.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
            }
        }
    }

    fun buildHeader(sampleRate: Int, channels: Int, dataBytes: Int): ByteArray {
        val header = ByteArray(HEADER_SIZE)
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val chunkSize = 36 + dataBytes

        "RIFF".toByteArray().copyInto(header, 0)
        putIntLe(header, 4, chunkSize)
        "WAVE".toByteArray().copyInto(header, 8)
        "fmt ".toByteArray().copyInto(header, 12)
        putIntLe(header, 16, 16)
        putShortLe(header, 20, 1) // PCM
        putShortLe(header, 22, channels)
        putIntLe(header, 24, sampleRate)
        putIntLe(header, 28, byteRate)
        putShortLe(header, 32, blockAlign)
        putShortLe(header, 34, 16) // bits per sample
        "data".toByteArray().copyInto(header, 36)
        putIntLe(header, 40, dataBytes)
        return header
    }

    private fun pcm16ToFloat(lo: Byte, hi: Byte): Float {
        val value = (lo.toInt() and 0xFF) or (hi.toInt() shl 8)
        return (value / 32768f).coerceIn(-1f, 1f)
    }

    private fun floatToPcm16(sample: Float): Int {
        return (sample.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
    }

    private fun putIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value shr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun putShortLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun readAscii(raf: RandomAccessFile, count: Int): String {
        val bytes = ByteArray(count)
        raf.readFully(bytes)
        return String(bytes, Charsets.US_ASCII)
    }

    private fun readIntLe(raf: RandomAccessFile): Int {
        val b0 = raf.read()
        val b1 = raf.read()
        val b2 = raf.read()
        val b3 = raf.read()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun readShortLe(raf: RandomAccessFile): Int {
        val b0 = raf.read()
        val b1 = raf.read()
        return b0 or (b1 shl 8)
    }
}
