package com.arflix.tv.ui.screens.player.autosync

import android.content.Context
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Hybrid subtitle auto-sync controller for a single player surface:
 * 1. Fast path: compares the external subtitle against embedded MKV/MP4 subtitle timing
 *    fetched via HTTP Range requests (zero audio decoding, instant lock).
 * 2. Fallback path: listens to real-time decoded PCM via [PlaybackAudioTap], runs pure-Kotlin
 *    Silero VAD v5 on a background thread, and aligns against speech activity using FFT
 *    masked Pearson correlation (correcting both constant offset and FPS drift).
 */
class AutoSubtitleSyncController(
    context: Context
) : PlaybackPcmConsumer {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _status = MutableStateFlow<AutoSyncStatus>(AutoSyncStatus.Idle)
    val status: StateFlow<AutoSyncStatus> = _status.asStateFlow()

    private val activeAlignment = AtomicReference<SyncAlignment?>(null)
    private val listeningForAudio = AtomicBoolean(false)
    private val sessionSeq = AtomicInteger(0)
    private var syncJob: Job? = null

    private val timeline = SpeechTimeline()

    private data class PcmPacket(val samples: FloatArray, val startTimeUs: Long)

    private val pcmQueue = ArrayBlockingQueue<PcmPacket>(MAX_QUEUED_PACKETS)
    @Volatile private var vadThread: Thread? = null
    @Volatile private var vadRunning = false
    private val released = AtomicBoolean(false)

    /** Dynamic microsecond offset to add on top of the user's manual subtitle delay. */
    fun autoOffsetUsAt(positionUs: Long): Long {
        return activeAlignment.get()?.offsetUsAt(positionUs) ?: 0L
    }

    override fun isListening(): Boolean = listeningForAudio.get() && !released.get()

    override fun onPcmChunk(samples16k: FloatArray, count: Int, startMediaTimeUs: Long) {
        if (!listeningForAudio.get() || released.get() || count <= 0) return
        // Drop silently when queue is full to protect playback & memory on TV devices
        pcmQueue.offer(PcmPacket(samples16k.copyOf(count), startMediaTimeUs))
    }

    /**
     * Starts hybrid auto-sync for an external subtitle.
     * Cancels any previous run immediately so stale results can never overwrite a new choice.
     */
    fun startSync(
        streamUrl: String,
        streamHeaders: Map<String, String> = emptyMap(),
        subtitleUrl: String,
        subtitleHeaders: Map<String, String> = emptyMap(),
        isAssHint: Boolean = false
    ) {
        if (released.get()) return
        val sessionId = sessionSeq.incrementAndGet()
        syncJob?.cancel()
        stopAudioCapture()
        activeAlignment.set(null)
        timeline.clear()

        if (subtitleUrl.isBlank()) {
            _status.value = AutoSyncStatus.Unavailable("Select an external subtitle first")
            return
        }

        _status.value = AutoSyncStatus.Analyzing("Downloading subtitle…")

        syncJob = scope.launch {
            val rawSub = SubtitleSpeechParser.downloadText(subtitleUrl, subtitleHeaders, httpClient)
            if (sessionSeq.get() != sessionId) return@launch
            if (rawSub.isNullOrBlank()) {
                _status.value = AutoSyncStatus.Failed("Could not load subtitle")
                return@launch
            }
            val targetCues = SubtitleSpeechParser.parseCues(rawSub, isAssHint = isAssHint)
            if (targetCues.size < 8) {
                _status.value = AutoSyncStatus.Unavailable("Not enough dialogue lines")
                return@launch
            }

            // Stage 1: Embedded MKV/MP4 subtitle timeline match (fast, zero audio decode)
            if (streamUrl.startsWith("http://", ignoreCase = true) || streamUrl.startsWith("https://", ignoreCase = true)) {
                _status.value = AutoSyncStatus.Analyzing("Checking embedded subs…")
                val embeddedTracks = EmbeddedSubtitleIndexer.loadTracks(streamUrl, streamHeaders, httpClient)
                if (sessionSeq.get() != sessionId) return@launch
                if (embeddedTracks.isNotEmpty()) {
                    var bestEmbedded: SyncAlignment? = null
                    for (track in embeddedTracks.take(3)) {
                        if (!isActive || sessionSeq.get() != sessionId) return@launch
                        val match = SubtitleAudioAligner.alignToEmbedded(targetCues, track.cues)
                        if (match != null && (bestEmbedded == null || match.peak > bestEmbedded.peak)) {
                            bestEmbedded = match
                        }
                        if (bestEmbedded != null && bestEmbedded.peak >= 0.65) break
                    }
                    if (bestEmbedded != null && sessionSeq.get() == sessionId) {
                        activeAlignment.set(bestEmbedded)
                        _status.value = AutoSyncStatus.Synced(
                            offsetMs = bestEmbedded.shiftMs.toLong(),
                            rateRatio = bestEmbedded.scale,
                            viaEmbedded = true
                        )
                        return@launch
                    }
                }
            }

            // Stage 2: Audio VAD fallback (works on all streams, including HLS/DASH & no embedded subs)
            val weights = SileroVadEngine.Weights.loadFromAssets(appContext)
            if (weights == null) {
                _status.value = AutoSyncStatus.Failed("VAD weights unavailable")
                return@launch
            }
            if (sessionSeq.get() != sessionId) return@launch

            startAudioCapture(weights)
            _status.value = AutoSyncStatus.Analyzing("Listening to audio…")

            val startedAtMs = System.currentTimeMillis()
            var lastKnownFrames = 0
            while (isActive && sessionSeq.get() == sessionId) {
                delay(VAD_ALIGN_INTERVAL_MS)
                val known = timeline.knownFrameCount()
                if (known < MIN_VAD_FRAMES) {
                    if (System.currentTimeMillis() - startedAtMs > NO_AUDIO_TIMEOUT_MS && known == 0) {
                        stopAudioCapture()
                        _status.value = AutoSyncStatus.Unavailable("Audio passthrough or muted")
                        return@launch
                    }
                    continue
                }
                if (known == lastKnownFrames) continue
                lastKnownFrames = known

                val snap = timeline.snapshot() ?: continue
                val match = SubtitleAudioAligner.alignToSpeech(
                    targetCues = targetCues,
                    probabilities = snap.probabilities,
                    fromFrame = snap.fromFrame
                )
                if (match != null && sessionSeq.get() == sessionId) {
                    activeAlignment.set(match)
                    _status.value = AutoSyncStatus.Synced(
                        offsetMs = match.shiftMs.toLong(),
                        rateRatio = match.scale,
                        viaEmbedded = false
                    )
                    // Keep refining once more if early; lock cleanly once strong enough
                    if (match.analysedSeconds >= 90.0 && match.peak >= 0.34) {
                        stopAudioCapture()
                        return@launch
                    }
                }

                if (System.currentTimeMillis() - startedAtMs > MAX_VAD_LISTEN_MS) {
                    stopAudioCapture()
                    if (activeAlignment.get() == null) {
                        _status.value = AutoSyncStatus.Failed("Could not match audio")
                    }
                    return@launch
                }
            }
        }
    }

    /** Stops analysis and resets any applied auto-sync offset. */
    fun clearAndCancel() {
        sessionSeq.incrementAndGet()
        syncJob?.cancel()
        syncJob = null
        stopAudioCapture()
        activeAlignment.set(null)
        timeline.clear()
        _status.value = AutoSyncStatus.Idle
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        clearAndCancel()
        scope.cancel()
        httpClient.dispatcher.executorService.shutdown()
    }

    private fun startAudioCapture(weights: SileroVadEngine.Weights) {
        pcmQueue.clear()
        listeningForAudio.set(true)
        vadRunning = true
        val worker = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val vad = SileroVadEngine(weights)
            val chunk = FloatArray(SileroVadEngine.CHUNK_SAMPLES)
            var chunkFill = 0
            var chunkStartUs = 0L
            var expectedNextUs = -1L

            while (vadRunning && !released.get()) {
                val packet = try {
                    pcmQueue.poll(200, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                } ?: continue

                // Reset VAD state on seeks/discontinuities (> 250 ms gap)
                if (expectedNextUs >= 0L && kotlin.math.abs(packet.startTimeUs - expectedNextUs) > 250_000L) {
                    vad.reset()
                    chunkFill = 0
                }
                val packetDurUs = packet.samples.size * 1_000_000L / SileroVadEngine.SAMPLE_RATE
                expectedNextUs = packet.startTimeUs + packetDurUs

                var pos = 0
                while (pos < packet.samples.size && vadRunning) {
                    if (chunkFill == 0) {
                        chunkStartUs = packet.startTimeUs + (pos * 1_000_000L / SileroVadEngine.SAMPLE_RATE)
                    }
                    val take = minOf(SileroVadEngine.CHUNK_SAMPLES - chunkFill, packet.samples.size - pos)
                    packet.samples.copyInto(chunk, chunkFill, pos, pos + take)
                    chunkFill += take
                    pos += take
                    if (chunkFill == SileroVadEngine.CHUNK_SAMPLES) {
                        val prob = vad.processChunk(chunk, 0)
                        val frameIdx = (chunkStartUs / SileroVadEngine.FRAME_US).toInt()
                        timeline.record(frameIdx, prob)
                        chunkFill = 0
                    }
                }
            }
        }, "MuvioSubtitleVad").apply { isDaemon = true }
        vadThread = worker
        worker.start()
    }

    private fun stopAudioCapture() {
        listeningForAudio.set(false)
        vadRunning = false
        vadThread?.interrupt()
        vadThread = null
        pcmQueue.clear()
    }

    companion object {
        private const val MAX_QUEUED_PACKETS = 128
        private const val VAD_ALIGN_INTERVAL_MS = 8_000L
        private const val MIN_VAD_FRAMES = 780 // ~25 seconds of 32 ms frames
        private const val NO_AUDIO_TIMEOUT_MS = 25_000L
        private const val MAX_VAD_LISTEN_MS = 5 * 60_000L
    }
}
