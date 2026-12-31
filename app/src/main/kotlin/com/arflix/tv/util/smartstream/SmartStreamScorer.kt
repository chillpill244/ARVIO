package com.arflix.tv.util.smartstream

import com.arflix.tv.data.model.StreamSource
import kotlin.math.log2
import kotlin.math.min

data class ScoredStream(
    val stream: StreamSource,
    val metadata: StreamMetadata,
    val score: Double,
    val summary: String,
    val reasons: List<String>
)

/**
 * Pure-Kotlin device-aware stream scorer for both:
 * - Direct Play / Next Episode autoplay (`PlayerViewModel`)
 * - "Play best for this device" card (`StreamSelector`)
 *
 * Priorities:
 * 1. Instant/cached playability + healthy hosts (minimal buffering).
 * 2. Resolution matched to device capability (no 4K on non-4K devices; 1080p cap on mobile cellular).
 * 3. Dolby Vision / HDR10+ / HDR10 strongly preferred on capable OLED/HDR displays; unsupported DV penalized.
 * 4. Bitrate sweet spot (lean encodes beat bloated remuxes to reduce buffering).
 * 5. Tie-breaker: Multi-language first, then English.
 */
object SmartStreamScorer {
    private const val BINGE_GROUP_BONUS = 25.0
    private const val HEAVY_4K_MBPS = 40.0

    private data class Target(
        val lines: Int,
        val sweetLowMbps: Double,
        val sweetHighMbps: Double,
        val saveData: Boolean
    )

    private fun buildTarget(device: DeviceStreamProfile, maxQualityCap: String): Target {
        val saveData = device.isMobileDevice && device.onCellularOrMetered
        val capLines = when (maxQualityCap) {
            "720p" -> 720
            "1080p" -> 1080
            "4K" -> 2160
            else -> Int.MAX_VALUE
        }
        val lines = min(
            min(device.displayLines, device.maxComfortableLines),
            capLines
        ).coerceAtLeast(720)

        val (low, high) = when {
            saveData -> 2.5 to 6.0
            lines <= 800 -> 1.5 to 5.0
            lines <= 1300 -> 4.0 to 12.0
            lines <= 1700 -> 6.0 to 25.0
            else -> 12.0 to 40.0
        }
        return Target(lines = lines, sweetLowMbps = low, sweetHighMbps = high, saveData = saveData)
    }

    fun rank(
        streams: List<StreamSource>,
        device: DeviceStreamProfile,
        isEpisode: Boolean,
        maxQualityCap: String = "Any",
        preferredBingeGroup: String? = null,
        hostHealthPenalty: (StreamSource) -> Int = { 0 },
        addonHealthBias: (String) -> Int = { 0 }
    ): List<ScoredStream> {
        if (streams.isEmpty()) return emptyList()
        val target = buildTarget(device, maxQualityCap)
        val runtimeSec = if (isEpisode) 45 * 60 else 120 * 60
        val binge = preferredBingeGroup?.trim()?.takeIf { it.isNotEmpty() }

        val capLines = when (maxQualityCap) {
            "720p" -> 720
            "1080p" -> 1080
            "4K" -> 2160
            else -> Int.MAX_VALUE
        }

        val scored = streams.mapIndexed { index, stream ->
            val meta = StreamMetadataParser.parse(stream)
            var score = 0.0

            // 1. Playability / instant startup (buffering protection)
            score += when {
                meta.isMagnet -> -200.0
                meta.notWebReady || meta.instant == SmartInstant.NO -> -40.0
                meta.instant == SmartInstant.YES -> 45.0
                else -> 15.0
            }

            // Live host & addon health from playback telemetry
            score -= hostHealthPenalty(stream).toDouble()
            score += addonHealthBias(stream.addonId).toDouble()

            // 2. Resolution matched to device & user max-quality cap
            val lines = meta.resolution?.lines
            score += if (lines == null) {
                12.0
            } else {
                30.0 * min(lines, target.lines).toDouble() / target.lines.toDouble()
            }
            if (lines != null && lines > device.maxComfortableLines) {
                // Non-4K devices & cellular mobile strongly avoid 4K
                score -= 70.0
            }
            if (lines != null && lines > capLines) {
                score -= 50.0
            }

            // 3. Bitrate sweet spot (lean high-quality encodes buffer less than bloated remuxes)
            val mbps = meta.sizeBytes?.let { it * 8.0 / runtimeSec / 1_000_000.0 }
            score += when {
                mbps == null -> 5.0
                mbps < target.sweetLowMbps -> 15.0 * (mbps / target.sweetLowMbps)
                mbps <= target.sweetHighMbps -> 15.0
                else -> {
                    val perDoubling = if (target.saveData) 24.0 else 12.0
                    15.0 - min(45.0, perDoubling * log2(mbps / target.sweetHighMbps))
                }
            }

            // 4. Hardware codec match
            score += when (meta.codec) {
                SmartCodec.AV1 -> when {
                    device.av1Hardware -> 6.0
                    lines != null && lines >= 2160 -> -50.0
                    else -> -30.0
                }
                SmartCodec.HEVC -> if (device.hevcHardware) 6.0 else -30.0
                SmartCodec.H264 -> 4.0
                SmartCodec.OTHER -> -5.0
                null -> 0.0
            }

            // 5. HDR / Dolby Vision preference on capable OLED/HDR displays
            if (meta.hdr != null) {
                if (meta.hdr in device.hdrFormats && (meta.hdr != SmartHdrFormat.DOLBY_VISION || device.dolbyVisionHardware)) {
                    val hdrBonus = when (meta.hdr) {
                        SmartHdrFormat.DOLBY_VISION -> 24.0
                        SmartHdrFormat.HDR10_PLUS -> 18.0
                        SmartHdrFormat.HDR10 -> 14.0
                    }
                    score += if (target.saveData) hdrBonus / 2.0 else hdrBonus
                } else if (meta.hdr == SmartHdrFormat.DOLBY_VISION) {
                    score -= 15.0
                }
            }

            // 6. Heavy 4K protection on limited RAM (< 5.5 GB): mild nudge only when RAM is
            // tight so 4K TVs with 2–3 GB RAM still prefer 4K DV/HDR10 over 1080p.
            if (device.memoryTier != SmartMemoryTier.AMPLE && lines != null && lines >= 2160) {
                if (meta.releaseSource == SmartReleaseSource.REMUX || (mbps != null && mbps > HEAVY_4K_MBPS)) {
                    score -= 10.0
                }
            }

            // 7. Source & audio quality
            score += when (meta.releaseSource) {
                SmartReleaseSource.WEBDL, SmartReleaseSource.BLURAY -> 6.0
                SmartReleaseSource.REMUX -> if (device.memoryTier == SmartMemoryTier.AMPLE && !target.saveData) 5.0 else 0.0
                SmartReleaseSource.WEBRIP -> 3.0
                SmartReleaseSource.HDTV -> 1.0
                null -> 2.0
            }
            score += when {
                SmartAudioTag.ATMOS in meta.audio || SmartAudioTag.DD_PLUS in meta.audio -> 3.0
                meta.audio.isNotEmpty() -> 1.0
                else -> 0.0
            }

            // 8. Next-episode release continuity bonus
            if (binge != null && stream.behaviorHints?.bingeGroup == binge) {
                score += BINGE_GROUP_BONUS
            }

            // 9. Low-quality rip penalty
            if (meta.isLowQuality) score -= 120.0

            val reasons = buildReasons(meta, device, target, mbps)
            IndexedScore(
                index = index,
                langTieRank = languageTieRank(meta),
                scored = ScoredStream(
                    stream = stream,
                    metadata = meta,
                    score = score,
                    summary = meta.formatSummary(),
                    reasons = reasons
                )
            )
        }

        // Tie-breaker: Multi-language (2) > English (1) > Other (0), then original order.
        // Round score to nearest integer so nearly-identical scores also honor the tie-breaker.
        return scored
            .sortedWith(
                compareByDescending<IndexedScore> { Math.round(it.scored.score) }
                    .thenByDescending { it.langTieRank }
                    .thenBy { it.index }
            )
            .map { it.scored }
    }

