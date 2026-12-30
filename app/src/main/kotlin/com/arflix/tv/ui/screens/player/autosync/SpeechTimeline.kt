package com.arflix.tv.ui.screens.player.autosync

import kotlin.math.max
import kotlin.math.min

/**
 * Thread-safe store of 32 ms speech probabilities indexed by absolute media frame number.
 * Gaps where no audio has been analysed yet are represented as [Float.NaN].
 */
internal class SpeechTimeline(
    private val maxSpanFrames: Int = DEFAULT_MAX_SPAN_FRAMES
) {
    private val lock = Any()
    private val frames = HashMap<Int, Float>()
    private var minFrame = Int.MAX_VALUE
    private var maxFrame = Int.MIN_VALUE

    data class Snapshot(val fromFrame: Int, val probabilities: FloatArray, val knownCount: Int)

    fun clear() {
        synchronized(lock) {
            frames.clear()
            minFrame = Int.MAX_VALUE
            maxFrame = Int.MIN_VALUE
        }
    }

    fun record(frameIndex: Int, probability: Float) {
        if (frameIndex < 0 || !probability.isFinite()) return
        synchronized(lock) {
            if (frames.size >= maxSpanFrames && !frames.containsKey(frameIndex)) return
            frames[frameIndex] = probability.coerceIn(0f, 1f)
            minFrame = min(minFrame, frameIndex)
            maxFrame = max(maxFrame, frameIndex)
        }
    }

    fun knownFrameCount(): Int = synchronized(lock) { frames.size }

    fun snapshot(): Snapshot? {
        synchronized(lock) {
            if (frames.isEmpty() || minFrame > maxFrame) return null
            val span = (maxFrame - minFrame + 1).coerceAtMost(maxSpanFrames)
            val arr = FloatArray(span) { Float.NaN }
            var known = 0
            for ((idx, prob) in frames) {
                val off = idx - minFrame
                if (off in 0 until span) {
                    arr[off] = prob
                    known++
                }
            }
            return Snapshot(fromFrame = minFrame, probabilities = arr, knownCount = known)
        }
    }

    companion object {
        // ~32 minutes of 32 ms frames max in memory (~60k entries)
        private const val DEFAULT_MAX_SPAN_FRAMES = 60_000
    }
}
