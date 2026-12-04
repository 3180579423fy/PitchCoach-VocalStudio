package com.pitchcoach.core.pitch

import com.pitchcoach.core.audio.AdaptiveNoiseGate
import com.pitchcoach.core.audio.AudioFrame
import com.pitchcoach.core.audio.SilenceDetector
import com.pitchcoach.core.music.NoteMapper
import kotlin.math.abs

class PitchAnalyzer(
    private val detector: PitchDetector = WindowedPitchDetector(),
    private val smoother: PitchSmoother = PitchSmoother(),
    private val silenceDetector: SilenceDetector = SilenceDetector(),
    private val noiseGate: AdaptiveNoiseGate? = null,
) {
    fun analyze(frame: AudioFrame, measuredRms: Float = frame.rms): PitchAnalysisState {
        val silent = if (noiseGate != null) {
            frame.samples.isEmpty() || !noiseGate.evaluate(measuredRms).isActive
        } else {
            silenceDetector.isSilent(frame)
        }

        if (silent) {
            detector.reset()
            smoother.reset()
            return PitchAnalysisState(
                timestampMs = frame.timestampMs,
                frequencyHz = null,
                note = null,
                confidence = 0f,
                volumeRms = measuredRms,
                isSilent = true,
                isVoiced = false,
                direction = PitchDirection.SILENT,
                stabilityScore = 0f,
            )
        }

        val detected = detector.detect(frame)
        val smoothed = smoother.smooth(detected)
        val note = smoothed.frequencyHz?.let(NoteMapper::estimate)
        val direction = when {
            !smoothed.isVoiced || note == null -> PitchDirection.UNKNOWN
            abs(note.cents) <= IN_TUNE_CENTS -> PitchDirection.IN_TUNE
            note.cents < 0f -> PitchDirection.FLAT
            else -> PitchDirection.SHARP
        }

        return PitchAnalysisState(
            timestampMs = frame.timestampMs,
            frequencyHz = smoothed.frequencyHz,
            note = note,
            confidence = smoothed.confidence,
            volumeRms = measuredRms,
            isSilent = false,
            isVoiced = smoothed.isVoiced && note != null,
            direction = direction,
            stabilityScore = smoother.stabilityScore(),
        )
    }

    fun reset() {
        detector.reset()
        smoother.reset()
        noiseGate?.reset()
    }

    companion object {
        const val IN_TUNE_CENTS = 10f

        /**
         * Voice-tuned analyzer (65 Hz .. 1,200 Hz) designed for both soft and full-voice singing.
         * Uses [noiseGate] as the adaptive silence gate while lowering inner detector RMS floors
         * so amplitude-normalized quiet voices are never dropped prematurely.
         */
        fun forVocal(noiseGate: AdaptiveNoiseGate): PitchAnalyzer = PitchAnalyzer(
            detector = WindowedPitchDetector(
                delegate = HybridPitchDetector(
                    yinDetector = YinPitchDetector(
                        minFrequencyHz = 65f,
                        maxFrequencyHz = 1_200f,
                        threshold = 0.17f,
                        silenceRmsThreshold = 0.001f,
                        minConfidence = 0.52f,
                    ),
                    mpmDetector = MpmPitchDetector(
                        minFrequencyHz = 65f,
                        maxFrequencyHz = 1_200f,
                        silenceRmsThreshold = 0.001f,
                        minClarity = 0.63f,
                    ),
                ),
                analysisWindowSamples = 4_096,
                minimumSamplesBeforeDetect = 4_096,
            ),
            smoother = PitchSmoother(maxHistorySize = 5, correctOctaveErrors = true),
            silenceDetector = SilenceDetector(rmsThreshold = 0.001f),
            noiseGate = noiseGate,
        )

        /**
         * Guitar-tuned analyzer (50 Hz .. 2,200 Hz) covering low drop tunings and harmonics.
         */
        fun forGuitar(noiseGate: AdaptiveNoiseGate): PitchAnalyzer = PitchAnalyzer(
            detector = WindowedPitchDetector(
                delegate = HybridPitchDetector(
                    yinDetector = YinPitchDetector(
                        minFrequencyHz = 50f,
                        maxFrequencyHz = 2_200f,
                        threshold = 0.15f,
                        silenceRmsThreshold = 0.001f,
                        minConfidence = 0.54f,
                    ),
                    mpmDetector = MpmPitchDetector(
                        minFrequencyHz = 50f,
                        maxFrequencyHz = 2_200f,
                        silenceRmsThreshold = 0.001f,
                        minClarity = 0.68f,
                    ),
                ),
                analysisWindowSamples = 4_096,
                minimumSamplesBeforeDetect = 4_096,
            ),
            smoother = PitchSmoother(maxHistorySize = 5, correctOctaveErrors = true),
            silenceDetector = SilenceDetector(rmsThreshold = 0.001f),
            noiseGate = noiseGate,
        )
    }
}
