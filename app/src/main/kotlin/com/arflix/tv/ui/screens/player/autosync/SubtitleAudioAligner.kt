package com.arflix.tv.ui.screens.player.autosync

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Aligns external subtitle cues against either:
 * - An embedded subtitle timeline (`SyncSource.EMBEDDED`, `detectorBiasMs = 0.0`)
 * - A Silero VAD speech probability timeline (`SyncSource.AUDIO_VAD`, `detectorBiasMs = 200.0`)
 *
 * Uses FFT cross-correlation to compute masked Pearson correlation across lags and
 * tests common release frame-rate ratios to correct both constant delay and FPS drift.
 */
internal object SubtitleAudioAligner {
    val CANDIDATE_SCALES = doubleArrayOf(
        1.0,
        24_000.0 / 23_976.0,
        23_976.0 / 24_000.0,
        25.0 / 23_976.0,
        23_976.0 / 25.0,
        25.0 / 24.0,
        24.0 / 25.0
    )

    const val VAD_DETECTOR_BIAS_MS = 200.0
    private const val FRAME_MS = SileroVadEngine.FRAME_MS
    private const val PROMINENCE_EXCLUSION_MS = 2_500L
    private const val EDGE_MARGIN_MS = 1_000L
    private const val SCALE_PREFERENCE_MARGIN = 0.015

    /** Aligns [targetCues] directly against an embedded reference track (fast, zero audio decode). */
    fun alignToEmbedded(
        targetCues: List<SyncCue>,
        referenceCues: List<SyncCue>,
        maxShiftMs: Long = 30_000L,
        scales: DoubleArray = CANDIDATE_SCALES
    ): SyncAlignment? {
        if (targetCues.size < 12 || referenceCues.size < 12) return null
        val refStart = referenceCues.first().startMs
        val refEnd = referenceCues.last().endMs
        val spanMs = refEnd - refStart
        if (spanMs < 30_000L) return null

        // Limit grid size on very long movies by clamping to first 2.5h (plenty for offset + drift)
        val maxEndMs = (refStart + 150 * 60_000L).coerceAtMost(refEnd)
        val fromFrame = (refStart / FRAME_MS).toInt()
        val frameCount = (((maxEndMs - refStart) / FRAME_MS).toInt() + 1).coerceAtLeast(1)
        val refMask = SubtitleSpeechParser.rasterize(referenceCues, fromFrame, frameCount, scale = 1.0)

        val candidate = alignAgainstGrid(
            targetCues = targetCues,
            probabilities = refMask,
            fromFrame = fromFrame,
            maxShiftMs = maxShiftMs,
            scales = scales,
            detectorBiasMs = 0.0,
            source = SyncSource.EMBEDDED
        ) ?: return null

        val minPeak = if (candidate.isDriftCorrected) 0.42 else 0.35
        val minProminence = 0.08
        return candidate.takeIf { it.peak >= minPeak && it.prominence >= minProminence }
    }

    /** Aligns [targetCues] against a continuous VAD speech probability grid (`NaN` = unknown gap). */
    fun alignToSpeech(
        targetCues: List<SyncCue>,
        probabilities: FloatArray,
        fromFrame: Int,
        maxShiftMs: Long = 20_000L,
        scales: DoubleArray = CANDIDATE_SCALES
    ): SyncAlignment? {
        if (targetCues.size < 8 || probabilities.isEmpty()) return null
        var known = 0
        var speech = 0
        for (p in probabilities) {
            if (!p.isNaN()) {
                known++
                if (p >= 0.5f) speech++
            }
        }
        val knownSeconds = known * FRAME_MS / 1000.0
        val speechSeconds = speech * FRAME_MS / 1000.0
        if (knownSeconds < 25.0 || speechSeconds < 6.0) return null

        val candidate = alignAgainstGrid(
            targetCues = targetCues,
            probabilities = probabilities,
            fromFrame = fromFrame,
            maxShiftMs = maxShiftMs,
            scales = scales,
            detectorBiasMs = VAD_DETECTOR_BIAS_MS,
            source = SyncSource.AUDIO_VAD
        ) ?: return null

        val minPeak = if (knownSeconds >= 90.0) 0.24 else 0.30
        val minProminence = if (knownSeconds >= 90.0) 0.05 else 0.07
        return candidate.takeIf { it.peak >= minPeak && it.prominence >= minProminence }
    }