    fun pickBest(
        streams: List<StreamSource>,
        device: DeviceStreamProfile,
        isEpisode: Boolean,
        maxQualityCap: String = "Any",
        preferredBingeGroup: String? = null,
        hostHealthPenalty: (StreamSource) -> Int = { 0 },
        addonHealthBias: (String) -> Int = { 0 }
    ): ScoredStream? {
        val ranked = rank(
            streams = streams,
            device = device,
            isEpisode = isEpisode,
            maxQualityCap = maxQualityCap,
            preferredBingeGroup = preferredBingeGroup,
            hostHealthPenalty = hostHealthPenalty,
            addonHealthBias = addonHealthBias
        )
        return ranked.firstOrNull { !it.metadata.isLowQuality && !it.metadata.isMagnet && !it.metadata.notWebReady }
            ?: ranked.firstOrNull { !it.metadata.isMagnet }
            ?: ranked.firstOrNull()
    }

    /** Tie-breaker priority: Multi-language (2) > English (1) > Other (0). */
    private fun languageTieRank(meta: StreamMetadata): Int = when {
        meta.isMultiLang -> 2
        meta.isEnglish -> 1
        else -> 0
    }

    private data class IndexedScore(
        val index: Int,
        val langTieRank: Int,
        val scored: ScoredStream
    )

    private fun buildReasons(
        meta: StreamMetadata,
        device: DeviceStreamProfile,
        target: Target,
        mbps: Double?
    ): List<String> = buildList {
        if (meta.hdr != null && meta.hdr in device.hdrFormats &&
            (meta.hdr != SmartHdrFormat.DOLBY_VISION || device.dolbyVisionHardware)
        ) {
            add("${meta.hdr.label} supported")
        }
        if (meta.codec == SmartCodec.HEVC && device.hevcHardware) add("HW decoded")
        else if (meta.codec == SmartCodec.AV1 && device.av1Hardware) add("HW AV1")
        if (target.saveData && (meta.resolution?.lines ?: 0) <= 1080) {
            add("1080p · Mobile data")
        } else if (device.maxComfortableLines <= 1080 && (meta.resolution?.lines ?: 0) <= 1080) {
            add("Best for 1080p device")
        }
        if (mbps != null && mbps <= target.sweetHighMbps && meta.instant == SmartInstant.YES) {
            add("Low buffering")
        } else if (meta.instant == SmartInstant.YES) {
            add("Instant start")
        }
        if (meta.isMultiLang) add("Multi-audio")
        else if (meta.isEnglish) add("English")
    }.take(3)
}
