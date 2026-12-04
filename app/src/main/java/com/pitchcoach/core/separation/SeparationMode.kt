package com.pitchcoach.core.separation

import com.pitchcoach.core.audio.WavFileIo
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * User-selectable offline AI vocal separation quality / speed mode.
 */
enum class SeparationMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String,
) {
    /**
     * Runs two dedicated primary-stem models sequentially:
     * 1) Vocals model (`UVR_MDXNET_1_9703`) keeps ONLY the direct vocals track.
     * 2) Instrumental model (`UVR-MDX-NET-Inst_HQ_4`) keeps ONLY the direct accompaniment track.
     * No subtracted secondary stems are written; each model session is closed immediately after use.
     */
    DUAL_HQ(
        id = "dual_hq",
        label = "纯净双轨（推荐）",
        shortLabel = "纯净双轨",
        description = "人声模型直出人声 + 伴奏模型直出伴奏，彻底消除伴奏毛躁，不保留多余中间轨",
    ),

    /**
     * Runs only the lightweight Vocals model (`UVR_MDXNET_1_9703`) with amplitude compensation
     * and overlap-add crossfading. Fast (~35s), ideal for quick pitch extraction and casual practice.
     */
    FAST_VOCAL(
        id = "fast_vocal",
        label = "极速练唱",
        shortLabel = "极速练唱",
        description = "单模型快速分离（约 35 秒），适合快速扒音高与日常练唱",
    );

    companion object {
        fun fromId(id: String?): SeparationMode =
            entries.firstOrNull { it.id == id } ?: DUAL_HQ
    }
}

/**
 * Exact STFT / tensor / gain specification for an offline UVR MDX-Net ONNX model.
 */
data class MdxModelSpec(
    val id: String,
    val displayName: String,
    val assetPath: String,
    val fileName: String,
    val expectedMinBytes: Long,
    val nFft: Int,
    val hopLength: Int,
    val dimF: Int,
    val dimT: Int,
    val dimC: Int = 4,
    val compensate: Float = 1.0f,
    val isInstrumentalPrimary: Boolean = false,
) {
    val nBins: Int get() = nFft / 2 + 1
    val trim: Int get() = nFft / 2
    val chunkSize: Int get() = hopLength * (dimT - 1)
    val genSize: Int get() = chunkSize - 2 * trim

    companion object {
        val VOCALS_9703 = MdxModelSpec(
            id = "uvr_mdxnet_1_9703",
            displayName = "UVR MDX-Net 人声模型",
            assetPath = "models/UVR_MDXNET_1_9703.onnx",
            fileName = "UVR_MDXNET_1_9703.onnx",
            expectedMinBytes = 20_000_000L,
            nFft = 4096,
            hopLength = 1024,
            dimF = 2048,
            dimT = 256,
            dimC = 4,
            compensate = 1.035f,
            isInstrumentalPrimary = false,
        )

        val INST_HQ_4 = MdxModelSpec(
            id = "uvr_mdxnet_inst_hq_4",
            displayName = "UVR Inst_HQ_4 纯伴奏模型",
            assetPath = "models/UVR-MDX-NET-Inst_HQ_4.onnx",
            fileName = "UVR-MDX-NET-Inst_HQ_4.onnx",
            expectedMinBytes = 50_000_000L,
            nFft = 5120,
            hopLength = 1024,
            dimF = 2560,
            dimT = 256,
            dimC = 4,
            compensate = 1.019f,
            isInstrumentalPrimary = true,
        )
    }
}

/**
 * Streams consecutive overlapping stereo chunks into a WAV writer using cosine crossfading
 * over [fadeFrames] at segment boundaries, guaranteeing exact output length == total source frames
 * with zero boundary clicks or drift.
 */
internal class OverlapAddStereoSink(
    private val fadeFrames: Int,
    private val writeBlock: (left: FloatArray, right: FloatArray, offset: Int, count: Int) -> Unit,
) {
    private val tailL = FloatArray(fadeFrames.coerceAtLeast(1))
    private val tailR = FloatArray(fadeFrames.coerceAtLeast(1))
    private val fadeL = FloatArray(fadeFrames.coerceAtLeast(1))
    private val fadeR = FloatArray(fadeFrames.coerceAtLeast(1))
    private var tailLen = 0
    var writtenFrames: Long = 0L
        private set

    fun pushSegment(
        left: FloatArray,
        right: FloatArray,
        offset: Int,
        validFrames: Int,
        isLast: Boolean,
    ) {
        if (validFrames <= 0) return

        var cursorOffset = offset
        var remaining = validFrames

        // 1) Crossfade overlapped head with saved tail from previous segment
        if (tailLen > 0) {
            val overlap = min(tailLen, remaining)
            val invDenom = PI / overlap.toDouble()
            for (i in 0 until overlap) {
                val w = (0.5 * (1.0 - cos(invDenom * i))).toFloat()
                fadeL[i] = (tailL[i] * (1f - w) + left[cursorOffset + i] * w).coerceIn(-1f, 1f)
                fadeR[i] = (tailR[i] * (1f - w) + right[cursorOffset + i] * w).coerceIn(-1f, 1f)
            }
            writeBlock(fadeL, fadeR, 0, overlap)
            writtenFrames += overlap
            cursorOffset += overlap
            remaining -= overlap
            tailLen = 0
        }

        // 2) Flush body; hold back [fadeFrames] tail only if another segment follows
        if (isLast || fadeFrames <= 0 || remaining <= fadeFrames) {
            if (remaining > 0) {
                writeBlock(left, right, cursorOffset, remaining)
                writtenFrames += remaining
            }
        } else {
            val bodyLen = remaining - fadeFrames
            if (bodyLen > 0) {
                writeBlock(left, right, cursorOffset, bodyLen)
                writtenFrames += bodyLen
            }
            val tailStart = cursorOffset + bodyLen
            left.copyInto(tailL, destinationOffset = 0, startIndex = tailStart, endIndex = tailStart + fadeFrames)
            right.copyInto(tailR, destinationOffset = 0, startIndex = tailStart, endIndex = tailStart + fadeFrames)
            tailLen = fadeFrames
        }
    }

    companion object {
        fun forWavWriter(
            writer: WavFileIo.StreamingWriter,
            fadeFrames: Int,
        ): OverlapAddStereoSink = OverlapAddStereoSink(fadeFrames) { l, r, off, cnt ->
            writer.writeStereo(l, r, offset = off, count = cnt)
        }
    }
}
