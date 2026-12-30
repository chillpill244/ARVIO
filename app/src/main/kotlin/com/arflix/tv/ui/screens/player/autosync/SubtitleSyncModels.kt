package com.arflix.tv.ui.screens.player.autosync

import kotlin.math.abs
import kotlin.math.roundToLong

internal data class SyncCue(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

internal enum class SyncSource {
    EMBEDDED,
    AUDIO_VAD
}

/**
 * Alignment mapping from subtitle timeline to media timeline:
 * `mediaMs = subtitleMs * scale + shiftMs`
 */
internal data class SyncAlignment(
    val scale: Double,
    val shiftMs: Double,
    val peak: Double,
    val prominence: Double,
    val analysedSeconds: Double,
    val source: SyncSource
) {
    val isDriftCorrected: Boolean get() = abs(scale - 1.0) > 1e-4

    /**
     * Offset in microseconds for [SubtitleOffsetRenderer]:
     * renderer passes `adjustedUs = positionUs - totalOffsetUs` to ExoPlayer's TextRenderer.
     * We want subtitle cue at `subMs` to appear at `mediaMs = subMs * scale + shiftMs`,
     * so `subMs = (mediaMs - shiftMs) / scale`, giving `offsetMs = mediaMs - subMs`.
     */
    fun offsetUsAt(positionUs: Long): Long {
        if (!scale.isFinite() || scale <= 0.0) return 0L
        val mediaMs = positionUs / 1_000.0
        val offsetMs = if (abs(scale - 1.0) < 1e-6) {
            shiftMs
        } else {
            mediaMs - (mediaMs - shiftMs) / scale
        }
        return (offsetMs * 1_000.0).roundToLong().coerceIn(-MAX_OFFSET_US, MAX_OFFSET_US)
    }

    fun offsetMsAt(positionUs: Long): Long = offsetUsAt(positionUs) / 1_000L

    companion object {
        const val MAX_OFFSET_US = 60_000_000L // ±60s safety bound
    }
}

sealed interface AutoSyncStatus {
    data object Idle : AutoSyncStatus
    data class Analyzing(val stage: String) : AutoSyncStatus
    data class Synced(
        val offsetMs: Long,
        val rateRatio: Double,
        val viaEmbedded: Boolean
    ) : AutoSyncStatus
    data class Unavailable(val reason: String) : AutoSyncStatus
    data class Failed(val reason: String) : AutoSyncStatus
}
