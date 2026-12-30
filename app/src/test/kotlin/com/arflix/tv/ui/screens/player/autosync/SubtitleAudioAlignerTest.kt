package com.arflix.tv.ui.screens.player.autosync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SubtitleAudioAlignerTest {
    private fun syntheticCues(offsetsSec: List<Double>, durSec: Double = 2.0): List<SyncCue> =
        offsetsSec.map { s ->
            val startMs = (s * 1000.0).toLong()
            SyncCue(startMs, startMs + (durSec * 1000.0).toLong())
        }

    // Irregular dialogue spacing across 180s (so correlation peak is sharp & unique)
    private val baseTimesSec = listOf(
        10.0, 14.2, 21.8, 25.0, 33.6, 42.1, 47.9, 55.4,
        61.2, 68.7, 74.3, 83.0, 91.5, 96.8, 108.4, 117.1,
        125.6, 134.9, 143.2, 152.7, 160.1, 171.4
    )

    @Test
    fun embeddedAlignerFindsPositiveConstantDelay() {
        val ref = syntheticCues(baseTimesSec)
        // Target is 2.4s early relative to reference => media = sub + 2400 ms
        val target = syntheticCues(baseTimesSec.map { it - 2.4 })
        val result = SubtitleAudioAligner.alignToEmbedded(target, ref)
        assertNotNull("Expected embedded alignment match", result)
        assertEquals(1.0, result!!.scale, 1e-4)
        assertTrue("Expected shift near +2400ms, got ${result.shiftMs}", abs(result.shiftMs - 2400.0) <= 100.0)
        assertEquals(SyncSource.EMBEDDED, result.source)
    }

    @Test
    fun embeddedAlignerFindsNegativeConstantDelay() {
        val ref = syntheticCues(baseTimesSec)
        // Target is 3.2s late relative to reference => media = sub - 3200 ms
        val target = syntheticCues(baseTimesSec.map { it + 3.2 })
        val result = SubtitleAudioAligner.alignToEmbedded(target, ref)
        assertNotNull(result)
        assertEquals(1.0, result!!.scale, 1e-4)
        assertTrue("Expected shift near -3200ms, got ${result.shiftMs}", abs(result.shiftMs - (-3200.0)) <= 100.0)
    }

    @Test
    fun embeddedAlignerDetectsFrameRateDrift() {
        val scale = 25.0 / 23.976
        val refTimes = baseTimesSec.map { it * scale + 1.5 }
        val ref = syntheticCues(refTimes, durSec = 2.0 * scale)
        val target = syntheticCues(baseTimesSec, durSec = 2.0)
        val result = SubtitleAudioAligner.alignToEmbedded(target, ref)
        assertNotNull("Expected drift match", result)
        assertTrue("Expected scale near $scale, got ${result!!.scale}", abs(result.scale - scale) < 0.002)
        assertTrue("Expected shift near +1500ms, got ${result.shiftMs}", abs(result.shiftMs - 1500.0) <= 250.0)
    }

    @Test
    fun speechAlignerFindsDelayWithBiasCompensation() {
        val refCues = syntheticCues(baseTimesSec)
        val totalFrames = (190_000 / SileroVadEngine.FRAME_MS) + 10
        val speech = SubtitleSpeechParser.rasterize(refCues, fromFrame = 0, frameCount = totalFrames)
        // Target subtitle is 1.6s early relative to speech grid
        val target = syntheticCues(baseTimesSec.map { it - 1.6 })
        val result = SubtitleAudioAligner.alignToSpeech(target, speech, fromFrame = 0)
        assertNotNull("Expected speech alignment match", result)
        // shiftMs compensates 200ms VAD reaction bias: 1600 - 200 = 1400ms
        assertTrue("Expected shift near +1400ms, got ${result!!.shiftMs}", abs(result.shiftMs - 1400.0) <= 150.0)
        assertEquals(SyncSource.AUDIO_VAD, result.source)
    }

    @Test
    fun offsetFormulaMatchesRendererConvention() {
        val constant = SyncAlignment(scale = 1.0, shiftMs = 2000.0, peak = 0.9, prominence = 0.5, analysedSeconds = 120.0, source = SyncSource.EMBEDDED)
        assertEquals(2_000_000L, constant.offsetUsAt(10_000_000L))

        val scale = 25.0 / 23.976
        val drifted = SyncAlignment(scale = scale, shiftMs = 0.0, peak = 0.9, prominence = 0.5, analysedSeconds = 120.0, source = SyncSource.EMBEDDED)
        val posUs = (100_000.0 * scale * 1000.0).toLong()
        val adjustedUs = posUs - drifted.offsetUsAt(posUs)
        assertTrue("Expected adjustedUs near 100s, got $adjustedUs", abs(adjustedUs - 100_000_000L) <= 2_000L)
    }

    @Test
    fun embeddedAlignerRejectsUnrelatedTimeline() {
        val ref = syntheticCues(baseTimesSec)
        val unrelated = syntheticCues(listOf(3.0, 7.0, 12.0, 16.0, 29.0, 38.0, 44.0, 51.0, 58.0, 66.0, 79.0, 88.0, 99.0, 112.0, 129.0, 148.0, 166.0))
        val result = SubtitleAudioAligner.alignToEmbedded(unrelated, ref)
        assertNull("Unrelated cues should not confidently align", result)
    }
}
