package com.arflix.tv.util.smartstream

import com.arflix.tv.data.model.StreamBehaviorHints
import com.arflix.tv.data.model.StreamSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartStreamScorerTest {
    private val oledDvTv = DeviceStreamProfile(
        longSidePx = 3840,
        shortSidePx = 2160,
        hdrFormats = setOf(SmartHdrFormat.HDR10, SmartHdrFormat.HDR10_PLUS, SmartHdrFormat.DOLBY_VISION),
        hevcHardware = true,
        av1Hardware = true,
        dolbyVisionHardware = true,
        decodes4kMain10 = true,
        memoryMb = 6144,
        isMobileDevice = false,
        onCellularOrMetered = false
    )

    private val tv1080p = DeviceStreamProfile(
        longSidePx = 1920,
        shortSidePx = 1080,
        hdrFormats = emptySet(),
        hevcHardware = true,
        av1Hardware = false,
        dolbyVisionHardware = false,
        decodes4kMain10 = false,
        memoryMb = 2048,
        isMobileDevice = false,
        onCellularOrMetered = false
    )

    private val mobileCellular = DeviceStreamProfile(
        longSidePx = 2400,
        shortSidePx = 1080,
        hdrFormats = setOf(SmartHdrFormat.HDR10, SmartHdrFormat.DOLBY_VISION),
        hevcHardware = true,
        av1Hardware = false,
        dolbyVisionHardware = true,
        decodes4kMain10 = true,
        memoryMb = 8192,
        isMobileDevice = true,
        onCellularOrMetered = true
    )

    private fun stream(
        name: String,
        quality: String,
        size: String,
        cached: Boolean = true,
        host: String = "https://cdn.example.com/file.mkv",
        bingeGroup: String? = null
    ) = StreamSource(
        source = name,
        addonName = "TestAddon",
        addonId = "test",
        quality = quality,
        size = size,
        url = host,
        behaviorHints = StreamBehaviorHints(cached = cached, bingeGroup = bingeGroup)
    )

    @Test
    fun oledTvPrefersDolbyVisionOverHdr10AndSdr() {
        val sdr = stream("Movie.2160p.WEB-DL.HEVC.ENG", "4K", "16 GB")
        val hdr10 = stream("Movie.2160p.WEB-DL.HEVC.HDR10.ENG", "4K", "16 GB")
        val dv = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "16 GB")

        val best = SmartStreamScorer.pickBest(listOf(sdr, hdr10, dv), oledDvTv, isEpisode = false)
        assertNotNull(best)
        assertEquals(dv, best!!.stream)
        assertTrue(best.reasons.any { it.contains("Dolby Vision") })
    }

    @Test
    fun oledTvPrefersLean4kDvOverBloatedRemuxToBufferLess() {
        val remux = stream("Movie.2160p.REMUX.HEVC.DV.ENG", "4K", "78 GB")
        val webdl = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "18 GB")

        val best = SmartStreamScorer.pickBest(listOf(remux, webdl), oledDvTv, isEpisode = false)
        assertEquals(webdl, best!!.stream)
    }

    @Test
    fun non4kDeviceAvoids4kAndPicks1080p() {
        val uhdDv = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "18 GB")
        val fhd = stream("Movie.1080p.WEB-DL.H264.ENG", "1080p", "6 GB")

        val best = SmartStreamScorer.pickBest(listOf(uhdDv, fhd), tv1080p, isEpisode = false)
        assertEquals(fhd, best!!.stream)
    }

    @Test
    fun mobileOnCellularPrefersLean1080pOver4k() {
        val uhd = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "20 GB")
        val fhdBig = stream("Movie.1080p.REMUX.H264.ENG", "1080p", "25 GB")
        val fhdLean = stream("Movie.1080p.WEB-DL.HEVC.ENG", "1080p", "3.5 GB")

        val best = SmartStreamScorer.pickBest(listOf(uhd, fhdBig, fhdLean), mobileCellular, isEpisode = false)
        assertEquals(fhdLean, best!!.stream)
    }

    @Test
    fun tieBreakerPrefersMultiLangThenEnglishThenOther() {
        val other = stream("Movie.2160p.WEB-DL.HEVC.DV.FRA", "4K", "16 GB")
        val english = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "16 GB")
        val multi = stream("Movie.2160p.WEB-DL.HEVC.DV.MULTi.ENG.HIN", "4K", "16 GB")

        val ranked = SmartStreamScorer.rank(listOf(other, english, multi), oledDvTv, isEpisode = false)
        assertEquals(listOf(multi, english, other), ranked.map { it.stream })
    }

    @Test
    fun parserDoesNotMisclassify4kHdHubProviderAs4k() {
        val s = stream("4KHDHub · Movie.1080p.HEVC.HDR10.ENG", "4K", "6 GB")
        val meta = StreamMetadataParser.parse(s)
        assertEquals(SmartResolution.FHD1080, meta.resolution)
    }

    @Test
    fun unhealthyHostDropsBelowHealthyMatch() {
        val badHost = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "16 GB", host = "https://bad.example.com/a.mkv")
        val goodHost = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "16 GB", host = "https://good.example.com/b.mkv")

        val best = SmartStreamScorer.pickBest(
            streams = listOf(badHost, goodHost),
            device = oledDvTv,
            isEpisode = false,
            hostHealthPenalty = { if (it.url!!.contains("bad")) 30 else 0 }
        )
        assertEquals(goodHost, best!!.stream)
    }

    @Test
    fun respectsMaxQualityCapEvenOnOledTv() {
        val uhd = stream("Movie.2160p.WEB-DL.HEVC.DV.ENG", "4K", "16 GB")
        val fhd = stream("Movie.1080p.WEB-DL.HEVC.ENG", "1080p", "6 GB")

        val best = SmartStreamScorer.pickBest(listOf(uhd, fhd), oledDvTv, isEpisode = false, maxQualityCap = "1080p")
        assertEquals(fhd, best!!.stream)
    }
}
