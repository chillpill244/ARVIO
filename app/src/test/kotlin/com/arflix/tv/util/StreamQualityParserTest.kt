package com.arflix.tv.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StreamQualityParserTest {

    @Test
    fun ignores4kInsideProviderNames() {
        assertThat(StreamQualityParser.parseResolutionOrNull("4KHDHub")).isNull()
        assertThat(StreamQualityParser.parseResolutionOrNull("4KHDHub · 1080p WEB-DL x264")).isEqualTo("1080p")
        assertThat(StreamQualityParser.parseResolutionOrNull("4KHDHub_720p_HEVC.mkv")).isEqualTo("720p")
        assertThat(StreamQualityParser.parseResolutionOrNull("4KHDHub - 480p")).isEqualTo("480p")
        assertThat(StreamQualityParser.parseResolutionOrNull("4K Movies - 1080p WEB-DL")).isEqualTo("1080p")
        assertThat(StreamQualityParser.is4K("4KHDHub")).isFalse()
        assertThat(StreamQualityParser.score("4KHDHub")).isEqualTo(0)
    }

    @Test
    fun detectsTrue4kAndStandardResolutions() {
        assertThat(StreamQualityParser.parseResolutionOrNull("4KHDHub · 2160p REMUX DV")).isEqualTo("4K")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie.2025.4K.HDR.mkv")).isEqualTo("4K")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie_2025_4K_HDR.mkv")).isEqualTo("4K")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie.2025.UHD.BluRay.mkv")).isEqualTo("4K")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie.2025.1440p.WEB-DL.mkv")).isEqualTo("1440p")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie.2025.1080p.WEB-DL.mkv")).isEqualTo("1080p")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie.2025.720p.HEVC.mkv")).isEqualTo("720p")
        assertThat(StreamQualityParser.parseResolutionOrNull("Movie.2025.480p.x264.mkv")).isEqualTo("480p")
    }

    @Test
    fun prefersExplicitPixelHeightOverStale4kCandidate() {
        assertThat(
            StreamQualityParser.parseResolutionFromCandidates(
                "Movie.2025.1080p.WEB-DL.mkv",
                "4KHDHub",
                "4K"
            )
        ).isEqualTo("1080p")

        assertThat(
            StreamQualityParser.parseResolutionFromCandidates(
                null,
                "4KHDHub · S01E01 · 720p HEVC",
                "4K"
            )
        ).isEqualTo("720p")

        assertThat(
            StreamQualityParser.parseResolutionFromCandidates(
                "4KHDHub",
                "4KHDHub · WEB-DL",
                "4K"
            )
        ).isEqualTo("4K")
    }
}
