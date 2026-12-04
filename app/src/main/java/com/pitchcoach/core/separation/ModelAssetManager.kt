package com.pitchcoach.core.separation

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Ensures bundled offline UVR MDX-Net ONNX models in `assets/models/` are extracted once
 * to `filesDir/models/` for direct memory-mapped loading by ONNX Runtime, with atomic staging
 * and automatic cleanup of partial `.tmp` files on failure or cancellation.
 */
object ModelAssetManager {
    const val UVR_MODEL_ASSET_PATH = "models/UVR_MDXNET_1_9703.onnx"

    fun isModelBundled(context: Context, spec: MdxModelSpec): Boolean {
        return runCatching {
            context.assets.open(spec.assetPath).use { true }
        }.getOrDefault(false)
    }

    suspend fun ensureUvrModelReady(context: Context): File =
        ensureModelReady(context, MdxModelSpec.VOCALS_9703)

    suspend fun ensureModelReady(context: Context, spec: MdxModelSpec): File = withContext(Dispatchers.IO) {
        val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
        val target = File(modelsDir, spec.fileName)

        val assetSize = runCatching {
            context.assets.openFd(spec.assetPath).use { it.length }
        }.getOrDefault(-1L)

        val alreadyValid = target.exists() && (
            (assetSize > 0L && target.length() == assetSize) ||
                (assetSize <= 0L && target.length() >= spec.expectedMinBytes)
            )
        if (alreadyValid) return@withContext target

        val requiredBytes = if (assetSize > 0L) assetSize + 16L * 1024L * 1024L else spec.expectedMinBytes + 16L * 1024L * 1024L
        if (modelsDir.usableSpace in 1 until requiredBytes) {
            error("手机存储空间不足，无法释放离线 AI 模型（需要约 ${requiredBytes / (1024 * 1024)} MB 可用空间）")
        }

        val tempFile = File(modelsDir, "${spec.fileName}.tmp")
        tempFile.delete()
        try {
            context.assets.open(spec.assetPath).use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (target.exists()) target.delete()
            check(tempFile.renameTo(target)) { "无法保存离线 AI 模型文件：${spec.fileName}" }
            target
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }
}
