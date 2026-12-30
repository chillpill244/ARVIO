package com.arflix.tv.ui.screens.player.autosync

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin inference for Silero VAD v5 (16 kHz branch, MIT-licensed weights).
 * Consumes 512 mono float samples (32 ms) per call and emits speech probability [0, 1].
 */
internal class SileroVadEngine(private val weights: Weights) {
    private val contextBuf = FloatArray(CONTEXT_LEN)
    private val paddedBuf = FloatArray(PADDED_LEN)
    private val stftMag = FloatArray(STFT_BINS * STFT_FRAMES)
    private val enc0 = FloatArray(128 * 4)
    private val enc1 = FloatArray(64 * 2)
    private val enc2 = FloatArray(64)
    private val enc3 = FloatArray(128)
    private val lstmState = FloatArray(LSTM_INPUT + LSTM_HIDDEN)
    private val lstmGates = FloatArray(4 * LSTM_HIDDEN)
    private val lstmCell = FloatArray(LSTM_HIDDEN)
    private val im2col = FloatArray(STFT_BINS * 3)
    private val fft = Radix2Fft(STFT_SIZE)
    private val fftRe = DoubleArray(STFT_SIZE)
    private val fftIm = DoubleArray(STFT_SIZE)

    fun reset() {
        contextBuf.fill(0f)
        lstmState.fill(0f)
        lstmCell.fill(0f)
    }

    /** Processes exactly [CHUNK_SAMPLES] mono PCM samples at 16 kHz starting at [offset]. */
    fun processChunk(samples: FloatArray, offset: Int = 0): Float {
        contextBuf.copyInto(paddedBuf, destinationOffset = 0)
        samples.copyInto(
            destination = paddedBuf,
            destinationOffset = CONTEXT_LEN,
            startIndex = offset,
            endIndex = offset + CHUNK_SAMPLES
        )
        val bodyEnd = CONTEXT_LEN + CHUNK_SAMPLES
        for (i in 0 until REFLECT_PAD) {
            paddedBuf[bodyEnd + i] = paddedBuf[bodyEnd - 2 - i]
        }
        samples.copyInto(
            destination = contextBuf,
            destinationOffset = 0,
            startIndex = offset + CHUNK_SAMPLES - CONTEXT_LEN,
            endIndex = offset + CHUNK_SAMPLES
        )

        computeMagnitudeSpectrogram()
        runConv1dRelu(stftMag, STFT_BINS, STFT_FRAMES, weights.enc0W, weights.enc0B, 128, 1, enc0)
        runConv1dRelu(enc0, 128, 4, weights.enc1W, weights.enc1B, 64, 2, enc1)
        runConv1dRelu(enc1, 64, 2, weights.enc2W, weights.enc2B, 64, 2, enc2)
        runConv1dRelu(enc2, 64, 1, weights.enc3W, weights.enc3B, 128, 1, enc3)
        return stepLstmAndProject()
    }

    private fun computeMagnitudeSpectrogram() {
        for (frame in 0 until STFT_FRAMES) {
            val base = frame * STFT_HOP
            for (i in 0 until STFT_SIZE) {
                fftRe[i] = (paddedBuf[base + i] * HANN_WINDOW[i]).toDouble()
                fftIm[i] = 0.0
            }
            fft.forward(fftRe, fftIm)
            for (bin in 0 until STFT_BINS) {
                val re = fftRe[bin]
                val im = fftIm[bin]
                stftMag[bin * STFT_FRAMES + frame] = sqrt(re * re + im * im).toFloat()
            }
        }
    }

    private fun runConv1dRelu(
        input: FloatArray,
        inChannels: Int,
        inLen: Int,
        weight: FloatArray,
        bias: FloatArray,
        outChannels: Int,
        stride: Int,
        output: FloatArray
    ) {
        val outLen = (inLen - 1) / stride + 1
        val dotLen = inChannels * 3
        for (t in 0 until outLen) {
            val center = t * stride
            var colIdx = 0
            var chBase = 0
            for (c in 0 until inChannels) {
                im2col[colIdx++] = if (center > 0) input[chBase + center - 1] else 0f
                im2col[colIdx++] = input[chBase + center]
                im2col[colIdx++] = if (center + 1 < inLen) input[chBase + center + 1] else 0f
                chBase += inLen
            }
            for (o in 0 until outChannels) {
                val v = bias[o] + dot4(weight, o * dotLen, im2col, dotLen)
                output[o * outLen + t] = if (v > 0f) v else 0f
            }
        }
    }

    private fun stepLstmAndProject(): Float {
        enc3.copyInto(lstmState, destinationOffset = 0, startIndex = 0, endIndex = LSTM_INPUT)
        val w = weights.lstmW
        val b = weights.lstmB
        val rowLen = LSTM_INPUT + LSTM_HIDDEN
        for (g in 0 until 4 * LSTM_HIDDEN) {
            lstmGates[g] = b[g] + dot4(w, g * rowLen, lstmState, rowLen)
        }
        var logit = weights.decB
        val decW = weights.decW
        for (j in 0 until LSTM_HIDDEN) {
            val iGate = sigmoid(lstmGates[j])
            val fGate = sigmoid(lstmGates[LSTM_HIDDEN + j])
            val gGate = tanh(lstmGates[2 * LSTM_HIDDEN + j].toDouble()).toFloat()
            val oGate = sigmoid(lstmGates[3 * LSTM_HIDDEN + j])
            val nextC = fGate * lstmCell[j] + iGate * gGate
            lstmCell[j] = nextC
            val h = oGate * tanh(nextC.toDouble()).toFloat()
            lstmState[LSTM_INPUT + j] = h
            if (h > 0f) logit += decW[j] * h
        }
        return sigmoid(logit)
    }

