package com.arflix.tv.util.smartstream

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.Display

enum class SmartHdrFormat(val rank: Int, val label: String) {
    HDR10(1, "HDR10"),
    HDR10_PLUS(2, "HDR10+"),
    DOLBY_VISION(3, "Dolby Vision")
}

enum class SmartMemoryTier { LOW, LIMITED, AMPLE }

/**
 * Snapshot of the device's real video playback capabilities and current network type.
 */
data class DeviceStreamProfile(
    val longSidePx: Int,
    val shortSidePx: Int,
    val hdrFormats: Set<SmartHdrFormat>,
    val hevcHardware: Boolean,
    val av1Hardware: Boolean,
    val dolbyVisionHardware: Boolean,
    val decodes4kMain10: Boolean,
    val memoryMb: Int,
    val isMobileDevice: Boolean,
    val onCellularOrMetered: Boolean,
    val externalDisplay: Boolean = false
) {
    val memoryTier: SmartMemoryTier
        get() = when {
            memoryMb < LOW_MEMORY_MB -> SmartMemoryTier.LOW
            memoryMb < AMPLE_MEMORY_MB -> SmartMemoryTier.LIMITED
            else -> SmartMemoryTier.AMPLE
        }

    val displayLines: Int
        get() = if (externalDisplay) {
            2160
        } else {
            minOf(shortSidePx, longSidePx * 9 / 16).coerceAtLeast(480)
        }

    /**
     * Maximum vertical resolution the device should prefer automatically.
     * - Devices without 4K decoding stay at 1080p.
     * - Mobile devices on cellular/metered data stay at 1080p to buffer less.
     * - 4K TVs (even with 2–3 GB RAM like Fire TV Stick 4K / Google TV / OLED TVs)
     *   still prefer 4K DV/HDR10; heavy remuxes are separately deprioritized in the scorer.
     */
    val maxComfortableLines: Int
        get() = when {
            !decodes4kMain10 -> 1080
            isMobileDevice && onCellularOrMetered -> 1080
            else -> 2160
        }

    val supportsDolbyVision: Boolean
        get() = dolbyVisionHardware && SmartHdrFormat.DOLBY_VISION in hdrFormats

    val supportsHdr: Boolean
        get() = hdrFormats.isNotEmpty()

    companion object {
        const val LOW_MEMORY_MB = 3000
        const val AMPLE_MEMORY_MB = 5500

        /** Safe fallback used in tests or when system services are unavailable. */
        fun fallback1080p(onCellularOrMetered: Boolean = false) = DeviceStreamProfile(
            longSidePx = 1920,
            shortSidePx = 1080,
            hdrFormats = emptySet(),
            hevcHardware = true,
            av1Hardware = false,
            dolbyVisionHardware = false,
            decodes4kMain10 = false,
            memoryMb = 2048,
            isMobileDevice = false,
            onCellularOrMetered = onCellularOrMetered
        )
    }
}

/**
 * Probes display resolution, HDR formats, hardware video decoders, RAM tier,
 * and current network (Wi-Fi/Ethernet vs. cellular/metered).
 * Static hardware info is cached; network type is read fresh on every call.
 */
object DeviceCapabilityProfiler {
    private const val MIME_HEVC = "video/hevc"
    private const val MIME_AV1 = "video/av01"
    private const val MIME_DV = "video/dolby-vision"

    private data class StaticCaps(
        val longSidePx: Int,
        val shortSidePx: Int,
        val hdrFormats: Set<SmartHdrFormat>,
        val hevcHardware: Boolean,
        val av1Hardware: Boolean,
        val dolbyVisionHardware: Boolean,
        val decodes4kMain10: Boolean,
        val memoryMb: Int,
        val isMobileDevice: Boolean,
        val externalDisplay: Boolean
    )

    @Volatile
    private var cachedStatic: StaticCaps? = null

    fun profile(context: Context): DeviceStreamProfile {
        val appCtx = context.applicationContext
        val caps = cachedStatic ?: synchronized(this) {
            cachedStatic ?: readStaticCaps(appCtx).also { cachedStatic = it }
        }
        val cellularOrMetered = isCellularOrMetered(appCtx)
        return DeviceStreamProfile(
            longSidePx = caps.longSidePx,
            shortSidePx = caps.shortSidePx,
            hdrFormats = caps.hdrFormats,
            hevcHardware = caps.hevcHardware,
            av1Hardware = caps.av1Hardware,
            dolbyVisionHardware = caps.dolbyVisionHardware,
            decodes4kMain10 = caps.decodes4kMain10,
            memoryMb = caps.memoryMb,
            isMobileDevice = caps.isMobileDevice,
            onCellularOrMetered = cellularOrMetered,
            externalDisplay = caps.externalDisplay
        )
    }

