package com.pitchcoach.data.song

import com.pitchcoach.core.music.NoteMapper
import java.io.File
import java.util.Properties
import kotlin.math.roundToInt

data class PersonalVocalRange(
    val lowestMidi: Int? = null,
    val highestMidi: Int? = null,
    val sampleCount: Int = 0,
) {
    val hasRange: Boolean get() = lowestMidi != null && highestMidi != null && highestMidi >= lowestMidi

    val rangeText: String
        get() = if (lowestMidi != null && highestMidi != null) {
            "${NoteMapper.noteNameWithOctave(lowestMidi)} – ${NoteMapper.noteNameWithOctave(highestMidi)}"
        } else {
            "尚未测出（多唱几句自动记录）"
        }

    val semitoneSpan: Int
        get() = if (lowestMidi != null && highestMidi != null) (highestMidi - lowestMidi).coerceAtLeast(0) else 0

    val voiceTypeHint: String
        get() {
            val low = lowestMidi ?: return "待测音域"
            val high = highestMidi ?: return "待测音域"
            val center = (low + high) / 2f
            return when {
                center < 52f -> "男低 / 低音区"
                center < 58f -> "男中音区"
                center < 63f -> "男高 / 女低音区"
                center < 68f -> "女中音区"
                else -> "女高音区"
            }
        }

    /**
     * Recommends a semitone shift (-6..+6) so the song's vocal high/low range sits comfortably
     * inside the user's personal vocal range. Returns null if already comfortable or range unknown.
     */
    fun recommendShiftForSong(songLowMidi: Int, songHighMidi: Int): Int? {
        val myLow = lowestMidi ?: return null
        val myHigh = highestMidi ?: return null
        if (semitoneSpan < 5) return null

        val shift = when {
            songHighMidi > myHigh + 1 -> (myHigh - songHighMidi).coerceIn(-6, 0)
            songLowMidi < myLow - 1 -> (myLow - songLowMidi).coerceIn(0, 6)
            else -> 0
        }
        return shift.takeIf { it != 0 }
    }
}

/**
 * Persists the user's observed personal singing vocal range (filtered to realistic human voice MIDI 38..86).
 */
class VocalRangeStore(
    private val file: File,
) {
    fun load(): PersonalVocalRange {
        if (!file.exists()) return PersonalVocalRange()
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            PersonalVocalRange(
                lowestMidi = props.getProperty("lowestMidi")?.toIntOrNull(),
                highestMidi = props.getProperty("highestMidi")?.toIntOrNull(),
                sampleCount = props.getProperty("sampleCount")?.toIntOrNull() ?: 0,
            )
        }.getOrDefault(PersonalVocalRange())
    }

    fun recordSungMidi(midiFloat: Float): PersonalVocalRange {
        val midi = midiFloat.roundToInt()
        if (midi !in 38..86) return load() // Ignore non-vocal outliers

        val current = load()
        val newLow = current.lowestMidi?.let { minOf(it, midi) } ?: midi
        val newHigh = current.highestMidi?.let { maxOf(it, midi) } ?: midi
        val updated = PersonalVocalRange(
            lowestMidi = newLow,
            highestMidi = newHigh,
            sampleCount = current.sampleCount + 1,
        )
        save(updated)
        return updated
    }

    fun reset(): PersonalVocalRange {
        file.delete()
        return PersonalVocalRange()
    }

    private fun save(range: PersonalVocalRange) {
        file.parentFile?.mkdirs()
        val props = Properties().apply {
            range.lowestMidi?.let { setProperty("lowestMidi", it.toString()) }
            range.highestMidi?.let { setProperty("highestMidi", it.toString()) }
            setProperty("sampleCount", range.sampleCount.toString())
        }
        file.outputStream().use { props.store(it, "Personal Vocal Range") }
    }
}
