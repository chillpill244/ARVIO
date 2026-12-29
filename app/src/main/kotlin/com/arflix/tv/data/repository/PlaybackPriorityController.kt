package com.arflix.tv.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates playback priority across the app so background IPTV playlist,
 * catalog, and EPG updates immediately yield to active video playback.
 *
 * Active sessions are tracked by key (e.g. "player_screen", "live_tv_screen",
 * "tv_screen") so overlapping screen transitions never drop priority early.
 */
@Singleton
class PlaybackPriorityController @Inject constructor() {
    private val stateLock = Any()
    private val activeSessions = ConcurrentHashMap.newKeySet<String>()
    private val cancelActions = ConcurrentHashMap<Long, () -> Unit>()
    private val nextActionId = java.util.concurrent.atomic.AtomicLong(0L)

    private val _isPlaybackActive = MutableStateFlow(false)
    val isPlaybackActive: StateFlow<Boolean> = _isPlaybackActive.asStateFlow()

    val isPlaybackActiveNow: Boolean
        get() = activeSessions.isNotEmpty()

    /**
     * Marks a named playback session active or inactive.
     *
     * When playback transitions from idle to active, every registered
     * background cancel action is invoked immediately so in-flight IPTV
     * downloads stop competing for provider connection slots, bandwidth,
     * CPU, and memory.
     */
    fun setPlaybackActive(sessionKey: String, active: Boolean) {
        val key = sessionKey.trim()
        if (key.isEmpty()) return

        val transitionedToActive = synchronized(stateLock) {
            val wasActive = activeSessions.isNotEmpty()
            if (active) {
                activeSessions.add(key)
            } else {
                activeSessions.remove(key)
            }
            val nowActive = activeSessions.isNotEmpty()
            _isPlaybackActive.value = nowActive
            !wasActive && nowActive
        }

        if (transitionedToActive) {
            cancelAllBackgroundWork()
        }
    }

    /**
     * Registers a cancellation callback (for example `okHttpCall::cancel` or
     * `job::cancel`) for background IPTV work. Returns an idempotent
     * unregister lambda that callers must invoke in a `finally` block.
     *
     * If playback is already active at registration time, [onCancel] is
     * invoked immediately and a no-op unregister handle is returned.
     */
    fun registerCancelAction(onCancel: () -> Unit): () -> Unit {
        if (isPlaybackActiveNow) {
            runCatching(onCancel)
            return {}
        }
        val id = nextActionId.incrementAndGet()
        cancelActions[id] = onCancel
        // Close the race window if playback flipped active between the check and insert.
        if (isPlaybackActiveNow) {
            cancelActions.remove(id)?.let { runCatching(it) }
            return {}
        }
        return {
            cancelActions.remove(id)
        }
    }

    /**
     * Throws [CancellationException] if video playback is currently active.
     */
    fun ensurePlaybackIdle(reason: String = "Deferred IPTV background update while video playback is active") {
        if (isPlaybackActiveNow) {
            throw CancellationException(reason)
        }
    }

    /**
     * Suspends until no playback session is active.
     */
    suspend fun awaitPlaybackIdle() {
        if (!isPlaybackActiveNow) return
        isPlaybackActive.first { !it }
    }

    private fun cancelAllBackgroundWork() {
        val actions = cancelActions.entries.toList()
        actions.forEach { (id, action) ->
            if (cancelActions.remove(id, action)) {
                runCatching(action)
            }
        }
    }
}