    private fun alignAgainstGrid(
        targetCues: List<SyncCue>,
        probabilities: FloatArray,
        fromFrame: Int,
        maxShiftMs: Long,
        scales: DoubleArray,
        detectorBiasMs: Double,
        source: SyncSource
    ): SyncAlignment? {
        val n = probabilities.size
        val maxLagFrames = ((maxShiftMs / FRAME_MS).toInt()).coerceIn(1, n / 2)
        if (maxLagFrames <= 0) return null

        // Build mean-centered reference vector and mask
        var sumR = 0.0
        var knownCount = 0
        for (i in 0 until n) {
            val v = probabilities[i]
            if (!v.isNaN()) {
                sumR += v
                knownCount++
            }
        }
        if (knownCount < 200) return null
        val meanR = sumR / knownCount
        var sumR2 = 0.0
        for (i in 0 until n) {
            val v = probabilities[i]
            if (!v.isNaN()) {
                val d = v - meanR
                sumR2 += d * d
            }
        }
        val normR = sqrt(sumR2)
        if (normR < 1e-6) return null

        // Pad to power of 2 covering linear convolution over [-maxLagFrames, +maxLagFrames]
        val fftSize = nextPow2(n + 2 * maxLagFrames + 1)
        if (fftSize > (1 shl 20)) return null // > ~9h safety cap

        val fft = Radix2Fft(fftSize)
        val rRe = DoubleArray(fftSize)
        val rIm = DoubleArray(fftSize)
        val mRe = DoubleArray(fftSize)
        val mIm = DoubleArray(fftSize)
        for (i in 0 until n) {
            val v = probabilities[i]
            if (!v.isNaN()) {
                rRe[i] = v - meanR
                mRe[i] = 1.0
            }
        }
        fft.forward(rRe, rIm)
        fft.forward(mRe, mIm)

        // Reuse work buffers across scales
        val sRe = DoubleArray(fftSize)
        val sIm = DoubleArray(fftSize)
        val cRe = DoubleArray(fftSize)
        val cIm = DoubleArray(fftSize)
        val qRe = DoubleArray(fftSize)
        val qIm = DoubleArray(fftSize)

        var best: SyncAlignment? = null
        val analysedSeconds = knownCount * FRAME_MS / 1000.0
        val exclFrames = (PROMINENCE_EXCLUSION_MS / FRAME_MS).toInt()
        val edgeFrames = (EDGE_MARGIN_MS / FRAME_MS).toInt()

        for (scale in scales) {
            sRe.fill(0.0); sIm.fill(0.0)
            // Shift subtitle window by [-maxLagFrames, +maxLagFrames]
            val subFrom = fromFrame - maxLagFrames
            val subLen = n + 2 * maxLagFrames
            val subMask = SubtitleSpeechParser.rasterize(targetCues, subFrom, subLen, scale = scale)
            var activeSub = 0
            for (v in subMask) if (v > 0f) activeSub++
            if (activeSub < 25) continue

            // Put reversed subtitle signal into sRe for correlation: corr[k] = sum_i r[i] * sub[i - lag]
            for (j in 0 until subLen.coerceAtMost(fftSize)) {
                sRe[j] = subMask[j].toDouble()
            }
            fft.forward(sRe, sIm)

            // Cross-correlation of centered reference (r) with subtitle (s): conj(R) * S
            for (k in 0 until fftSize) {
                val rr = rRe[k]; val ri = -rIm[k]
                val sr = sRe[k]; val si = sIm[k]
                cRe[k] = rr * sr - ri * si
                cIm[k] = rr * si + ri * sr
            }
            fft.inverse(cRe, cIm)

            // Local active subtitle count under known mask: conj(M) * S
            for (k in 0 until fftSize) {
                val mr = mRe[k]; val mi = -mIm[k]
                val sr = sRe[k]; val si = sIm[k]
                qRe[k] = mr * sr - mi * si
                qIm[k] = mr * si + mi * sr
            }
            fft.inverse(qRe, qIm)

            // Scan lags: index in cross-corr for shift = lagFrames (media = sub + lagFrames)
            // Because subMask[0] aligns with (fromFrame - maxLagFrames):
            //   subMask[i + maxLagFrames - lag] == sub at frame (fromFrame + i - lag)
            // So lag in [-maxLagFrames, +maxLagFrames] maps to offset = maxLagFrames - lag in [0, 2*maxLagFrames]
            var peakCorr = Double.NEGATIVE_INFINITY
            var peakLag = 0
            val corrs = DoubleArray(2 * maxLagFrames + 1)
            for (lag in -maxLagFrames..maxLagFrames) {
                val offset = maxLagFrames - lag
                val dotRS = cRe[offset]
                val subOnesInMask = qRe[offset].coerceIn(0.0, knownCount.toDouble())
                val denom = normR * sqrt(subOnesInMask * (1.0 - subOnesInMask / knownCount).coerceAtLeast(1e-9))
                val corr = if (denom > 1e-6) dotRS / denom else 0.0
                corrs[lag + maxLagFrames] = corr
                if (corr > peakCorr) {
                    peakCorr = corr
                    peakLag = lag
                }
            }

            if (peakCorr <= 0.0 || !peakCorr.isFinite()) continue
            // Reject peaks pinned to the boundary of our search range
            if (abs(peakLag) >= maxLagFrames - edgeFrames) continue

            var secondPeak = Double.NEGATIVE_INFINITY
            for (lag in -maxLagFrames..maxLagFrames) {
                if (abs(lag - peakLag) <= exclFrames) continue
                val c = corrs[lag + maxLagFrames]
                if (c > secondPeak) secondPeak = c
            }
            val prominence = if (secondPeak.isFinite()) peakCorr - secondPeak else peakCorr

            val rawShiftMs = peakLag * FRAME_MS.toDouble()
            val adjustedShiftMs = (rawShiftMs - detectorBiasMs).roundToLong().toDouble()

            val candidate = SyncAlignment(
                scale = scale,
                shiftMs = adjustedShiftMs,
                peak = peakCorr,
                prominence = prominence,
                analysedSeconds = analysedSeconds,
                source = source
            )
            val prev = best
            if (prev == null) {
                best = candidate
            } else {
                // Prefer scale = 1.0 unless a drifted scale clearly beats it
                val margin = if (abs(prev.scale - 1.0) < 1e-6 && abs(scale - 1.0) > 1e-6) {
                    SCALE_PREFERENCE_MARGIN
                } else {
                    0.0
                }
                if (candidate.peak > prev.peak + margin) {
                    best = candidate
                }
            }
        }

        return best
    }

    private fun nextPow2(x: Int): Int {
        var v = 1
        while (v < x) v = v shl 1
        return v
    }
}
