package com.pitchcoach.features.songstudio

import com.pitchcoach.core.lyrics.LyricLine
import com.pitchcoach.core.pitch.FollowAlongScoreSummary
import com.pitchcoach.core.pitch.PitchIssueSpot
import com.pitchcoach.core.pitch.PitchMatchStatus
import com.pitchcoach.core.pitch.TimedPitchPoint
import com.pitchcoach.core.separation.SeparationMode
import com.pitchcoach.data.song.ImportedSong
import com.pitchcoach.data.song.MicCalibrationConfig
import com.pitchcoach.design.components.LiveUserPitchPoint

enum class MixerPreset(
    val label: String,
    val vocalGain: Float,
    val accompGain: Float,
) {
    ORIGINAL("原曲", 1.0f, 1.0f),
    LOW_VOCAL("弱原唱", 0.30f, 1.0f),
    INSTRUMENTAL("纯伴奏", 0.0f, 1.0f),
    VOCAL_ONLY("纯人声", 1.0f, 0.0f),
}

data class SongStudioUiState(
    val songs: List<ImportedSong> = emptyList(),
    val selectedSong: ImportedSong? = null,
    val isImporting: Boolean = false,
    val importProgress: Float = 0f,
    val isSeparating: Boolean = false,
    val separatingSongId: String? = null,
    val separatingSongTitle: String? = null,
    val separationMode: SeparationMode = SeparationMode.DUAL_HQ,
    val separationProgress: Float = 0f,
    val separationStatusText: String = "",
    val useHardwareAcceleration: Boolean = false,
    val isExporting: Boolean = false,
    val isAnalyzingPitch: Boolean = false,
    val pitchAnalysisProgress: Float = 0f,

    // Playback, Dual-track mixer, Pitch/Tempo Shift
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val vocalVolume: Float = 1.0f,
    val accompanimentVolume: Float = 1.0f,
    val semitoneShift: Int = 0,
    val playbackSpeed: Float = 1.0f,
    val recommendedSemitoneShift: Int? = null,
    val loopStartMs: Long? = null,
    val loopEndMs: Long? = null,

    // Lyrics (.lrc)
    val lyrics: List<LyricLine> = emptyList(),
    val currentLyricText: String? = null,
    val nextLyricText: String? = null,

    // Reference vocal pitch & loudness at current playhead
    val referencePitchPoints: List<TimedPitchPoint> = emptyList(),
    val currentRefNoteLabel: String = "--",
    val currentRefFreqText: String = "-- Hz",
    val currentRefDbText: String = "-- dB",
    val currentRefLoudnessPercent: Int = 0,

    // Follow-along live singing practice
    val isPracticing: Boolean = false,
    val micConfig: MicCalibrationConfig = MicCalibrationConfig(),
    val octaveFlexible: Boolean = false,
    val latencyOffsetMs: Int = 0,
    val liveUserPitchPoints: List<LiveUserPitchPoint> = emptyList(),
    val liveUserNoteLabel: String = "等待人声",
    val liveUserFreqText: String = "-- Hz",
    val liveUserDbText: String = "-60 dB",
    val liveUserLoudnessPercent: Int = 0,
    val liveCentsDiffText: String = "--",
    val liveMatchStatus: PitchMatchStatus = PitchMatchStatus.SILENT,
    val liveFeedbackHint: String = "建议佩戴耳机，防止伴奏串入麦克风",
    val liveScore: Int = 0,
    val lastScoreSummary: FollowAlongScoreSummary? = null,
    val worstIssueSpots: List<PitchIssueSpot> = emptyList(),
    val statusBanner: String? = null,
)
