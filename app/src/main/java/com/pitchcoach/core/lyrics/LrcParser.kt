package com.pitchcoach.core.lyrics

import java.io.File
import java.nio.charset.Charset

data class LyricLine(
    val timeMs: Long,
    val text: String,
)

/**
 * Parses standard .lrc lyric files supporting:
 * - Multiple timestamps per line: `[00:12.34][01:20.00]歌词内容`
 * - Both 2-digit centiseconds (`[mm:ss.xx]`) and 3-digit milliseconds (`[mm:ss.xxx]`)
 * - UTF-8 (with optional BOM) and GBK/GB18030 fallback for Chinese lyric files
 */
object LrcParser {
    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

    fun parseBytes(bytes: ByteArray): List<LyricLine> {
        val text = decodeBestCharset(bytes)
        return parse(text)
    }

    fun parseFile(file: File): List<LyricLine> {
        if (!file.exists()) return emptyList()
        return parseBytes(file.readBytes())
    }

    fun parse(content: String): List<LyricLine> {
        val entries = mutableListOf<LyricLine>()
        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim().removePrefix("\uFEFF")
            if (line.isBlank()) return@forEach

            val matches = TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) return@forEach

            val lyricText = TIMESTAMP_REGEX.replace(line, "").trim()
            if (lyricText.isBlank()) return@forEach

            for (match in matches) {
                val min = match.groupValues[1].toLongOrNull() ?: continue
                val sec = match.groupValues[2].toLongOrNull() ?: continue
                val fracStr = match.groupValues[3]
                val ms = when (fracStr.length) {
                    0 -> 0L
                    1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                    else -> (fracStr.take(3).toLongOrNull() ?: 0L)
                }
                entries.add(LyricLine(timeMs = min * 60_000L + sec * 1_000L + ms, text = lyricText))
            }
        }
        return entries.sortedBy { it.timeMs }
    }

    /** Returns Pair(currentLine, nextLine) for [positionMs]. */
    fun findCurrentAndNext(lines: List<LyricLine>, positionMs: Long): Pair<LyricLine?, LyricLine?> {
        if (lines.isEmpty()) return null to null
        var low = 0
        var high = lines.lastIndex
        var idx = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                idx = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return if (idx < 0) {
            null to lines.firstOrNull()
        } else {
            lines[idx] to lines.getOrNull(idx + 1)
        }
    }

    private fun decodeBestCharset(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        // If UTF-8 decoding produces replacement chars (U+FFFD), try GBK/GB18030 for legacy Chinese .lrc files
        if ('\uFFFD' in utf8) {
            val gbk = runCatching { Charset.forName("GB18030") }.getOrNull()
                ?: runCatching { Charset.forName("GBK") }.getOrNull()
            if (gbk != null) {
                return String(bytes, gbk)
            }
        }
        return utf8
    }
}
