package com.ashmeet07.auroramusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParserTest {
    @Test
    fun parsesMultipleTimestampsOnOneLine() {
        val lines = parseLrc("[00:01.00][00:02.50]Hello there")

        assertEquals(
            listOf(LyricLine(1_000L, "Hello there"), LyricLine(2_500L, "Hello there")),
            lines
        )
    }

    @Test
    fun convertsShortFractionsToMillisecondsAndSorts() {
        val lines = parseLrc("[01:02.3]Later\n[00:04.05]Earlier")

        assertEquals(listOf(4_050L, 62_300L), lines.map { it.timeMs })
        assertEquals(listOf("Earlier", "Later"), lines.map { it.text })
    }

    @Test
    fun ignoresTimestampLinesWithoutLyrics() {
        val lines = parseLrc("[00:00.00]\n[ar:Artist]\n[00:03.00]A lyric")

        assertEquals(listOf(LyricLine(3_000L, "A lyric")), lines)
    }

    @Test
    fun leavesPlainTextForThePlainLyricsFallback() {
        assertTrue(parseLrc("A plain text lyric\nSecond line").isEmpty())
    }
}
