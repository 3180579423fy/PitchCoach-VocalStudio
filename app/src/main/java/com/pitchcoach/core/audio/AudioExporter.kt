package com.pitchcoach.core.audio

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.tanh

enum class AudioExportMode(val suffix: String, val label: String) {
    INSTRUMENTAL("纯伴奏", "导出纯伴奏"),
    VOCALS("纯人声", "导出纯人声"),
    CUSTOM_MIX("自定义混音", "导出当前混音"),
}

/**
 * Exports separated stems or custom-ratio stereo mixes as 44.1 kHz 16-bit WAV files
 * into Android's public `Music/PitchCoach/` folder via MediaStore (scoped-storage safe).
 */
object AudioExporter {
    suspend fun export(
        context: Context,
        songTitle: String,
        vocalsFile: File,
        accompanimentFile: File,
        mode: AudioExportMode,
        vocalGain: Float = 1.0f,
        accompGain: Float = 1.0f,
    ): String = withContext(Dispatchers.IO) {
        val safeTitle = songTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").take(40).ifBlank { "song" }
        val fileName = "${safeTitle}_${mode.suffix}.wav"

        val sourceFile = when (mode) {
            AudioExportMode.INSTRUMENTAL -> accompanimentFile
            AudioExportMode.VOCALS -> vocalsFile
            AudioExportMode.CUSTOM_MIX -> {
                val tempMix = File(context.cacheDir, "export_$fileName")
                renderMixedWav(vocalsFile, accompanimentFile, vocalGain, accompGain, tempMix)
                tempMix
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/PitchCoach")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建媒体库导出文件")
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out, 65_536) }
                } ?: error("无法写入导出音频流")

                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "Music/PitchCoach/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "PitchCoach").apply { mkdirs() }
                val dest = File(dir, fileName)
                sourceFile.copyTo(dest, overwrite = true)
                dest.absolutePath
            }
        } finally {
            if (mode == AudioExportMode.CUSTOM_MIX) {
                sourceFile.delete()
            }
        }
    }

    private fun renderMixedWav(
        vocalsFile: File,
        accompanimentFile: File,
        vocalGain: Float,
        accompGain: Float,
        outputFile: File,
    ) {
        val vInfo = WavFileIo.readInfo(vocalsFile)
        val aInfo = WavFileIo.readInfo(accompanimentFile)
        val totalFrames = min(vInfo.totalFrames, aInfo.totalFrames)
        val block = 8_192

        val vL = FloatArray(block)
        val vR = FloatArray(block)
        val aL = FloatArray(block)
        val aR = FloatArray(block)
        val mL = FloatArray(block)
        val mR = FloatArray(block)
        val vBuf = ByteArray(block * vInfo.bytesPerFrame)
        val aBuf = ByteArray(block * aInfo.bytesPerFrame)

        RandomAccessFile(vocalsFile, "r").use { vRaf ->
            RandomAccessFile(accompanimentFile, "r").use { aRaf ->
                WavFileIo.StreamingWriter(outputFile, vInfo.sampleRate, channels = 2).use { writer ->
                    var pos = 0L
                    while (pos < totalFrames) {
                        val n = min(block.toLong(), totalFrames - pos).toInt()
                        WavFileIo.readStereoChunk(vRaf, vInfo, pos, n, vL, vR, vBuf)
                        WavFileIo.readStereoChunk(aRaf, aInfo, pos, n, aL, aR, aBuf)
                        for (i in 0 until n) {
                            mL[i] = softLimit(vL[i] * vocalGain + aL[i] * accompGain)
                            mR[i] = softLimit(vR[i] * vocalGain + aR[i] * accompGain)
                        }
                        writer.writeStereo(mL, mR, 0, n)
                        pos += n
                    }
                }
            }
        }
    }

    private fun softLimit(x: Float): Float {
        return if (x > 0.92f || x < -0.92f) tanh(x.toDouble()).toFloat() else x
    }
}
