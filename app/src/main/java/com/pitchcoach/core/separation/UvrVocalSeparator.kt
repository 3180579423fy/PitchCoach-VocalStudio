package com.pitchcoach.core.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.pitchcoach.core.audio.WavFileIo
import com.pitchcoach.core.audio.WavInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.min

/**
 * Fully offline Android arm64-v8a vocal & accompaniment separator powered by ONNX Runtime + UVR MDX-Net.
 *
 * Supports two user-selectable modes:
 * - [SeparationMode.DUAL_HQ]: Serial two-pass primary-stem extraction:
 *   1) Vocals model (`UVR_MDXNET_1_9703.onnx`) writes ONLY the pure vocals track, then releases RAM.
 *   2) Instrumental model (`UVR-MDX-NET-Inst_HQ_4.onnx`) writes ONLY the pure accompaniment track, then releases RAM.
 *   No unwanted secondary stems are kept or generated; peak RAM stays bounded to a single model.
 * - [SeparationMode.FAST_VOCAL]: Single-pass vocals model with amplitude compensation (`compensate`)
 *   and cosine overlap-add crossfading for quick practice.
 */
class UvrVocalSeparator(
    private val context: Context,
) {
    data class SeparationResult(
        val vocalsFile: File,
        val accompanimentFile: File,
        val durationMs: Long,
        val elapsedMs: Long,
        val mode: SeparationMode,
        val fellBackToCpu: Boolean = false,
    )

    suspend fun separate(
        inputWavFile: File,
        vocalsOutputFile: File,
        accompanimentOutputFile: File,
        mode: SeparationMode = SeparationMode.DUAL_HQ,
        useHardwareAcceleration: Boolean = false,
        onProgress: (progress: Float, statusText: String) -> Unit = { _, _ -> },
    ): SeparationResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        require(inputWavFile.exists() && inputWavFile.length() > 44L) {
            "找不到原始音频文件，请重新导入歌曲后再试"
        }

        val wavInfo = WavFileIo.readInfo(inputWavFile)
        require(wavInfo.sampleRate == SAMPLE_RATE) {
            "Expected ${SAMPLE_RATE} Hz WAV input, got ${wavInfo.sampleRate} Hz"
        }
        val totalFrames = wavInfo.totalFrames
        require(totalFrames > 0L) { "Audio file contains no samples" }

        // Ensure enough free disk space for both stereo WAV outputs + staging headroom
        val outDir = vocalsOutputFile.parentFile ?: context.filesDir
        outDir.mkdirs()
        val estimatedOutBytes = totalFrames * 4L * 2L + 24L * 1024L * 1024L
        if (outDir.usableSpace in 1 until estimatedOutBytes) {
            error("手机存储空间不足，至少需要约 ${estimatedOutBytes / (1024 * 1024)} MB 可用空间才能完成分离")
        }

        val tempVocals = File(outDir, "${vocalsOutputFile.name}.tmp")
        val tempAccomp = File(outDir, "${accompanimentOutputFile.name}.tmp")
        tempVocals.delete()
        tempAccomp.delete()

        var fellBackToCpu = false

        try {
            when (mode) {
                SeparationMode.DUAL_HQ -> {
                    // Stage 1: Vocals model -> write ONLY pure vocals track, then release model memory
                    onProgress(0.02f, "第 1/2 步 · 准备离线人声模型…")
                    val vocalsModelFile = ModelAssetManager.ensureModelReady(context, MdxModelSpec.VOCALS_9703)
                    currentCoroutineContext().ensureActive()

                    fellBackToCpu = runSinglePrimaryPass(
                        inputWavFile = inputWavFile,
                        wavInfo = wavInfo,
                        modelFile = vocalsModelFile,
                        spec = MdxModelSpec.VOCALS_9703,
                        primaryOutputFile = tempVocals,
                        secondaryOutputFile = null,
                        preferNnapi = useHardwareAcceleration,
                        progressStart = 0.04f,
                        progressEnd = 0.50f,
                        stageLabel = "第 1/2 步 · 提取纯净人声",
                        onProgress = onProgress,
                    ) || fellBackToCpu

                    currentCoroutineContext().ensureActive()

                    // Stage 2: Instrumental model -> write ONLY pure accompaniment track, then release model memory
                    onProgress(0.51f, "第 2/2 步 · 准备离线纯伴奏模型（Inst_HQ_4）…")
                    val instModelFile = ModelAssetManager.ensureModelReady(context, MdxModelSpec.INST_HQ_4)
                    currentCoroutineContext().ensureActive()

                    fellBackToCpu = runSinglePrimaryPass(
                        inputWavFile = inputWavFile,
                        wavInfo = wavInfo,
                        modelFile = instModelFile,
                        spec = MdxModelSpec.INST_HQ_4,
                        primaryOutputFile = tempAccomp,
                        secondaryOutputFile = null,
                        preferNnapi = useHardwareAcceleration && !fellBackToCpu,
                        progressStart = 0.53f,
                        progressEnd = 0.97f,
                        stageLabel = "第 2/2 步 · 提取无毛躁纯伴奏",
                        onProgress = onProgress,
                    ) || fellBackToCpu
                }

                SeparationMode.FAST_VOCAL -> {
                    onProgress(0.02f, "正在准备离线 AI 人声模型…")
                    val vocalsModelFile = ModelAssetManager.ensureModelReady(context, MdxModelSpec.VOCALS_9703)
                    currentCoroutineContext().ensureActive()

                    fellBackToCpu = runSinglePrimaryPass(
                        inputWavFile = inputWavFile,
                        wavInfo = wavInfo,
                        modelFile = vocalsModelFile,
                        spec = MdxModelSpec.VOCALS_9703,
                        primaryOutputFile = tempVocals,
                        secondaryOutputFile = tempAccomp,
                        preferNnapi = useHardwareAcceleration,
                        progressStart = 0.05f,
                        progressEnd = 0.97f,
                        stageLabel = "极速分离人声与伴奏",
                        onProgress = onProgress,
                    )
                }
            }

            check(tempVocals.exists() && tempVocals.length() > 44L) { "人声轨写入不完整" }
            check(tempAccomp.exists() && tempAccomp.length() > 44L) { "伴奏轨写入不完整" }

            replaceFileSafely(tempVocals, vocalsOutputFile)
            replaceFileSafely(tempAccomp, accompanimentOutputFile)

            onProgress(1f, "人声分离完成")
            SeparationResult(
                vocalsFile = vocalsOutputFile,
                accompanimentFile = accompanimentOutputFile,
                durationMs = wavInfo.durationMs,
                elapsedMs = System.currentTimeMillis() - startMs,
                mode = mode,
                fellBackToCpu = fellBackToCpu,
            )
        } catch (t: Throwable) {
            tempVocals.delete()
            tempAccomp.delete()
            throw t
        }
    }

    /**
     * Runs one MDX-Net ONNX model over [inputWavFile] and streams its primary stem into
     * [primaryOutputFile] (and optionally the compensated residual stem into [secondaryOutputFile]
     * for single-model fast mode).
     *
     * Closes the ONNX Runtime session immediately upon returning so peak RAM stays minimal.
     * Returns `true` if NNAPI was requested but fell back to CPU.
     */
    private suspend fun runSinglePrimaryPass(
        inputWavFile: File,
        wavInfo: WavInfo,
        modelFile: File,
        spec: MdxModelSpec,
        primaryOutputFile: File,
        secondaryOutputFile: File?,
        preferNnapi: Boolean,
        progressStart: Float,
        progressEnd: Float,
        stageLabel: String,
        onProgress: (Float, String) -> Unit,
    ): Boolean {
        val totalFrames = wavInfo.totalFrames
        val stft = StftProcessor(nFft = spec.nFft, hopLength = spec.hopLength)
        val dimC = spec.dimC
        val dimF = spec.dimF
        val dimT = spec.dimT
        val nBins = spec.nBins
        val trim = spec.trim
        val chunkSize = spec.chunkSize
        val genSize = spec.genSize
        val fadeFrames = OVERLAP_FADE_FRAMES.coerceAtMost(genSize / 4)
        val stride = (genSize - fadeFrames).coerceAtLeast(1)
        val totalSegments = computeSegmentCount(totalFrames, genSize, stride)

        val env = OrtEnvironment.getEnvironment()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        val runner = OrtInferenceRunner(
            env = env,
            modelPath = modelFile.absolutePath,
            threads = threads,
            preferNnapi = preferNnapi,
        )

        val backendLabel = if (runner.usingNnapi) "NNAPI 硬件加速" else "64位多线程 CPU"
        onProgress(progressStart, "$stageLabel（加载模型 · $backendLabel）…")

        runner.use { engine ->
            val inputShape = longArrayOf(1L, dimC.toLong(), dimF.toLong(), dimT.toLong())

            // Reusable per-segment buffers to avoid GC churn
            val leftWindow = FloatArray(chunkSize)
            val rightWindow = FloatArray(chunkSize)
            val readByteBuf = ByteArray(chunkSize * wavInfo.bytesPerFrame)
            val tensorData = FloatArray(dimC * dimF * dimT)
            val stemRealL = FloatArray(dimT * nBins)
            val stemImagL = FloatArray(dimT * nBins)
            val stemRealR = FloatArray(dimT * nBins)
            val stemImagR = FloatArray(dimT * nBins)
            val residualChunkL = if (secondaryOutputFile != null) FloatArray(genSize) else null
            val residualChunkR = if (secondaryOutputFile != null) FloatArray(genSize) else null

            RandomAccessFile(inputWavFile, "r").use { raf ->
                WavFileIo.StreamingWriter(primaryOutputFile, SAMPLE_RATE, channels = 2).use { primaryWriter ->
                    val secondaryWriter = secondaryOutputFile?.let {
                        WavFileIo.StreamingWriter(it, SAMPLE_RATE, channels = 2)
                    }
                    try {
                        val primarySink = OverlapAddStereoSink.forWavWriter(primaryWriter, fadeFrames)
                        val secondarySink = secondaryWriter?.let {
                            OverlapAddStereoSink.forWavWriter(it, fadeFrames)
                        }

                        var framePos = 0L
                        var segIdx = 0
                        while (framePos < totalFrames) {
                            currentCoroutineContext().ensureActive()
                            segIdx += 1
                            val frac = (segIdx - 1).toFloat() / totalSegments.toFloat()
                            val progress = progressStart + (progressEnd - progressStart) * frac
                            val fallbackTag = if (engine.fellBackToCpu) " · 已回落CPU" else ""
                            onProgress(
                                progress.coerceIn(progressStart, progressEnd),
                                "$stageLabel（第 $segIdx / $totalSegments 段$fallbackTag）…",
                            )

                            // Read [framePos - trim, framePos - trim + chunkSize) with zero-padding outside bounds
                            WavFileIo.readStereoChunk(
                                raf = raf,
                                info = wavInfo,
                                startFrame = framePos - trim,
                                frameCount = chunkSize,
                                leftOut = leftWindow,
                                rightOut = rightWindow,
                                byteBuffer = readByteBuf,
                            )

                            val stftL = stft.stft(leftWindow)
                            val stftR = stft.stft(rightWindow)
                            packSpectrogramTensor(stftL, stftR, dimF, dimT, nBins, tensorData)

                            // ONNX Runtime inference with automatic NNAPI -> CPU runtime fallback
                            val outputFlat = engine.run(tensorData, inputShape)

                            unpackSpectrogramTensor(
                                spec = outputFlat,
                                dimF = dimF,
                                dimT = dimT,
                                nBins = nBins,
                                realL = stemRealL,
                                imagL = stemImagL,
                                realR = stemRealR,
                                imagR = stemImagR,
                            )

                            val stemWaveL = stft.istft(
                                StftProcessor.StftResult(stemRealL, stemImagL, dimT, nBins),
                                expectedLength = chunkSize,
                            )
                            val stemWaveR = stft.istft(
                                StftProcessor.StftResult(stemRealR, stemImagR, dimT, nBins),
                                expectedLength = chunkSize,
                            )

                            val validFrames = min(genSize.toLong(), totalFrames - framePos).toInt()
                            val isLast = (framePos + validFrames >= totalFrames)
                            val comp = spec.compensate

                            if (secondarySink != null && residualChunkL != null && residualChunkR != null) {
                                for (i in 0 until validFrames) {
                                    val srcIdx = trim + i
                                    val sL = (stemWaveL[srcIdx] * comp).coerceIn(-1f, 1f)
                                    val sR = (stemWaveR[srcIdx] * comp).coerceIn(-1f, 1f)
                                    stemWaveL[srcIdx] = sL
                                    stemWaveR[srcIdx] = sR
                                    residualChunkL[i] = (leftWindow[srcIdx] - sL).coerceIn(-1f, 1f)
                                    residualChunkR[i] = (rightWindow[srcIdx] - sR).coerceIn(-1f, 1f)
                                }
                                primarySink.pushSegment(stemWaveL, stemWaveR, offset = trim, validFrames = validFrames, isLast = isLast)
                                secondarySink.pushSegment(residualChunkL, residualChunkR, offset = 0, validFrames = validFrames, isLast = isLast)
                            } else {
                                if (comp != 1.0f) {
                                    for (i in 0 until validFrames) {
                                        val srcIdx = trim + i
                                        stemWaveL[srcIdx] = (stemWaveL[srcIdx] * comp).coerceIn(-1f, 1f)
                                        stemWaveR[srcIdx] = (stemWaveR[srcIdx] * comp).coerceIn(-1f, 1f)
                                    }
                                }
                                primarySink.pushSegment(stemWaveL, stemWaveR, offset = trim, validFrames = validFrames, isLast = isLast)
                            }

                            if (isLast) break
                            framePos += stride
                        }
                    } finally {
                        secondaryWriter?.close()
                    }
                }
            }
            return engine.fellBackToCpu
        }
    }

    /**
     * Manages an [OrtSession] with safe NNAPI -> CPU fallback both at session creation time
     * and during live inference (catching driver exceptions or NaN/Inf outputs).
     */
    private class OrtInferenceRunner(
        private val env: OrtEnvironment,
        private val modelPath: String,
        private val threads: Int,
        preferNnapi: Boolean,
    ) : AutoCloseable {
        private var sessionOptions: OrtSession.SessionOptions
        private var session: OrtSession
        private var inputName: String
        private var outputName: String

        var usingNnapi: Boolean = false
            private set
        var fellBackToCpu: Boolean = false
            private set

        init {
            if (preferNnapi) {
                val nnapiPair = createSession(enableNnapi = true)
                if (nnapiPair != null) {
                    sessionOptions = nnapiPair.first
                    session = nnapiPair.second
                    usingNnapi = true
                } else {
                    val cpuPair = requireNotNull(createSession(enableNnapi = false))
                    sessionOptions = cpuPair.first
                    session = cpuPair.second
                    usingNnapi = false
                    fellBackToCpu = true
                }
            } else {
                val cpuPair = requireNotNull(createSession(enableNnapi = false))
                sessionOptions = cpuPair.first
                session = cpuPair.second
                usingNnapi = false
            }
            inputName = session.inputNames.first()
            outputName = session.outputNames.first()
        }

        fun run(tensorData: FloatArray, inputShape: LongArray): FloatArray {
            if (usingNnapi) {
                val attempt = runCatching { executeOnce(tensorData, inputShape) }.getOrNull()
                if (attempt != null && isOutputHealthy(attempt)) {
                    return attempt
                }
                // Runtime NNAPI failure or numerical corruption -> seamlessly switch to CPU
                switchToCpu()
            }
            return executeOnce(tensorData, inputShape)
        }

        private fun executeOnce(tensorData: FloatArray, inputShape: LongArray): FloatArray {
            return OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(tensorData),
                inputShape,
            ).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor)).use { result ->
                    val outTensor = result.get(outputName).orElseThrow() as OnnxTensor
                    val fb = outTensor.floatBuffer
                    val arr = FloatArray(fb.remaining())
                    fb.get(arr)
                    arr
                }
            }
        }

        private fun isOutputHealthy(arr: FloatArray): Boolean {
            if (arr.isEmpty()) return false
            // Sample across the tensor to detect NaN / Inf quickly without full scan overhead
            val step = (arr.size / 1024).coerceAtLeast(1)
            var i = 0
            while (i < arr.size) {
                if (!arr[i].isFinite()) return false
                i += step
            }
            return arr[arr.lastIndex].isFinite()
        }

        private fun switchToCpu() {
            runCatching { session.close() }
            runCatching { sessionOptions.close() }
            val cpuPair = requireNotNull(createSession(enableNnapi = false))
            sessionOptions = cpuPair.first
            session = cpuPair.second
            inputName = session.inputNames.first()
            outputName = session.outputNames.first()
            usingNnapi = false
            fellBackToCpu = true
        }

        private fun createSession(enableNnapi: Boolean): Pair<OrtSession.SessionOptions, OrtSession>? {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (enableNnapi) {
                    runCatching { addNnapi() }
                }
            }
            val created = runCatching { env.createSession(modelPath, opts) }.getOrNull()
            return if (created != null) {
                opts to created
            } else {
                runCatching { opts.close() }
                null
            }
        }

        override fun close() {
            runCatching { session.close() }
            runCatching { sessionOptions.close() }
        }
    }

    private fun packSpectrogramTensor(
        stftL: StftProcessor.StftResult,
        stftR: StftProcessor.StftResult,
        dimF: Int,
        dimT: Int,
        nBins: Int,
        out: FloatArray,
    ) {
        val planeSize = dimF * dimT
        val offLRe = 0
        val offLIm = planeSize
        val offRRe = planeSize * 2
        val offRIm = planeSize * 3

        val lRe = stftL.real
        val lIm = stftL.imag
        val rRe = stftR.real
        val rIm = stftR.imag

        for (bin in 0 until dimF) {
            val rowOffset = bin * dimT
            for (frame in 0 until dimT) {
                val src = frame * nBins + bin
                val dst = rowOffset + frame
                out[offLRe + dst] = lRe[src]
                out[offLIm + dst] = lIm[src]
                out[offRRe + dst] = rRe[src]
                out[offRIm + dst] = rIm[src]
            }
        }
    }

    private fun unpackSpectrogramTensor(
        spec: FloatArray,
        dimF: Int,
        dimT: Int,
        nBins: Int,
        realL: FloatArray,
        imagL: FloatArray,
        realR: FloatArray,
        imagR: FloatArray,
    ) {
        val planeSize = dimF * dimT
        val offLRe = 0
        val offLIm = planeSize
        val offRRe = planeSize * 2
        val offRIm = planeSize * 3

        for (bin in 0 until dimF) {
            val rowOffset = bin * dimT
            for (frame in 0 until dimT) {
                val dst = frame * nBins + bin
                val src = rowOffset + frame
                realL[dst] = spec[offLRe + src]
                imagL[dst] = spec[offLIm + src]
                realR[dst] = spec[offRRe + src]
                imagR[dst] = spec[offRIm + src]
            }
        }

        // Zero bins above dimF (including Nyquist bin)
        for (frame in 0 until dimT) {
            val base = frame * nBins
            for (bin in dimF until nBins) {
                val idx = base + bin
                realL[idx] = 0f
                imagL[idx] = 0f
                realR[idx] = 0f
                imagR[idx] = 0f
            }
        }
    }

    private fun replaceFileSafely(tempFile: File, targetFile: File) {
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        const val N_FFT = 4096
        const val HOP_LENGTH = 1024
        const val N_BINS = N_FFT / 2 + 1 // 2049
        const val DIM_C = 4
        const val DIM_F = 2048
        const val DIM_T = 256
        const val TRIM = N_FFT / 2 // 2048
        const val CHUNK_SIZE = HOP_LENGTH * (DIM_T - 1) // 261,120 (~5.92s)
        const val GEN_SIZE = CHUNK_SIZE - 2 * TRIM // 257,024 (~5.83s)
        const val OVERLAP_FADE_FRAMES = 2_048 // ~46.4ms cosine crossfade

        internal fun computeSegmentCount(totalFrames: Long, genSize: Int, stride: Int): Int {
            if (totalFrames <= genSize.toLong()) return 1
            return 1 + ceil((totalFrames - genSize).toDouble() / stride.toDouble()).toInt().coerceAtLeast(1)
        }
    }
}
