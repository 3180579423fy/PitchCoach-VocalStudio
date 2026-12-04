package com.pitchcoach.core.pitch

import com.pitchcoach.core.music.NoteMapper
import kotlin.math.abs
import kotlin.math.roundToInt

data class TimedFollowFeedback(
    val songTimeMs: Long,
    val feedback: LiveFollowFeedback,
)

data class PitchIssueSpot(
    val startMs: Long,
    val endMs: Long,
    val averageCentsDiff: Float,
    val referenceNoteLabel: String?,
) {
    val isSharp: Boolean get() = averageCentsDiff > 0f
    val directionLabel: String get() = if (isSharp) "偏高" else "偏低"
    val summaryText: String
        get() {
            val sec = (startMs / 1000L).coerceAtLeast(0L)
            val timeStr = "%02d:%02d".format(sec / 60L, sec % 60L)
            val notePart = referenceNoteLabel?.let { "($it) " }.orEmpty()
            return "$timeStr $notePart$directionLabel ${abs(averageCentsDiff).roundToInt()}c"
        }
}

/**
 * Spots the top off-pitch moments in a follow-along take so the singer can jump straight
 * into an AB loop around each troublesome phrase.
 */
object PitchIssueSpotter {
    private const val OFF_PITCH_THRESHOLD_CENTS = 40f
    private const val MAX_GAP_MS = 450L
    private const val MIN_FRAMES_PER_CLUSTER = 3

    fun findWorstSpots(
        timeline: List<TimedFollowFeedback>,
        maxCount: Int = 3,
    ): List<PitchIssueSpot> {
        val offPitch = timeline.filter { item ->
            val diff = item.feedback.centsDiff
            diff != null && abs(diff) >= OFF_PITCH_THRESHOLD_CENTS
        }
        if (offPitch.isEmpty()) return emptyList()

        val clusters = mutableListOf<MutableList<TimedFollowFeedback>>()
        for (item in offPitch) {
            val lastCluster = clusters.lastOrNull()
            val lastItem = lastCluster?.lastOrNull()
            val sameDirection = lastItem != null &&
                ((lastItem.feedback.centsDiff ?: 0f) * (item.feedback.centsDiff ?: 0f) > 0f)
            if (lastCluster != null && lastItem != null && sameDirection &&
                item.songTimeMs - lastItem.songTimeMs <= MAX_GAP_MS
            ) {
                lastCluster.add(item)
            } else {
                clusters.add(mutableListOf(item))
            }
        }

        return clusters
            .filter { it.size >= MIN_FRAMES_PER_CLUSTER }
            .map { cluster ->
                val avgDiff = cluster.mapNotNull { it.feedback.centsDiff }.average().toFloat()
                val avgRefMidi = cluster.mapNotNull { it.feedback.referenceMidi }.takeIf { it.isNotEmpty() }?.average()
                val refNote = avgRefMidi?.roundToInt()?.let { NoteMapper.noteNameWithOctave(it) }
                PitchIssueSpot(
                    startMs = cluster.first().songTimeMs,
                    endMs = cluster.last().songTimeMs,
                    averageCentsDiff = avgDiff,
                    referenceNoteLabel = refNote,
                )
            }
            .sortedByDescending { abs(it.averageCentsDiff) * (1f + (it.endMs - it.startMs).coerceAtMost(3000L) / 3000f) }
            .take(maxCount)
    }
}
