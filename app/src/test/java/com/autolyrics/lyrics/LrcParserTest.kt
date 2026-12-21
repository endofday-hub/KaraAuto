package com.autolyrics.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun parsesStandardAndSingleDigitMinuteTimestamps() {
        val lrc = """
            [0:05.50] 첫 번째 줄
            [01:12.345] 두 번째 줄
        """.trimIndent()
        val lines = LrcParser.parse(lrc)
        assertEquals(2, lines.size)
        assertEquals(5_500L, lines[0].timeMs)
        assertEquals("첫 번째 줄", lines[0].text)
        assertEquals(72_345L, lines[1].timeMs)
        assertEquals("두 번째 줄", lines[1].text)
    }

    @Test
    fun appliesOffsetTag() {
        val lrc = """
            [offset:+500]
            [00:10.00] 가사
        """.trimIndent()
        val lines = LrcParser.parse(lrc)
        assertEquals(1, lines.size)
        assertEquals(10_500L, lines[0].timeMs)
    }

    @Test
    fun parsesKaraokeWordsAndFormatsTimestamp() {
        val elrc = "[00:02.00]<00:02.00>hello <00:02.50>world"
        val lines = LrcParser.parseKaraoke(elrc)
        assertEquals(1, lines.size)
        assertEquals(2, lines[0].words.size)
        assertEquals(2_500L, lines[0].words[1].timeMs)
        assertTrue(LrcParser.formatTimestamp(61_230L) == "01:01.23")
    }
}
