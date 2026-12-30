package com.arflix.tv.util.smartstream

import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.util.StreamQualityParser

enum class SmartResolution(val lines: Int, val label: String) {
    SD(480, "SD"),
    HD720(720, "720p"),
    FHD1080(1080, "1080p"),
    QHD1440(1440, "1440p"),
    UHD4K(2160, "4K")
}

enum class SmartCodec(val label: String) {
    AV1("AV1"),
    HEVC("HEVC"),
    H264("H.264"),
    OTHER("Other")
}

enum class SmartReleaseSource(val rank: Int, val label: String) {
    HDTV(1, "HDTV"),
    WEBRIP(2, "WEBRip"),
    WEBDL(3, "WEB-DL"),
    BLURAY(4, "Blu-ray"),
    REMUX(5, "Remux")
}

enum class SmartAudioTag { ATMOS, DD_PLUS, DTS_TRUEHD, STEREO }

enum class SmartInstant { YES, UNKNOWN, NO }

data class StreamMetadata(
    val resolution: SmartResolution?,
    val hdr: SmartHdrFormat?,
    val codec: SmartCodec?,
    val audio: Set<SmartAudioTag>,
    val releaseSource: SmartReleaseSource?,
    val sizeBytes: Long?,
    val instant: SmartInstant,
    val isLowQuality: Boolean,
    val isMultiLang: Boolean,
    val isEnglish: Boolean,
    val isMagnet: Boolean,
    val notWebReady: Boolean
) {
    fun formatSummary(): String = buildList {
        resolution?.let { add(it.label) }
        codec?.takeIf { it != SmartCodec.OTHER }?.let { add(it.label) }
        hdr?.let { add(it.label) }
        if (instant == SmartInstant.YES) add("Cached")
        if (isMultiLang) add("Multi")
        else if (isEnglish) add("EN")
        sizeBytes?.takeIf { it > 0L }?.let { add(formatBytes(it)) }
    }.joinToString(" · ")

    companion object {
        fun formatBytes(bytes: Long): String {
            val gb = bytes / 1_000_000_000.0
            return if (gb >= 1.0) {
                val tenths = (gb * 10.0).toLong()
                "${tenths / 10}.${tenths % 10} GB"
            } else {
                "${(bytes / 1_000_000.0).toLong().coerceAtLeast(1)} MB"
            }
        }
    }
}

/**
 * Clean-room stream metadata parser reusing [StreamQualityParser] so provider names
 * containing "4K" (e.g. "4KHDHub") never misclassify 1080p/720p streams as 4K.
 */
object StreamMetadataParser {
    private const val B = "(?<![a-z0-9])"
    private const val E = "(?![a-z0-9])"

    private val HDR_DV = Regex("${B}(dv|dovi|dolby ?vision)$E")
    private val HDR_10_PLUS = Regex("${B}(hdr10\\+|hdr10plus|hdr10p)")
    private val HDR_10 = Regex("${B}(hdr10|hdr|hlg)$E")

    private val CODEC_AV1 = Regex("${B}av1$E")
    private val CODEC_HEVC = Regex("${B}(hevc|x265|h ?265)$E")
    private val CODEC_H264 = Regex("${B}(avc|x264|h ?264)$E")
    private val CODEC_OTHER = Regex("${B}(vp9|xvid|divx|mpeg2)$E")

    private val AUDIO_ATMOS = Regex("${B}atmos$E")
    private val AUDIO_DDP = Regex("${B}(ddp|dd\\+|eac3|e ac 3|ac3|dd 5 1|dolby digital)")
    private val AUDIO_DTS_THD = Regex("${B}(dts|truehd|true hd)")
    private val AUDIO_STEREO = Regex("${B}(2 0|2ch|stereo)$E")

    private val SRC_REMUX = Regex("${B}remux$E")
    private val SRC_BLURAY = Regex("${B}(bluray|blu ray|bdrip|brrip)$E")
    private val SRC_WEBDL = Regex("${B}(web dl|webdl)$E")
    private val SRC_WEBRIP = Regex("${B}(webrip|web rip)$E")
    private val SRC_HDTV = Regex("${B}(hdtv|pdtv|dsr)$E")

    private val LOW_QUALITY = Regex("${B}(cam|camrip|hdcam|hdts|telesync|hdtc|telecine|scr|screener|dvdscr|r5)$E")
    private val INSTANT_MARKER = Regex("(⚡|rd\\+|ad\\+|tb\\+|pm\\+|dl\\+|${B}(instant|cached)$E)")
    private val UNCACHED_MARKER = Regex("(⏳|⬇|${B}(uncached|not cached|downloading|queued)$E)")

    private val MULTI_LANG = Regex("${B}(multi|multi ?audio|multi ?lang|dual ?audio|dual ?lang)$E")
    private val ENGLISH = Regex("${B}(eng|english)$E")
    private val LANG_TOKEN_PATTERNS = listOf(
        Regex("${B}(eng|english)$E"),
        Regex("${B}(hin|hindi)$E"),
        Regex("${B}(tel|telugu)$E"),
        Regex("${B}(tam|tamil)$E"),
        Regex("${B}(mal|malayalam)$E"),
        Regex("${B}(kan|kannada)$E"),
        Regex("${B}(spa|spanish|esp|latino)$E"),
        Regex("${B}(fra|french|vff|vfq|truefrench)$E"),
        Regex("${B}(deu|ger|german)$E"),
        Regex("${B}(ita|italian)$E"),
        Regex("${B}(por|portuguese|dublado)$E"),
        Regex("${B}(rus|russian)$E"),
        Regex("${B}(jpn|jap|japanese)$E"),
        Regex("${B}(kor|korean)$E"),
        Regex("${B}(chi|zho|chinese|mandarin)$E"),
        Regex("${B}(ara|arabic)$E"),
        Regex("${B}(pol|polish)$E"),
        Regex("${B}(tur|turkish)$E")
    )