    private fun readStaticCaps(context: Context): StaticCaps {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display?.mode
        val metrics = context.resources.displayMetrics
        // Android TV often renders the UI framebuffer at 1080p even on a 4K OLED panel.
        // Inspect all supported display modes so we capture the true physical panel resolution.
        val allModes = runCatching { display?.supportedModes.orEmpty() }.getOrDefault(emptyArray())
        val bestMode = allModes.maxByOrNull { it.physicalWidth.toLong() * it.physicalHeight.toLong() } ?: mode
        val width = bestMode?.physicalWidth ?: mode?.physicalWidth ?: metrics.widthPixels
        val height = bestMode?.physicalHeight ?: mode?.physicalHeight ?: metrics.heightPixels
        val externalDisplay = (dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.size ?: 0) > 0

        val hwDecoders = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                !info.isEncoder && info.isHardwareVideoDecoder()
            }
        }.getOrDefault(emptyList())

        val hevcDecoders = hwDecoders.filter { it.supportsMime(MIME_HEVC) }
        val av1Decoders = hwDecoders.filter { it.supportsMime(MIME_AV1) }
        val hasDvDecoder = hwDecoders.any { it.supportsMime(MIME_DV) }

        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        val isTv = uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature("android.software.leanback")
        val panelSupports4k = maxOf(width, height) >= 3800 && minOf(width, height) >= 2100

        val decodes4k = hevcDecoders.any { it.supports4kMain10(MIME_HEVC, CodecProfileLevel.HEVCProfileMain10) } ||
            av1Decoders.any { it.supports4kMain10(MIME_AV1, CodecProfileLevel.AV1ProfileMain10) } ||
            (isTv && panelSupports4k && (hevcDecoders.isNotEmpty() || hasDvDecoder))

        val hdrFormats = readDisplayHdrFormats(display, hasDvDecoder)
        val memoryMb = readTotalMemoryMb(context)

        val caps = StaticCaps(
            longSidePx = maxOf(width, height),
            shortSidePx = minOf(width, height),
            hdrFormats = hdrFormats,
            hevcHardware = hevcDecoders.isNotEmpty(),
            av1Hardware = av1Decoders.isNotEmpty(),
            dolbyVisionHardware = hasDvDecoder,
            decodes4kMain10 = decodes4k,
            memoryMb = memoryMb,
            isMobileDevice = !isTv,
            externalDisplay = externalDisplay || (isTv && panelSupports4k)
        )
        android.util.Log.i(
            "SmartStream",
            "DeviceCaps tv=$isTv res=${caps.longSidePx}x${caps.shortSidePx} panel4k=$panelSupports4k " +
                "dec4k=$decodes4k dv=$hasDvDecoder hevc=${caps.hevcHardware} av1=${caps.av1Hardware} " +
                "hdr=${caps.hdrFormats} ram=${memoryMb}MB"
        )
        return caps
    }

    @Suppress("DEPRECATION")
    private fun readDisplayHdrFormats(display: Display?, hasDvDecoder: Boolean): Set<SmartHdrFormat> {
        val types = runCatching { display?.hdrCapabilities?.supportedHdrTypes }.getOrNull() ?: return emptySet()
        return buildSet {
            types.forEach { t ->
                when (t) {
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> add(SmartHdrFormat.HDR10)
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> add(SmartHdrFormat.HDR10_PLUS)
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> if (hasDvDecoder) add(SmartHdrFormat.DOLBY_VISION)
                }
            }
        }
    }

    private fun readTotalMemoryMb(context: Context): Int = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching 4096
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        (info.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(512)
    }.getOrDefault(4096)

    private fun isCellularOrMetered(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        val onWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !onWifiOrEthernet) {
            true
        } else {
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && !onWifiOrEthernet
        }
    }.getOrDefault(false)

    private fun MediaCodecInfo.isHardwareVideoDecoder(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isHardwareAccelerated
        } else {
            val lower = name.lowercase()
            !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.") && !lower.contains(".sw.")
        }

    private fun MediaCodecInfo.supportsMime(mime: String): Boolean =
        supportedTypes.any { it.equals(mime, ignoreCase = true) }

    private fun MediaCodecInfo.supports4kMain10(mime: String, main10Profile: Int): Boolean = runCatching {
        val type = supportedTypes.first { it.equals(mime, ignoreCase = true) }
        val caps = getCapabilitiesForType(type)
        val video = caps.videoCapabilities ?: return@runCatching false
        val sizeOk = video.isSizeSupported(3840, 2160) || video.isSizeSupported(3840, 1600)
        val rateOk = video.areSizeAndRateSupported(3840, 2160, 23.976) ||
            video.areSizeAndRateSupported(3840, 1600, 23.976)
        val main10 = caps.profileLevels.any { it.profile == main10Profile }
        sizeOk && rateOk && main10
    }.getOrDefault(false)
}
