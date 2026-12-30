package com.arflix.tv.ui.screens.player.autosync

import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleSpeechParserTest {
    @Test
    fun parsesSrtAndStripsSdhAndMusicOnlyCues() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,000
            [music playing]

            2
            00:00:04,500 --> 00:00:06,200
            <i>Hello there!</i>

            3
            00:00:08,000 --> 00:00:10,000
            ♪ ♪

            4
            00:00:12,000 --> 00:00:14,500
            (sighs) We need to go.
        """.trimIndent()

        val cues = SubtitleSpeechParser.parseCues(srt)
        assertEquals(2, cues.size)
        assertEquals(SyncCue(4_500L, 6_200L), cues[0])
        assertEquals(SyncCue(12_000L, 14_500L), cues[1])
    }

    @Test
    fun parsesVttShortTimestampsAndAssDialogue() {
        val vtt = """
            WEBVTT

            00:12.500 --> 00:15.000
            Testing short VTT.
        """.trimIndent()
        val vttCues = SubtitleSpeechParser.parseCues(vtt)
        assertEquals(listOf(SyncCue(12_500L, 15_000L)), vttCues)

        val ass = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:01:02.10,0:01:04.50,Default,,0,0,0,,{\i1}Line one\NLine two{\i0}
            Dialogue: 0,0:01:06.00,0:01:08.00,Default,,0,0,0,,[door slams]
        """.trimIndent()
        val assCues = SubtitleSpeechParser.parseCues(ass, isAssHint = true)
        assertEquals(listOf(SyncCue(62_100L, 64_500L)), assCues)
    }
}
