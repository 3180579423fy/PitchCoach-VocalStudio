package com.pitchcoach.core.pitch

import kotlin.math.abs
import kotlin.math.roundToInt

enum class PitchMatchStatus {
    SILENT,
    NO_REFERENCE,
    IN_TUNE,
    CLOSE,
    FLAT,
    SHARP,
}

data class LiveFollowFeedback(
    val userMidi: Float?,
    val referenceMidi: Float?,
    val centsDiff: Float?,
    val status: PitchMatchStatus,
)

data class FollowAlongScoreSummary(
    val score: Int,
    val matchedFrames: Int,
    val inTuneRate: Float,
    val flatRate: Float,
    val sharpRate: Float,
    val averageAbsCents: Float,
)

/**
 * Evaluates a singer's live vocal pitch against the separated song reference vocal pitch track.
 *
 * Supports optional octave-invariant matching (helpful when a male/female singer sings an octave
 * above or below the original artist) as well as strict pitch matching.
 */
object FollowAlongScorer {
    const val IN_TUNE_CENTS = 35f
    const val CLOSE_CENTS = 65f
    const val MAX_PENALTY_CENTS = 200f

    fun compareFrame(
        userMidi: Float?,
        referenceMidi: Float?,
        octaveFlexible: Boolean = false,
    ): LiveFollowFeedback {
        if (userMidi == null) {
            return LiveFollowFeedback(
                userMidi = null,
                referenceMidi = referenceMidi,
                centsDiff = null,
                status = PitchMatchStatus.SILENT,
            )
        }
        if (referenceMidi == null) {
            return LiveFollowFeedback(
                userMidi = userMidi,
                referenceMidi = null,
                centsDiff = null,
                status = PitchMatchStatus.NO_REFERENCE,
            )
        }

        var diffCents = (userMidi - referenceMidi) * 100f
        if (octaveFlexible) {
            while (diffCents > 600f) diffCents -= 1200f
            while (diffCents < -600f) diffCents += 1200f
        }

        val absDiff = abs(diffCents)
        val status = when {
            absDiff <= IN_TUNE_CENTS -> PitchMatchStatus.IN_TUNE
            absDiff <= CLOSE_CENTS -> PitchMatchStatus.CLOSE
            diffCents < 0f -> PitchMatchStatus.FLAT
            else -> PitchMatchStatus.SHARP
        }
        return LiveFollowFeedback(
            userMidi = userMidi,
            referenceMidi = referenceMidi,
            centsDiff = diffCents,
            status = status,
        )
    }

    fun summarize(
        comparisons: List<LiveFollowFeedback>,
    ): FollowAlongScoreSummary {
        val matched = comparisons.filter { it.centsDiff != null }
        if (matched.isEmpty()) {
            return FollowAlongScoreSummary(
                score = 0,
                matchedFrames = 0,
                inTuneRate = 0f,
                flatRate = 0f,
                sharpRate = 0f,
                averageAbsCents = 0f,
            )
        }

        var sumAbsCents = 0.0
        var sumFrameScore = 0.0
        var inTuneCount = 0
        var flatCount = 0
        var sharpCount = 0

        for (item in matched) {
            val diff = item.centsDiff ?: continue
            val absDiff = abs(diff)
            sumAbsCents += absDiff
            val frameScore = when {
                absDiff <= IN_TUNE_CENTS -> 100.0
                absDiff <= CLOSE_CENTS -> 85.0 - ((absDiff - IN_TUNE_CENTS) / (CLOSE_CENTS - IN_TUNE_CENTS)) * 20.0
                else -> (65.0 * (1.0 - ((absDiff - CLOSE_CENTS) / (MAX_PENALTY_CENTS - CLOSE_CENTS)).coerceIn(0f, 1f)))
            }
            sumFrameScore += frameScore

            when {
                absDiff <= IN_TUNE_CENTS -> inTuneCount++
                diff < -IN_TUNE_CENTS -> flatCount++
                diff > IN_TUNE_CENTS -> sharpCount++
            }
        }

        val n = matched.size.toFloat()
        return FollowAlongScoreSummary(
            score = (sumFrameScore / matched.size).roundToInt().coerceIn(0, 100),
            matchedFrames = matched.size,
            inTuneRate = inTuneCount / n,
            flatRate = flatCount / n,
            sharpRate = sharpCount / n,
            averageAbsCents = (sumAbsCents / matched.size).toFloat(),
        )
    }
}
