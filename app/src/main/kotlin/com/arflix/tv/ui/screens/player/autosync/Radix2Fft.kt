package com.arflix.tv.ui.screens.player.autosync

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Iterative in-place radix-2 Cooley-Tukey FFT for power-of-two lengths.
 * Used for both Silero VAD STFT (256-pt) and FFT cross-correlation alignment.
 */
internal class Radix2Fft(val size: Int) {
    private val bitReversed = IntArray(size)
    private val cosTable = DoubleArray(size / 2)
    private val sinTable = DoubleArray(size / 2)

    init {
        require(size > 0 && (size and (size - 1)) == 0) { "FFT size must be a power of 2: $size" }
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) {
            var x = i
            var rev = 0
            for (b in 0 until bits) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            bitReversed[i] = rev
        }
        val step = -2.0 * PI / size
        for (k in 0 until size / 2) {
            val angle = step * k
            cosTable[k] = cos(angle)
            sinTable[k] = sin(angle)
        }
    }

    fun forward(re: DoubleArray, im: DoubleArray) {
        transform(re, im, inverse = false)
    }

    fun inverse(re: DoubleArray, im: DoubleArray) {
        transform(re, im, inverse = true)
        val inv = 1.0 / size
        for (i in 0 until size) {
            re[i] *= inv
            im[i] *= inv
        }
    }

    private fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until size) {
            val j = bitReversed[i]
            if (j > i) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }

        val sinSign = if (inverse) -1.0 else 1.0
        var len = 2
        while (len <= size) {
            val half = len ushr 1
            val tableStride = size / len
            var start = 0
            while (start < size) {
                var k = 0
                for (offset in 0 until half) {
                    val wr = cosTable[k]
                    val wi = sinTable[k] * sinSign
                    val idxA = start + offset
                    val idxB = idxA + half
                    val br = re[idxB]
                    val bi = im[idxB]
                    val tr = wr * br - wi * bi
                    val ti = wr * bi + wi * br
                    re[idxB] = re[idxA] - tr
                    im[idxB] = im[idxA] - ti
                    re[idxA] += tr
                    im[idxA] += ti
                    k += tableStride
                }
                start += len
            }
            len = len shl 1
        }
    }
}
