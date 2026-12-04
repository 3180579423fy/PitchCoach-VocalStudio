package com.pitchcoach.features.pitchmeter

import com.pitchcoach.core.music.NoteMapper
import com.pitchcoach.data.database.PracticeSessionEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class SessionHistoryItemUiState(
    val id: String,
    val titleText: String,
    val modeBadge: String,
    val startedAtText: String,
    val durationText: String,
    val scoreText: String,
    val averageAbsCentsText: String,
    val stabilityText: String,
    val biasSummaryText: String,
    val rangeText: String,
    val voicedFramesText: String,
    val isPlaying: Boolean = false,
) {
    companion object {
        private val dateFormatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        fun fromEntity(
            entity: PracticeSessionEntity,
            isPlaying: Boolean = false,
        ): SessionHistoryItemUiState {
            val durationSeconds = ((entity.endedAt - entity.startedAt) / 1000L).coerceAtLeast(0L)
            val low = entity.noteRangeLow
            val high = entity.noteRangeHigh
            val rangeText = when {
                low != null && high != null ->
                    "${NoteMapper.noteNameWithOctave(low)}-${NoteMapper.noteNameWithOctave(high)}"
                else -> "--"
            }

            val isFollowAlong = entity.type.startsWith("follow_along:")
            val songName = if (isFollowAlong) {
                entity.type.removePrefix("follow_along:").ifBlank { "歌曲跟唱" }
            } else {
                "清唱 / 自由练声"
            }
            val modeBadge = if (isFollowAlong) "跟唱录音" else "清唱练习"

            // Derive an intuitive 0..100 pitch accuracy score from averageAbsCents + stability
            val pitchScore = if (entity.voicedFrameCount <= 0) {
                0
            } else {
                val centsScore = (100f - (entity.averageAbsCents / 1.4f)).coerceIn(0f, 100f)
                val blended = if (isFollowAlong) centsScore else (centsScore * 0.7f + entity.stabilityScore * 0.3f)
                blended.roundToInt().coerceIn(0, 100)
            }

            val flatPct = (entity.flatRate * 100f).roundToInt()
            val sharpPct = (entity.sharpRate * 100f).roundToInt()
            val biasSummary = "偏高 $sharpPct% · 偏低 $flatPct%"

            return SessionHistoryItemUiState(
                id = entity.id,
                titleText = songName,
                modeBadge = modeBadge,
                startedAtText = dateFormatter.format(Date(entity.startedAt)),
                durationText = if (durationSeconds >= 60L) {
                    "${durationSeconds / 60L} 分 ${durationSeconds % 60L} 秒"
                } else {
                    "$durationSeconds 秒"
                },
                scoreText = if (entity.voicedFrameCount > 0) "$pitchScore 分" else "--",
                averageAbsCentsText = "%.0f cents".format(entity.averageAbsCents),
                stabilityText = "%.0f%%".format(entity.stabilityScore),
                biasSummaryText = biasSummary,
                rangeText = rangeText,
                voicedFramesText = "${entity.voicedFrameCount}/${entity.totalFrameCount}",
                isPlaying = isPlaying,
            )
        }
    }
}
