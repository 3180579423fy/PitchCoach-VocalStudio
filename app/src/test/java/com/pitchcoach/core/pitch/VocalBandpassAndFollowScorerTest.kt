package com.pitchcoach.core.pitch

import com.pitchcoach.core.audio.VocalBandpassFilter
import com.pitchcoach.core.audio.VolumeAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VocalBandpassAndFollowScorerTest {
    @Test
    fun vocalBandpassPassesVoiceAndAttenuatesOutOfBandNoise() {
        val sr = 44_100
        val n = 4_096
        val voice440 = FloatArray(n) { i -> sin(2.0 * PI * 440.0 * i / sr).toFloat() }
        val rumble20 = FloatArray(n) { i -> sin(2.0 * PI * 20.0 * i / sr).toFloat() }
        val hiss6000 = FloatArray(n) { i -> sin(2.0 * PI * 6000.0 * i / sr).toFloat() }

        val voiceRms = VolumeAnalyzer.rms(VocalBandpassFilter(sr).process(voice440))
        val rumbleRms = VolumeAnalyzer.rms(VocalBandpassFilter(sr).process(rumble20))
        val hissRms = VolumeAnalyzer.rms(VocalBandpassFilter(sr).process(hiss6000))

        assertTrue("440Hz voice should pass cleanly, got $voiceRms", voiceRms > 0.55f)
        assertTrue("20Hz rumble should be strongly attenuated, got $rumbleRms", rumbleRms < 0.15f)
        assertTrue("6kHz hiss should be strongly attenuated, got $hissRms", hissRms < 0.10f)
    }

    @Test
    fun followAlongScorerHandlesInTuneSharpFlatAndOctaveFlexible() {
        val inTune = FollowAlongScorer.compareFrame(userMidi = 69.1f, referenceMidi = 69.0f)
        assertEquals(PitchMatchStatus.IN_TUNE, inTune.status)

        val sharp = FollowAlongScorer.compareFrame(userMidi = 70.0f, referenceMidi = 69.0f)
        assertEquals(PitchMatchStatus.SHARP, sharp.status)

        val flat = FollowAlongScorer.compareFrame(userMidi = 68.0f, referenceMidi = 69.0f)
        assertEquals(PitchMatchStatus.FLAT, flat.status)

        val octaveBelowStrict = FollowAlongScorer.compareFrame(userMidi = 57.05f, referenceMidi = 69.0f, octaveFlexible = false)
        assertEquals(PitchMatchStatus.FLAT, octaveBelowStrict.status)

        val octaveBelowFlex = FollowAlongScorer.compareFrame(userMidi = 57.05f, referenceMidi = 69.0f, octaveFlexible = true)
        assertEquals(PitchMatchStatus.IN_TUNE, octaveBelowFlex.status)

        val summary = FollowAlongScorer.summarize(listOf(inTune, inTune, sharp, flat))
        assertEquals(4, summary.matchedFrames)
        assertEquals(0.5f, summary.inTuneRate, 1e-4f)
        assertEquals(0.25f, summary.sharpRate, 1e-4f)
        assertEquals(0.25f, summary.flatRate, 1e-4f)
        assertTrue("Summary score should be reasonable (0..100), got ${summary.score}", summary.score in 50..90)
    }
}
