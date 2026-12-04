package com.pitchcoach.core.audio

import com.pitchcoach.data.song.MicCalibrationConfig
import kotlin.math.max

/**
 * Adaptive dual-threshold noise gate with hysteresis, hangover tail preservation,
 * and background noise-floor tracking.
 *
 * Solves two problems at once:
 * 1) Quiet singing in a calm room is detected immediately (no harsh 0.008 fixed wall).
 * 2) Soft phrase endings / brief breath dips do not instantaneously wipe the pitch detector window.
 */
class AdaptiveNoiseGate(
    initialConfig: MicCalibrationConfig = MicCalibrationConfig(),
    private val maxHangoverFrames: Int = DEFAULT_HANGOVER_FRAMES,
) {
    @Volatile
    private var config: MicCalibrationConfig = initialConfig

    private var estimatedFloorRms: Float = initialConfig.calibratedNoiseFloorRms ?: DEFAULT_INITIAL_FLOOR_RMS
    private var isActive: Boolean = false
    private var hangoverRemaining: Int = 0

    data class GateDecision(
        val isActive: Boolean,
        val estimatedFloorRms: Float,
        val onsetThresholdRms: Float,
        val holdThresholdRms: Float,
    )

    fun updateConfig(newConfig: MicCalibrationConfig) {
        val prevCal = config.calibratedNoiseFloorRms
        config = newConfig
        if (newConfig.calibratedNoiseFloorRms != null && newConfig.calibratedNoiseFloorRms != prevCal) {
            estimatedFloorRms = newConfig.calibratedNoiseFloorRms
        } else if (newConfig.calibratedNoiseFloorRms == null && prevCal != null) {
            estimatedFloorRms = DEFAULT_INITIAL_FLOOR_RMS
        }
    }

    fun currentNoiseFloorRms(): Float = estimatedFloorRms

    fun evaluate(frameRms: Float): GateDecision {
        val safeRms = if (frameRms.isFinite() && frameRms >= 0f) frameRms else 0f
        val preset = config.preset
        val calibratedAnchor = config.calibratedNoiseFloorRms

        val onsetThreshold = max(preset.minOnsetRms, estimatedFloorRms * preset.onsetMultiplier)
        val holdThreshold = max(preset.minOnsetRms * 0.58f, estimatedFloorRms * preset.holdMultiplier)

        if (!isActive) {
            if (safeRms >= onsetThreshold) {
                isActive = true
                hangoverRemaining = maxHangoverFrames
            } else {
                adaptNoiseFloor(safeRms, calibratedAnchor)
            }
        } else {
            if (safeRms >= holdThreshold) {
                hangoverRemaining = maxHangoverFrames
            } else if (hangoverRemaining > 0) {
                hangoverRemaining -= 1
            } else {
                isActive = false
                adaptNoiseFloor(safeRms, calibratedAnchor)
            }
        }

        return GateDecision(
            isActive = isActive,
            estimatedFloorRms = estimatedFloorRms,
            onsetThresholdRms = onsetThreshold,
            holdThresholdRms = holdThreshold,
        )
    }

    fun reset() {
        isActive = false
        hangoverRemaining = 0
        estimatedFloorRms = config.calibratedNoiseFloorRms ?: DEFAULT_INITIAL_FLOOR_RMS
    }

    private fun adaptNoiseFloor(sampleRms: Float, calibratedAnchor: Float?) {
        // Adapt down fairly quickly if room gets quieter; adapt up very slowly so quiet voice isn't absorbed
        val alpha = if (sampleRms < estimatedFloorRms) 0.06f else 0.01f
        val next = estimatedFloorRms + alpha * (sampleRms - estimatedFloorRms)
        estimatedFloorRms = if (calibratedAnchor != null) {
            next.coerceIn(
                (calibratedAnchor * 0.65f).coerceAtLeast(MIN_FLOOR_RMS),
                (calibratedAnchor * 2.2f).coerceAtMost(MAX_FLOOR_RMS),
            )
        } else {
            next.coerceIn(MIN_FLOOR_RMS, MAX_FLOOR_RMS)
        }
    }

    companion object {
        const val DEFAULT_INITIAL_FLOOR_RMS = 0.0009f
        const val DEFAULT_HANGOVER_FRAMES = 3
        private const val MIN_FLOOR_RMS = 0.00025f
        private const val MAX_FLOOR_RMS = 0.03f

        /**
         * Computes a robust ambient noise-floor estimate from a short silent calibration capture
         * (~1.5s), discarding initial mic startup transient frames and taking the 60th percentile
         * so an accidental bump or cough does not corrupt calibration.
         */
        fun computeCalibratedFloor(rmsSamples: List<Float>, skipWarmupFrames: Int = 3): Float {
            val valid = rmsSamples
                .drop(skipWarmupFrames.coerceAtMost((rmsSamples.size - 1).coerceAtLeast(0)))
                .filter { it.isFinite() && it >= 0f }
                .sorted()
            if (valid.isEmpty()) return DEFAULT_INITIAL_FLOOR_RMS
            val idx = ((valid.size - 1) * 0.60f).toInt().coerceIn(0, valid.lastIndex)
            return valid[idx].coerceIn(MIN_FLOOR_RMS, MAX_FLOOR_RMS)
        }
    }
}
