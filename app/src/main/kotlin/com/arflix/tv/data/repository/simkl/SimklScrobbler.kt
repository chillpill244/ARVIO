package com.arflix.tv.data.repository.simkl

import com.arflix.tv.data.api.SimklApi
import com.arflix.tv.data.api.SimklEpisodeRef
import com.arflix.tv.data.api.SimklIds
import com.arflix.tv.data.api.SimklMovieRef
import com.arflix.tv.data.api.SimklScrobbleBody
import com.arflix.tv.data.api.SimklShowRef
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.util.AppLogger
import com.arflix.tv.util.Constants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Action-only Simkl scrobbler with upstream's 20.5s serialized write lock.
 *
 * Enforces ARVIO's 90% watched threshold via Simkl's `min_progress` query param
 * and never sends timer-based heartbeat ticks.
 */
@Singleton
class SimklScrobbler @Inject constructor(
    private val simklApi: SimklApi,
    private val authManager: SimklAuthManager
) {
    private enum class Action { START, PAUSE, STOP }

    private data class Command(
        val action: Action,
        val accountIdentity: String,
        val body: SimklScrobbleBody,
        val mediaType: MediaType,
        val tmdbId: Int,
        val season: Int? = null,
        val episode: Int? = null
    )

    internal companion object {
        const val WRITE_LOCK_MS = 20_500L
    }

    internal var queueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private var hasWritten = false
    private var lastWriteAt = 0L
    private val commandQueue = ArrayDeque<Command>()
    private var workerJob: Job? = null
    internal var elapsedRealtimeMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    private fun normalizeProgress(progress: Float): Float = progress.coerceIn(0f, 100f)

    suspend fun scrobbleStart(
        mediaType: MediaType,
        tmdbId: Int,
        progress: Float,
        season: Int? = null,
        episode: Int? = null,
        isAnime: Boolean = false
    ) {
        val token = authManager.getAccessToken() ?: return
        val body = buildScrobbleBody(mediaType, tmdbId, progress, season, episode, isAnime)
        submit(Command(Action.START, authManager.cacheIdentity(token), body, mediaType, tmdbId, season, episode))
    }

    suspend fun scrobblePause(
        mediaType: MediaType,
        tmdbId: Int,
        progress: Float,
        season: Int? = null,
        episode: Int? = null,
        isAnime: Boolean = false
    ) {
        val token = authManager.getAccessToken() ?: return
        val body = buildScrobbleBody(mediaType, tmdbId, progress, season, episode, isAnime)
        submit(Command(Action.PAUSE, authManager.cacheIdentity(token), body, mediaType, tmdbId, season, episode))
    }

    suspend fun scrobbleStop(
        mediaType: MediaType,
        tmdbId: Int,
        progress: Float,
        season: Int? = null,
        episode: Int? = null,
        isAnime: Boolean = false
    ) {
        val token = authManager.getAccessToken() ?: return
        val normProgress = normalizeProgress(progress)
        // Guard ARVIO's 90% threshold: if below 90%, save as pause instead of stop
        // so Simkl doesn't auto-complete the item at its default 80% threshold.
        val action = if (normProgress >= Constants.WATCHED_THRESHOLD) Action.STOP else Action.PAUSE
        val body = buildScrobbleBody(mediaType, tmdbId, normProgress, season, episode, isAnime)
        submit(Command(action, authManager.cacheIdentity(token), body, mediaType, tmdbId, season, episode))
    }

    private fun isSameMedia(a: Command, b: Command): Boolean {
        if (a.accountIdentity != b.accountIdentity || a.mediaType != b.mediaType || a.tmdbId != b.tmdbId) return false
        return if (a.mediaType == MediaType.TV) {
            a.season == b.season && a.episode == b.episode
        } else {
            true
        }
    }

    private suspend fun submit(command: Command) {
        var immediate: Command? = null
        queueMutex.withLock {
            val now = elapsedRealtimeMs()
            val remaining = if (hasWritten) WRITE_LOCK_MS - (now - lastWriteAt) else 0L
            if (remaining <= 0L && commandQueue.isEmpty() && workerJob == null) {
                hasWritten = true
                lastWriteAt = now
                immediate = command
            } else {
                val tail = commandQueue.lastOrNull()
                if (tail != null && isSameMedia(tail, command) && tail.action != Action.STOP && command.action != Action.STOP) {
                    commandQueue.removeLast()
                    commandQueue.addLast(command)
                } else {
                    commandQueue.addLast(command)
                }
                ensureWorkerLocked()
            }
        }
        immediate?.let { execute(it) }
    }

    private fun ensureWorkerLocked() {
        if (workerJob?.isActive == true) return
        workerJob = queueScope.launch {
            while (true) {
                var waitTime = 0L
                val nextCommand: Command? = queueMutex.withLock {
                    if (commandQueue.isEmpty()) {
                        workerJob = null
                        return@launch
                    }
                    val now = elapsedRealtimeMs()
                    val remaining = if (hasWritten) WRITE_LOCK_MS - (now - lastWriteAt) else 0L
                    if (remaining > 0L) {
                        waitTime = remaining
                        null
                    } else {
                        hasWritten = true
                        lastWriteAt = now
                        commandQueue.removeFirst()
                    }
                }

                if (nextCommand != null) {
                    execute(nextCommand)
                } else if (waitTime > 0L) {
                    delay(waitTime)
                }
            }
        }
    }

    private suspend fun execute(command: Command) {
        try {
            val activeToken = authManager.getAccessToken() ?: return
            if (command.accountIdentity != authManager.cacheIdentity(activeToken)) return
            val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return
            val authHeader = "Bearer $activeToken"
            val response = when (command.action) {
                Action.START -> simklApi.scrobbleStart(authHeader, clientId, command.body, Constants.WATCHED_THRESHOLD)
                Action.PAUSE -> simklApi.scrobblePause(authHeader, clientId, command.body)
                Action.STOP -> simklApi.scrobbleStop(authHeader, clientId, command.body, Constants.WATCHED_THRESHOLD)
            }
            if (!response.isSuccessful) {
                AppLogger.e(
                    "SimklScrobbler",
                    "${command.action} rejected for tmdbId=${command.tmdbId}: HTTP ${response.code()}"
                )
            }
        } catch (e: Exception) {
            AppLogger.e(
                "SimklScrobbler",
                "Error scrobbling ${command.action} for tmdbId=${command.tmdbId}: ${e.message}"
            )
        }
    }

    private fun buildScrobbleBody(
        mediaType: MediaType,
        tmdbId: Int,
        progress: Float,
        season: Int?,
        episode: Int?,
        isAnime: Boolean
    ): SimklScrobbleBody {
        val normProgress = normalizeProgress(progress)
        return if (mediaType == MediaType.MOVIE) {
            SimklScrobbleBody(
                movie = SimklMovieRef(ids = SimklIds(tmdb = tmdbId)),
                progress = normProgress
            )
        } else {
            val series = SimklShowRef(
                ids = SimklIds(tmdb = tmdbId),
                useTvdbAnimeSeasons = if (isAnime) true else null
            )
            SimklScrobbleBody(
                show = series,
                episode = if (season != null && episode != null) {
                    SimklEpisodeRef(season = season, number = episode)
                } else null,
                progress = normProgress
            )
        }
    }
}
