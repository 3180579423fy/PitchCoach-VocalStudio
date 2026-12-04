package com.pitchcoach.core.pitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchIssueSpotterTest {
    @Test
    fun spotsAndRanksWorstOffPitchClusters() {
        val timeline = mutableListOf<TimedFollowFeedback>()
        // Cluster 1: flat around 10s (-65 cents)
        for (i in 0 until 6) {
            timeline += TimedFollowFeedback(
                songTimeMs = 10_000L + i * 100L,
                feedback = LiveFollowFeedback(68.35f, 69.0f, -65f, PitchMatchStatus.FLAT),
            )
        }
        // In-tune section at 15s
        for (i in 0 until 5) {
            timeline += TimedFollowFeedback(
                songTimeMs = 15_000L + i * 100L,
                feedback = LiveFollowFeedback(69.05f, 69.0f, 5f, PitchMatchStatus.IN_TUNE),
            )
        }
        // Cluster 2: severely sharp around 25s (+110 cents)
        for (i in 0 until 8) {
            timeline += TimedFollowFeedback(
                songTimeMs = 25_000L + i * 100L,
                feedback = LiveFollowFeedback(73.1f, 72.0f, 110f, PitchMatchStatus.SHARP),
            )
        }

        val spots = PitchIssueSpotter.findWorstSpots(timeline, maxCount = 3)
        assertEquals(2, spots.size)
        assertEquals(25_000L, spots[0].startMs)
        assertTrue(spots[0].isSharp)
        assertEquals("C5", spots[0].referenceNoteLabel)

        assertEquals(10_000L, spots[1].startMs)
        assertFalse(spots[1].isSharp)
        assertEquals("A4", spots[1].referenceNoteLabel)
    }
}
