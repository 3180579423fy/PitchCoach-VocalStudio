package com.pitchcoach.data.song

import com.pitchcoach.core.audio.VocalBandpassFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Properties

enum class MicSensitivityPreset(
    val id: String,
    val label: String,
    val subtitle: String,
    val onsetMultiplier: Float,
    val holdMultiplier: Float,
    val minOnsetRms: Float,
    val recordingGain: Float,
) {
    HIGH(
        id = "high",
        label = "高灵敏",
        subtitle = "安静轻唱",
        onsetMultiplier = 2.0f,
        holdMultiplier = 1.35f,
        minOnsetRms = 0.0014f,
        recordingGain = 2.4f,
    ),
    STANDARD(
        id = "standard",
        label = "标准",
        subtitle = "推荐均衡",
        onsetMultiplier = 2.6f,
        holdMultiplier = 1.55f,
        minOnsetRms = 0.0022f,
        recordingGain = 1.6f,
    ),
    ANTI_NOISE(
        id = "anti_noise",
        label = "抗噪",
        subtitle = "嘈杂环境",
        onsetMultiplier = 3.8f,
        holdMultiplier = 2.2f,
        minOnsetRms = 0.0045f,
        recordingGain = 1.0f,
    );

    companion object {
        fun fromId(id: String?): MicSensitivityPreset =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

data class MicCalibrationConfig(
    val preset: MicSensitivityPreset = MicSensitivityPreset.STANDARD,
    val calibratedNoiseFloorRms: Float? = null,
    val calibratedAtMs: Long = 0L,
) {
    val isCalibrated: Boolean get() = calibratedNoiseFloorRms != null

    val noiseFloorDbText: String
        get() {
            val rms = calibratedNoiseFloorRms ?: return "自动追踪"
            val db = VocalBandpassFilter.rmsToDb(rms)
            val envTag = when {
                db <= -50f -> "安静"
                db <= -38f -> "适中"
                else -> "偏吵"
            }
            return "%.0f dB（%s）· 已校准".format(db, envTag)
        }
}

/**
 * Persists shared microphone sensitivity preset and 1.5s ambient noise-floor calibration
 * across both Pitch Meter (清唱调音) and Song Studio (跟唱练歌).
 */
class MicCalibrationStore(
    private val file: File,
) {
    private val _config = MutableStateFlow(loadFromDisk())
    val config: StateFlow<MicCalibrationConfig> = _config.asStateFlow()

    fun setPreset(preset: MicSensitivityPreset): MicCalibrationConfig {
        val updated = _config.value.copy(preset = preset)
        save(updated)
        return updated
    }

    fun saveCalibration(noiseFloorRms: Float): MicCalibrationConfig {
        val clamped = noiseFloorRms.coerceIn(0.0002f, 0.05f)
        val updated = _config.value.copy(
            calibratedNoiseFloorRms = clamped,
            calibratedAtMs = System.currentTimeMillis(),
        )
        save(updated)
        return updated
    }

    fun clearCalibration(): MicCalibrationConfig {
        val updated = _config.value.copy(
            calibratedNoiseFloorRms = null,
            calibratedAtMs = 0L,
        )
        save(updated)
        return updated
    }

    private fun loadFromDisk(): MicCalibrationConfig {
        if (!file.exists()) return MicCalibrationConfig()
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            val preset = MicSensitivityPreset.fromId(props.getProperty("preset"))
            val floor = props.getProperty("calibratedNoiseFloorRms")?.toFloatOrNull()
                ?.takeIf { it.isFinite() && it > 0f }
            val ts = props.getProperty("calibratedAtMs")?.toLongOrNull() ?: 0L
            MicCalibrationConfig(
                preset = preset,
                calibratedNoiseFloorRms = floor,
                calibratedAtMs = ts,
            )
        }.getOrDefault(MicCalibrationConfig())
    }

    private fun save(cfg: MicCalibrationConfig) {
        _config.value = cfg
        runCatching {
            file.parentFile?.mkdirs()
            val props = Properties().apply {
                setProperty("preset", cfg.preset.id)
                cfg.calibratedNoiseFloorRms?.let { setProperty("calibratedNoiseFloorRms", it.toString()) }
                setProperty("calibratedAtMs", cfg.calibratedAtMs.toString())
            }
            file.outputStream().use { props.store(it, "PitchCoach Mic Calibration") }
        }
    }
}