    private val SIZE_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(tb|gb|gib|mb|mib)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val SEPARATORS = Regex("""[._\-\[\]()|/,:]+""")

    fun parse(stream: StreamSource): StreamMetadata {
        val raw = buildString {
            stream.behaviorHints?.filename?.let { append(it).append(' ') }
            append(stream.source).append(' ')
            stream.description?.let { append(it).append(' ') }
            append(stream.quality).append(' ')
            append(stream.addonName)
        }.lowercase()
        val text = raw.replace(SEPARATORS, " ")

        val resolvedLabel = StreamQualityParser.parseResolutionFromCandidates(
            stream.behaviorHints?.filename,
            stream.source,
            stream.description,
            stream.quality
        )
        val resolution = when (resolvedLabel) {
            "4K" -> SmartResolution.UHD4K
            "1440p" -> SmartResolution.QHD1440
            "1080p" -> SmartResolution.FHD1080
            "720p" -> SmartResolution.HD720
            "480p", "360p" -> SmartResolution.SD
            else -> null
        }

        val hdr = when {
            HDR_DV.containsMatchIn(text) -> SmartHdrFormat.DOLBY_VISION
            HDR_10_PLUS.containsMatchIn(text) -> SmartHdrFormat.HDR10_PLUS
            HDR_10.containsMatchIn(text) -> SmartHdrFormat.HDR10
            else -> null
        }

        val codec = when {
            CODEC_AV1.containsMatchIn(text) -> SmartCodec.AV1
            CODEC_HEVC.containsMatchIn(text) -> SmartCodec.HEVC
            CODEC_H264.containsMatchIn(text) -> SmartCodec.H264
            CODEC_OTHER.containsMatchIn(text) -> SmartCodec.OTHER
            else -> null
        }

        val audio = buildSet {
            if (AUDIO_ATMOS.containsMatchIn(text)) add(SmartAudioTag.ATMOS)
            if (AUDIO_DDP.containsMatchIn(text)) add(SmartAudioTag.DD_PLUS)
            if (AUDIO_DTS_THD.containsMatchIn(text)) add(SmartAudioTag.DTS_TRUEHD)
            if (AUDIO_STEREO.containsMatchIn(text)) add(SmartAudioTag.STEREO)
        }

        val releaseSource = when {
            SRC_REMUX.containsMatchIn(text) -> SmartReleaseSource.REMUX
            SRC_BLURAY.containsMatchIn(text) -> SmartReleaseSource.BLURAY
            SRC_WEBDL.containsMatchIn(text) -> SmartReleaseSource.WEBDL
            SRC_WEBRIP.containsMatchIn(text) -> SmartReleaseSource.WEBRIP
            SRC_HDTV.containsMatchIn(text) -> SmartReleaseSource.HDTV
            else -> null
        }

        val isLowQuality = LOW_QUALITY.containsMatchIn(text) &&
            !SRC_WEBDL.containsMatchIn(text) &&
            !SRC_BLURAY.containsMatchIn(text)

        val url = stream.url?.trim().orEmpty()
        val isMagnet = url.startsWith("magnet:", ignoreCase = true)
        val notWebReady = stream.behaviorHints?.notWebReady == true

        val instant = when {
            isMagnet || notWebReady || UNCACHED_MARKER.containsMatchIn(raw) -> SmartInstant.NO
            stream.behaviorHints?.cached == true || INSTANT_MARKER.containsMatchIn(raw) -> SmartInstant.YES
            url.startsWith("http", ignoreCase = true) -> SmartInstant.YES
            else -> SmartInstant.UNKNOWN
        }

        val langMatches = LANG_TOKEN_PATTERNS.count { it.containsMatchIn(text) }
        val isMultiLang = MULTI_LANG.containsMatchIn(text) || langMatches >= 2 || raw.contains("🇮🇳") && raw.contains("🇬🇧")
        val isEnglish = ENGLISH.containsMatchIn(text) || raw.contains("🇬🇧") || raw.contains("🇺🇸")

        val sizeBytes = stream.sizeBytes?.takeIf { it > 0L } ?: parseSizeBytes(stream.size).takeIf { it > 0L }
            ?: parseSizeBytes(raw).takeIf { it > 0L }

        return StreamMetadata(
            resolution = resolution,
            hdr = hdr,
            codec = codec,
            audio = audio,
            releaseSource = releaseSource,
            sizeBytes = sizeBytes,
            instant = instant,
            isLowQuality = isLowQuality,
            isMultiLang = isMultiLang,
            isEnglish = isEnglish,
            isMagnet = isMagnet,
            notWebReady = notWebReady
        )
    }

    fun parseSizeBytes(raw: String): Long {
        if (raw.isBlank()) return 0L
        val match = SIZE_REGEX.find(raw) ?: return 0L
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0L
        val mult = when (match.groupValues[2].lowercase()) {
            "tb" -> 1_000_000_000_000.0
            "gb", "gib" -> 1_000_000_000.0
            else -> 1_000_000.0
        }
        return (value * mult).toLong().coerceAtLeast(0L)
    }
}
