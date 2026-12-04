package com.pitchcoach.core.music

import com.pitchcoach.data.song.VocalRangeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VocalExerciseAndRangeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun buildsFiveNoteScaleStepsAndReferenceTimeline() {
        val steps = VocalExerciseEngine.buildSteps(VocalExerciseType.FIVE_NOTE_SCALE, rootMidi = 60)
        assertEquals(9, steps.size)
        assertEquals("C4", steps.first().noteName)
        assertEquals("G4", steps[4].noteName)
        assertEquals("C4", steps.last().noteName)

        val timeline = VocalExerciseEngine.buildReferenceTimeline(steps, timeOffsetMs = 1_000L)
        assertTrue(timeline.size > 50)
        assertEquals(1_000L, timeline.first().timeMs)
    }

    @Test
    fun tracksPersonalVocalRangeAndRecommendsTransposition() {
        val store = VocalRangeStore(tempFolder.newFile("range.properties"))
        store.recordSungMidi(50.2f) // D3
        val range = store.recordSungMidi(65.1f) // F4

        assertTrue(range.hasRange)
        assertEquals(50, range.lowestMidi)
        assertEquals(65, range.highestMidi)
        assertEquals("D3 – F4", range.rangeText)

        // Song peaking at A4 (69) is 4 semitones too high -> recommend -4
        assertEquals(-4, range.recommendShiftForSong(songLowMidi = 55, songHighMidi = 69))
        // Song peaking at E4 (64) sits comfortably inside D3..F4 -> null
        assertNull(range.recommendShiftForSong(songLowMidi = 52, songHighMidi = 64))
    }
}
