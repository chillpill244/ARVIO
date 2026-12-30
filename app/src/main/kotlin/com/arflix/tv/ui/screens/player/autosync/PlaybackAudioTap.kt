@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.arflix.tv.ui.screens.player.autosync

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface PlaybackPcmConsumer {
    fun isListening(): Boolean
    fun onPcmChunk(samples16k: FloatArray, count: Int, startMediaTimeUs: Long)
}

/**
 * Non-blocking [ForwardingAudioSink] that copies decoded PCM audio as ExoPlayer sends it
 * to AudioTrack, downmixes to mono (favoring the center dialogue channel on 5.1/7.1),
 * linearly resamples to 16 kHz, and hands chunks to [consumer].
 *
 * Passthrough/bitstream audio is safely ignored. All errors are swallowed so playback is
 * never affected.
 */
internal class PlaybackAudioTap(
    sink: AudioSink,
    private val consumer: PlaybackPcmConsumer
) : ForwardingAudioSink(sink) {
    private var pcmFormat: Format? = null
    private var streamOffsetUs: Long = 0L
    private var lastBufferRef: ByteBuffer? = null
    private var monoBuf = FloatArray(0)
    private var out16kBuf = FloatArray(0)

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        pcmFormat = inputFormat.takeIf {
            it.sampleMimeType == MimeTypes.AUDIO_RAW &&
                (it.pcmEncoding == C.ENCODING_PCM_16BIT || it.pcmEncoding == C.ENCODING_PCM_FLOAT) &&
                it.channelCount > 0 &&
                it.sampleRate > 0
        }
        lastBufferRef = null
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        val format = pcmFormat
        if (format != null && buffer !== lastBufferRef && consumer.isListening()) {
            lastBufferRef = buffer
            try {
                processBuffer(buffer, format, presentationTimeUs - streamOffsetUs)
            } catch (_: Throwable) {
                // Never disturb audio playback
            }
        }
        val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (consumed) lastBufferRef = null
        return consumed
    }

    override fun flush() {
        lastBufferRef = null
        super.flush()
    }

    override fun handleDiscontinuity() {
        lastBufferRef = null
        super.handleDiscontinuity()
    }

    private fun processBuffer(buffer: ByteBuffer, format: Format, mediaTimeUs: Long) {
        if (mediaTimeUs < 0L) return
        val channels = format.channelCount
        val isFloat = format.pcmEncoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        val frames = data.remaining() / (bytesPerSample * channels)
        if (frames <= 0) return

        if (monoBuf.size < frames) monoBuf = FloatArray(frames)
        val basePos = data.position()
        val hasCenter = channels >= 5 // Standard surround layouts put FC at index 2

        for (i in 0 until frames) {
            val frameOff = basePos + i * channels * bytesPerSample
            val sample = if (hasCenter) {
                val fl = readSample(data, frameOff, isFloat)
                val fr = readSample(data, frameOff + bytesPerSample, isFloat)
                val fc = readSample(data, frameOff + 2 * bytesPerSample, isFloat)
                fc * 0.7f + (fl + fr) * 0.15f
            } else {
                var sum = 0f
                for (c in 0 until channels) {
                    sum += readSample(data, frameOff + c * bytesPerSample, isFloat)
                }
                sum / channels
            }
            monoBuf[i] = sample.coerceIn(-1f, 1f)
        }

        val srcRate = format.sampleRate
        val dstRate = SileroVadEngine.SAMPLE_RATE
        if (srcRate == dstRate) {
            consumer.onPcmChunk(monoBuf, frames, mediaTimeUs)
            return
        }

        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outFrames = (frames / ratio).toInt().coerceAtLeast(1)
        if (out16kBuf.size < outFrames) out16kBuf = FloatArray(outFrames)
        for (i in 0 until outFrames) {
            val srcPos = i * ratio
            val i0 = srcPos.toInt().coerceIn(0, frames - 1)
            val i1 = (i0 + 1).coerceAtMost(frames - 1)
            val frac = (srcPos - i0).toFloat()
            out16kBuf[i] = monoBuf[i0] + (monoBuf[i1] - monoBuf[i0]) * frac
        }
        consumer.onPcmChunk(out16kBuf, outFrames, mediaTimeUs)
    }

    private fun readSample(data: ByteBuffer, byteOffset: Int, isFloat: Boolean): Float {
        return if (isFloat) {
            data.getFloat(byteOffset)
        } else {
            data.getShort(byteOffset).toFloat() / 32768f
        }
    }
}