    class Weights(
        val enc0W: FloatArray,
        val enc0B: FloatArray,
        val enc1W: FloatArray,
        val enc1B: FloatArray,
        val enc2W: FloatArray,
        val enc2B: FloatArray,
        val enc3W: FloatArray,
        val enc3B: FloatArray,
        val lstmW: FloatArray,
        val lstmB: FloatArray,
        val decW: FloatArray,
        val decB: Float
    ) {
        companion object {
            private const val ASSET_FILE = "silero_vad_v5_16k.bin"
            private val MAGIC = "NSVAD16\u0000".encodeToByteArray()

            @Volatile
            private var cached: Weights? = null

            fun loadFromAssets(context: Context): Weights? {
                cached?.let { return it }
                return synchronized(this) {
                    cached ?: runCatching {
                        val bytes = context.applicationContext.assets.open(ASSET_FILE).use { it.readBytes() }
                        parse(bytes)
                    }.getOrNull()?.also { cached = it }
                }
            }

            fun parse(bytes: ByteArray): Weights {
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(MAGIC.size)
                buf.get(magic)
                require(magic.contentEquals(MAGIC)) { "Invalid Silero VAD header" }
                val count = buf.int
                require(count == 14) { "Unexpected tensor count: $count" }
                val tensors = Array(count) {
                    val len = buf.int
                    FloatArray(len) { float16ToFloat32(buf.short) }
                }
                val ih = tensors[8]
                val hh = tensors[9]
                require(ih.size == 512 * 128 && hh.size == 512 * 128) { "Unexpected LSTM weights" }
                val lstmW = FloatArray(512 * 256)
                for (r in 0 until 512) {
                    ih.copyInto(lstmW, r * 256, r * 128, r * 128 + 128)
                    hh.copyInto(lstmW, r * 256 + 128, r * 128, r * 128 + 128)
                }
                val lstmB = FloatArray(512) { tensors[10][it] + tensors[11][it] }
                return Weights(
                    enc0W = tensors[0].assertLen(128 * 129 * 3),
                    enc0B = tensors[1].assertLen(128),
                    enc1W = tensors[2].assertLen(64 * 128 * 3),
                    enc1B = tensors[3].assertLen(64),
                    enc2W = tensors[4].assertLen(64 * 64 * 3),
                    enc2B = tensors[5].assertLen(64),
                    enc3W = tensors[6].assertLen(128 * 64 * 3),
                    enc3B = tensors[7].assertLen(128),
                    lstmW = lstmW,
                    lstmB = lstmB,
                    decW = tensors[12].assertLen(128),
                    decB = tensors[13].assertLen(1)[0]
                )
            }

            private fun FloatArray.assertLen(expected: Int): FloatArray {
                require(size == expected) { "Tensor size $size != $expected" }
                return this
            }

            private fun float16ToFloat32(bits: Short): Float {
                val h = bits.toInt() and 0xFFFF
                val sign = (h and 0x8000) shl 16
                val exp = (h ushr 10) and 0x1F
                val mant = h and 0x03FF
                val outBits = when (exp) {
                    0 -> {
                        if (mant == 0) {
                            sign
                        } else {
                            var m = mant
                            var e = -1
                            while ((m and 0x0400) == 0) {
                                m = m shl 1
                                e--
                            }
                            m = m and 0x03FF
                            sign or ((e + 127 - 15 + 1) shl 23) or (m shl 13)
                        }
                    }
                    31 -> sign or 0x7F800000 or (mant shl 13)
                    else -> sign or ((exp + 127 - 15) shl 23) or (mant shl 13)
                }
                return Float.fromBits(outBits)
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 512
        const val FRAME_MS = 32
        const val FRAME_US = 32_000L

        private const val CONTEXT_LEN = 64
        private const val REFLECT_PAD = 64
        private const val PADDED_LEN = CONTEXT_LEN + CHUNK_SAMPLES + REFLECT_PAD
        private const val STFT_SIZE = 256
        private const val STFT_HOP = 128
        private const val STFT_BINS = STFT_SIZE / 2 + 1
        private const val STFT_FRAMES = (PADDED_LEN - STFT_SIZE) / STFT_HOP + 1
        private const val LSTM_INPUT = 128
        private const val LSTM_HIDDEN = 128

        private val HANN_WINDOW = FloatArray(STFT_SIZE) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / STFT_SIZE)).toFloat()
        }

        private fun sigmoid(x: Float): Float = (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()

        private fun dot4(a: FloatArray, aOff: Int, b: FloatArray, len: Int): Float {
            var s0 = 0f
            var s1 = 0f
            var s2 = 0f
            var s3 = 0f
            var i = 0
            val limit = len - 3
            while (i < limit) {
                s0 += a[aOff + i] * b[i]
                s1 += a[aOff + i + 1] * b[i + 1]
                s2 += a[aOff + i + 2] * b[i + 2]
                s3 += a[aOff + i + 3] * b[i + 3]
                i += 4
            }
            while (i < len) {
                s0 += a[aOff + i] * b[i]
                i++
            }
            return (s0 + s1) + (s2 + s3)
        }
    }
}
