package com.pitchcoach.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrcParserTest {
    @Test
    fun parsesMultiTimestampAndMillisecondLrcLines() {
        val raw = """
            [ti:测试歌曲]
            [00:05.50]第一句歌词
            [00:12.000][01:02.25]重复副歌歌词
            [00:20.1]第三句歌词
        """.trimIndent()

        val lines = LrcParser.parse(raw)
        assertEquals(4, lines.size)
        assertEquals(5_500L, lines[0].timeMs)
        assertEquals("第一句歌词", lines[0].text)
        assertEquals(12_000L, lines[1].timeMs)
        assertEquals("重复副歌歌词", lines[1].text)
        assertEquals(20_100L, lines[2].timeMs)
        assertEquals(62_250L, lines[3].timeMs)
        assertEquals("重复副歌歌词", lines[3].text)

        val (beforeFirst, nextBefore) = LrcParser.findCurrentAndNext(lines, 1_000L)
        assertNull(beforeFirst)
        assertEquals("第一句歌词", nextBefore?.text)

        val (curr, next) = LrcParser.findCurrentAndNext(lines, 15_000L)
        assertEquals("重复副歌歌词", curr?.text)
        assertEquals("第三句歌词", next?.text)
    }
}
