package com.arflix.tv.data.repository.simkl

import android.content.Context
import com.arflix.tv.data.api.SimklAddToListBody
import com.arflix.tv.data.api.SimklAddToListMovie
import com.arflix.tv.data.api.SimklAddToListShow
import com.arflix.tv.data.api.SimklAllItemsResponse
import com.arflix.tv.data.api.SimklApi
import com.arflix.tv.data.api.SimklEpisodeRef
import com.arflix.tv.data.api.SimklHistoryMovieItem
import com.arflix.tv.data.api.SimklHistoryShowItem
import com.arflix.tv.data.api.SimklIds
import com.arflix.tv.data.api.SimklMovieRef
import com.arflix.tv.data.api.SimklNextToWatchInfo
import com.arflix.tv.data.api.SimklPlaybackItem
import com.arflix.tv.data.api.SimklSeasonRef
import com.arflix.tv.data.api.SimklShowRef
import com.arflix.tv.data.api.SimklSyncHistoryBody
import com.arflix.tv.data.api.TmdbApi
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.repository.ContinueWatchingItem
import com.arflix.tv.data.repository.ProfileManager
import com.arflix.tv.data.repository.SyncStatus
import com.arflix.tv.util.AppLogger
import com.arflix.tv.util.Constants
import com.google.gson.Gson
import com.google.gson.JsonElement
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Profile-scoped Simkl synchronization service modeled on upstream ARVIO.
 *
 * Uses local atomic disk snapshots (`simkl_snapshot_cache_<profileId>.json`),
 * a 60s activity-check cooldown (`GET sync/activities`), `date_from` delta
 * fetches, and the exact `"show_tmdb:$tmdbId:$season:$episode"` episode key
 * format shared with [com.arflix.tv.data.repository.TraktRepository].
 */
@Singleton
class SimklSyncService @Inject constructor(
    private val simklApi: SimklApi,
    private val authManager: SimklAuthManager,
    private val tmdbApi: TmdbApi,
    private val profileManager: ProfileManager,
    @ApplicationContext private val context: Context? = null
) {
    companion object {
        internal const val MIN_ACTIVITY_CHECK_INTERVAL_MS = 60_000L
        private const val SNAPSHOT_TTL_MS = 15 * 60_000L
        private val NEXT_TO_WATCH_REGEX = Regex("^(?:S(\\d+))?E(\\d+)$")
        private val DIACRITICS_REGEX = Regex("\\p{M}+")
        private val NON_ALPHA_NUM_REGEX = Regex("[^a-z0-9]+")
    }

    private data class PersistedSimklSnapshot(
        val accountScope: String?,
        val watermark: String?,
        val resolvedIds: Map<String, Int>?,
        val movies: SimklAllItemsResponse?,
        val shows: SimklAllItemsResponse?,
        val anime: SimklAllItemsResponse?,
        val playback: List<SimklPlaybackItem>?,
        val playbackWatermark: String? = null
    )

    private val gson = Gson()
    private val syncMutex = Mutex()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncEvents = MutableSharedFlow<SyncStatus>(extraBufferCapacity = 16)
    val syncEvents: SharedFlow<SyncStatus> = _syncEvents.asSharedFlow()

    internal var elapsedRealtimeMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    @Volatile
    private var activeProfileId: String? = null
    @Volatile
    private var activeAccountScope: String? = null
    private var hasInitialSnapshot = false
    private var snapshotComplete = false
    private var lastActivityTimestamp: String? = null
    private var lastActivityCheckTime: Long = 0L
    private var lastPlaybackWatermark: String? = null
    private var lastSyncAttemptTime: Long = Long.MIN_VALUE

    private var snapshotMovies: SimklAllItemsResponse? = null
    private var snapshotShows: SimklAllItemsResponse? = null
    private var snapshotAnime: SimklAllItemsResponse? = null
    private var snapshotPlayback: List<SimklPlaybackItem>? = null

    private val cachedWatchedMovies = ConcurrentHashMap.newKeySet<Int>()
    private val cachedWatchedEpisodes = ConcurrentHashMap.newKeySet<String>()
    private val cachedWatchlist = ConcurrentHashMap<Pair<MediaType, Int>, MediaItem>()
    private val cachedContinueWatching = ConcurrentHashMap<Pair<MediaType, Int>, ContinueWatchingItem>()
    private val completionTimes = ConcurrentHashMap<String, Long>()
    private val completedShows = ConcurrentHashMap.newKeySet<Int>()
    private val recentCompletions = ConcurrentHashMap<String, Long>()
    private val resolvedExternalIds = ConcurrentHashMap<String, Int>()

    private fun episodeKey(tmdbId: Int, season: Int, episode: Int): String =
        "show_tmdb:$tmdbId:$season:$episode"

    private fun episodePrefix(tmdbId: Int): String = "show_tmdb:$tmdbId:"

    private fun currentProfileId(): String = profileManager.getProfileIdSync().ifBlank { "default" }

    private fun snapshotCacheFile(profileId: String = currentProfileId()): File? {
        val safe = profileId.replace(NON_ALPHA_NUM_REGEX, "_").ifBlank { "default" }
        return context?.filesDir?.let { File(it, "simkl_snapshot_cache_$safe.json") }
    }

    private fun ensureProfileScope(token: String? = null) {
        val profileId = currentProfileId()
        val scope = token?.let { authManager.cacheIdentity(it, profileId) }
        val profileChanged = activeProfileId != null && activeProfileId != profileId
        val scopeChanged = scope != null && activeAccountScope != null && activeAccountScope != scope
        if (profileChanged || scopeChanged) {
            clearCachedState(deletePersisted = false)
        }
        activeProfileId = profileId
        if (scope != null) {
            activeAccountScope = scope
        }
    }

    private suspend fun persistSnapshot(profileId: String, accountScope: String, watermark: String?) =
        withContext(Dispatchers.IO) {
            val file = snapshotCacheFile(profileId) ?: return@withContext
            val tempFile = File(file.parentFile, "${file.name}.tmp")
            runCatching {
                val payload = PersistedSimklSnapshot(
                    accountScope = accountScope,
                    watermark = watermark,
                    resolvedIds = HashMap(resolvedExternalIds),
                    movies = snapshotMovies,
                    shows = snapshotShows,
                    anime = snapshotAnime,
                    playback = snapshotPlayback,
                    playbackWatermark = lastPlaybackWatermark
                )
                tempFile.writeText(gson.toJson(payload))
                if (!tempFile.renameTo(file)) {
                    tempFile.copyTo(file, overwrite = true)
                    tempFile.delete()
                }
            }.onFailure { error ->
                runCatching { tempFile.delete() }
                AppLogger.e("SimklSyncService", "Failed to persist Simkl snapshot: ${error.message}")
            }
        }

    private suspend fun loadPersistedSnapshot(profileId: String, accountScope: String): PersistedSimklSnapshot? =
        withContext(Dispatchers.IO) {
            val file = snapshotCacheFile(profileId) ?: return@withContext null
            if (!file.exists()) return@withContext null
            runCatching {
                val decoded = gson.fromJson(file.readText(), PersistedSimklSnapshot::class.java)
                decoded?.takeIf { it.accountScope == accountScope }
            }.getOrNull()
        }

    /**
     * Synchronizes Simkl watched state, watchlist, and playback progress if needed.
     * Uses a 60s activity-check cooldown and `GET sync/activities` watermark short-circuit.
     */
    suspend fun syncIfNeeded(force: Boolean = false): Boolean = syncMutex.withLock {
        val token = authManager.getAccessToken() ?: return@withLock false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return@withLock false
        val profileId = currentProfileId()
        val accountScope = authManager.cacheIdentity(token, profileId)
        ensureProfileScope(token)

        if (!hasInitialSnapshot) {
            val persisted = loadPersistedSnapshot(profileId, accountScope)
            if (persisted != null) {
                resolvedExternalIds.clear()
                persisted.resolvedIds?.let { resolvedExternalIds.putAll(it) }
                snapshotMovies = persisted.movies
                snapshotShows = persisted.shows
                snapshotAnime = persisted.anime
                snapshotPlayback = persisted.playback
                lastActivityTimestamp = persisted.watermark
                lastPlaybackWatermark = persisted.playbackWatermark
                hasInitialSnapshot = true
                snapshotComplete = persisted.movies != null && persisted.shows != null && persisted.anime != null
                rebuildCaches(persisted.movies, persisted.shows, persisted.anime, persisted.playback)
            }
        }

        val now = elapsedRealtimeMs()
        if (!force && hasInitialSnapshot && snapshotComplete &&
            lastSyncAttemptTime != Long.MIN_VALUE &&
            now - lastSyncAttemptTime < MIN_ACTIVITY_CHECK_INTERVAL_MS
        ) {
            return@withLock true
        }
        lastSyncAttemptTime = now

        _isSyncing.value = true
        _syncEvents.tryEmit(SyncStatus.STARTING)
        try {
            val authHeader = "Bearer $token"
            val activities = runCatching { simklApi.getActivities(authHeader, clientId) }.getOrNull()
            val remoteWatermark = listOfNotNull(
                activities?.all,
                activities?.movies?.all,
                activities?.shows?.all,
                activities?.anime?.all
            ).maxOrNull()
            val remotePlaybackWatermark = listOfNotNull(
                activities?.movies?.playback,
                activities?.shows?.playback,
                activities?.anime?.playback
            ).maxOrNull()

            val needsFullSnapshot = force || !hasInitialSnapshot || !snapshotComplete || lastActivityTimestamp.isNullOrBlank()
            val activitiesChanged = remoteWatermark != null && remoteWatermark != lastActivityTimestamp
            val playbackChanged = remotePlaybackWatermark != null && remotePlaybackWatermark != lastPlaybackWatermark

            if (!needsFullSnapshot && !activitiesChanged && !playbackChanged &&
                lastActivityCheckTime > 0L && now - lastActivityCheckTime < SNAPSHOT_TTL_MS
            ) {
                lastActivityCheckTime = now
                _syncEvents.tryEmit(SyncStatus.COMPLETED)
                return@withLock true
            }

            if (needsFullSnapshot) {
                refreshFullSnapshot(authHeader, clientId, profileId, accountScope, remoteWatermark, remotePlaybackWatermark)
            } else {
                refreshDeltaSnapshot(
                    authHeader = authHeader,
                    clientId = clientId,
                    profileId = profileId,
                    accountScope = accountScope,
                    dateFrom = lastActivityTimestamp!!,
                    remoteWatermark = remoteWatermark,
                    playbackDateFrom = lastPlaybackWatermark ?: lastActivityTimestamp,
                    remotePlaybackWatermark = remotePlaybackWatermark,
                    shouldFetchItems = activitiesChanged,
                    shouldFetchPlayback = playbackChanged || activitiesChanged
                )
            }

            lastActivityCheckTime = now
            authManager.setLastSyncTime(Instant.now().toString(), profileId)
            _syncEvents.tryEmit(SyncStatus.COMPLETED)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.e("SimklSyncService", "Simkl sync failed: ${error.message}")
            _syncEvents.tryEmit(SyncStatus.ERROR)
            false
        } finally {
            _isSyncing.value = false
        }
    }

    private suspend fun refreshFullSnapshot(
        authHeader: String,
        clientId: String,
        profileId: String,
        accountScope: String,
        remoteWatermark: String?,
        remotePlaybackWatermark: String?
    ) = coroutineScope {
        val moviesDeferred = async(Dispatchers.IO) {
            runCatching { decodeAllItems("movies", simklApi.getAllItems(authHeader, clientId, "movies")) }.getOrNull()
        }
        val showsDeferred = async(Dispatchers.IO) {
            runCatching { decodeAllItems("shows", simklApi.getAllItems(authHeader, clientId, "shows")) }.getOrNull()
        }
        val animeDeferred = async(Dispatchers.IO) {
            runCatching { decodeAllItems("anime", simklApi.getAllItems(authHeader, clientId, "anime")) }.getOrNull()
        }
        val playbackDeferred = async(Dispatchers.IO) {
            runCatching { simklApi.getPlayback(authHeader, clientId) }.getOrNull()
        }

        val movies = moviesDeferred.await()
        val shows = showsDeferred.await()
        val anime = animeDeferred.await()
        val playback = playbackDeferred.await()

        if (movies != null) snapshotMovies = movies
        if (shows != null) snapshotShows = shows
        if (anime != null) snapshotAnime = anime
        if (playback != null) snapshotPlayback = playback

        resolveMissingTmdbIds(snapshotMovies, snapshotShows, snapshotAnime, snapshotPlayback)
        rebuildCaches(snapshotMovies, snapshotShows, snapshotAnime, snapshotPlayback)

        hasInitialSnapshot = snapshotMovies != null || snapshotShows != null || snapshotAnime != null
        snapshotComplete = movies != null && shows != null && anime != null
        if (snapshotComplete && !remoteWatermark.isNullOrBlank()) {
            lastActivityTimestamp = remoteWatermark
        }
        if (playback != null && !remotePlaybackWatermark.isNullOrBlank()) {
            lastPlaybackWatermark = remotePlaybackWatermark
        }
        persistSnapshot(profileId, accountScope, lastActivityTimestamp)
    }

    private suspend fun refreshDeltaSnapshot(
        authHeader: String,
        clientId: String,
        profileId: String,
        accountScope: String,
        dateFrom: String,
        remoteWatermark: String?,
        playbackDateFrom: String?,
        remotePlaybackWatermark: String?,
        shouldFetchItems: Boolean,
        shouldFetchPlayback: Boolean
    ) = coroutineScope {
        val deltaDeferred = if (shouldFetchItems) {
            async(Dispatchers.IO) {
                runCatching { decodeDeltaItems(simklApi.getAllItemsDelta(authHeader, clientId, dateFrom)) }.getOrNull()
            }
        } else null

        val playbackDeferred = if (shouldFetchPlayback) {
            async(Dispatchers.IO) {
                runCatching {
                    if (!playbackDateFrom.isNullOrBlank()) {
                        simklApi.getPlaybackDelta(authHeader, clientId, playbackDateFrom)
                    } else {
                        simklApi.getPlayback(authHeader, clientId)
                    }
                }.getOrNull()
            }
        } else null

        val delta = deltaDeferred?.await()
        val playbackDelta = playbackDeferred?.await()

        if (delta != null) {
            if (!delta.movies.isNullOrEmpty()) {
                snapshotMovies = SimklAllItemsResponse(
                    movies = mergeMovieRows(snapshotMovies?.movies.orEmpty(), delta.movies)
                )
            }
            if (!delta.shows.isNullOrEmpty()) {
                snapshotShows = SimklAllItemsResponse(
                    shows = mergeShowRows(snapshotShows?.shows.orEmpty(), delta.shows)
                )
            }
            if (!delta.anime.isNullOrEmpty()) {
                snapshotAnime = SimklAllItemsResponse(
                    anime = mergeShowRows(snapshotAnime?.anime.orEmpty(), delta.anime)
                )
            }
        }

        if (playbackDelta != null) {
            snapshotPlayback = if (!playbackDateFrom.isNullOrBlank()) {
                val merged = LinkedHashMap<Long, SimklPlaybackItem>()
                snapshotPlayback.orEmpty().forEach { row -> row.id?.let { merged[it] = row } }
                playbackDelta.forEach { row -> row.id?.let { merged[it] = row } }
                merged.values.toList()
            } else {
                playbackDelta
            }
        }

        resolveMissingTmdbIds(snapshotMovies, snapshotShows, snapshotAnime, snapshotPlayback)
        rebuildCaches(snapshotMovies, snapshotShows, snapshotAnime, snapshotPlayback)

        if (delta != null && !remoteWatermark.isNullOrBlank()) {
            lastActivityTimestamp = remoteWatermark
        }
        if (playbackDelta != null && !remotePlaybackWatermark.isNullOrBlank()) {
            lastPlaybackWatermark = remotePlaybackWatermark
        }
        persistSnapshot(profileId, accountScope, lastActivityTimestamp)
    }

    private fun decodeDeltaItems(payload: JsonElement): SimklAllItemsResponse =
        runCatching { gson.fromJson(payload, SimklAllItemsResponse::class.java) }
            .getOrDefault(SimklAllItemsResponse())

    private fun decodeAllItems(type: String, payload: JsonElement): SimklAllItemsResponse {
        if (payload.isJsonObject) return decodeDeltaItems(payload)
        if (!payload.isJsonArray) return SimklAllItemsResponse()
        return when (type) {
            "movies" -> {
                val list = payload.asJsonArray.mapNotNull { el ->
                    runCatching { gson.fromJson(el, SimklHistoryMovieItem::class.java) }.getOrNull()
                }
                SimklAllItemsResponse(movies = list)
            }
            "shows" -> {
                val list = payload.asJsonArray.mapNotNull { el ->
                    runCatching { gson.fromJson(el, SimklHistoryShowItem::class.java) }.getOrNull()
                }
                SimklAllItemsResponse(shows = list)
            }
            "anime" -> {
                val list = payload.asJsonArray.mapNotNull { el ->
                    runCatching { gson.fromJson(el, SimklHistoryShowItem::class.java) }.getOrNull()
                }
                SimklAllItemsResponse(anime = list)
            }
            else -> SimklAllItemsResponse()
        }
    }

    private fun rowKey(ids: SimklIds?): String? = ids?.let {
        when {
            it.tmdb != null -> "tmdb:${it.tmdb}"
            it.simkl != null -> "simkl:${it.simkl}"
            !it.imdb.isNullOrBlank() -> "imdb:${it.imdb}"
            !it.tvdb.isNullOrBlank() -> "tvdb:${it.tvdb}"
            else -> null
        }
    }

    private fun mergeMovieRows(existing: List<SimklHistoryMovieItem>, delta: List<SimklHistoryMovieItem>): List<SimklHistoryMovieItem> {
        val map = LinkedHashMap<String, SimklHistoryMovieItem>()
        existing.forEach { row -> rowKey(row.movie?.ids)?.let { map[it] = row } }
        delta.forEach { row -> rowKey(row.movie?.ids)?.let { map[it] = row } }
        return map.values.toList()
    }

    private fun mergeShowRows(existing: List<SimklHistoryShowItem>, delta: List<SimklHistoryShowItem>): List<SimklHistoryShowItem> {
        val map = LinkedHashMap<String, SimklHistoryShowItem>()
        existing.forEach { row -> rowKey(row.show?.ids)?.let { map[it] = row } }
        delta.forEach { row -> rowKey(row.show?.ids)?.let { map[it] = row } }
        return map.values.toList()
    }

    private fun rebuildCaches(
        movies: SimklAllItemsResponse?,
        shows: SimklAllItemsResponse?,
        anime: SimklAllItemsResponse?,
        playback: List<SimklPlaybackItem>?
    ) {
        cachedWatchedMovies.clear()
        cachedWatchedEpisodes.clear()
        cachedWatchlist.clear()
        cachedContinueWatching.clear()
        completionTimes.clear()
        completedShows.clear()

        movies?.let(::processMoviesResponse)
        shows?.let(::processShowsResponse)
        anime?.let(::processShowsResponse)
        playback?.let(::processPlayback)
    }

    private fun processMoviesResponse(response: SimklAllItemsResponse) {
        response.movies?.forEach { movieItem ->
            val movie = movieItem.movie ?: return@forEach
            val tmdbId = resolvedTmdbId(movie.ids, MediaType.MOVIE, movie.title, movie.year) ?: return@forEach
            val status = movieItem.status
            if (status == "completed") {
                cachedWatchedMovies.add(tmdbId)
                completionTimes["movie:$tmdbId"] = parseTimestamp(movieItem.lastWatchedAt)
            }
            if (status == "plantowatch") {
                cachedWatchlist[MediaType.MOVIE to tmdbId] = MediaItem(
                    id = tmdbId,
                    title = movie.title.orEmpty(),
                    year = movie.year?.toString().orEmpty(),
                    mediaType = MediaType.MOVIE,
                    addedAt = parseTimestamp(movieItem.addedToWatchlistAt)
                )
            } else if (status != null) {
                cachedWatchlist.remove(MediaType.MOVIE to tmdbId)
            }
        }
    }

    private fun processShowsResponse(response: SimklAllItemsResponse) {
        val allShows = response.shows.orEmpty() + response.anime.orEmpty()
        allShows.forEach { showItem ->
            val show = showItem.show ?: return@forEach
            val showTmdb = resolvedTmdbId(show.ids, MediaType.TV, show.title, show.year) ?: return@forEach
            val status = showItem.status
            if (status == "completed") {
                completedShows.add(showTmdb)
                completionTimes["show:$showTmdb"] = parseTimestamp(showItem.lastWatchedAt)
            }
            if (status == "plantowatch") {
                cachedWatchlist[MediaType.TV to showTmdb] = MediaItem(
                    id = showTmdb,
                    title = show.title.orEmpty(),
                    year = show.year?.toString().orEmpty(),
                    mediaType = MediaType.TV,
                    addedAt = parseTimestamp(showItem.addedToWatchlistAt)
                )
            } else if (status != null) {
                cachedWatchlist.remove(MediaType.TV to showTmdb)
            }
            showItem.seasons?.forEach { season ->
                season.episodes.forEach { episode ->
                    val effectiveSeason = episode.tvdb?.season ?: season.number
                    val effectiveEpisode = episode.tvdb?.episode ?: episode.number
                    val key = episodeKey(showTmdb, effectiveSeason, effectiveEpisode)
                    cachedWatchedEpisodes.add(key)
                    completionTimes[key] = parseTimestamp(episode.watchedAt)
                }
            }
            val pointer = parseNextToWatch(showItem.nextToWatch)
            val mappedSeasons = (showItem.mappedTvdbSeasons as? List<*>)
                ?.mapNotNull { (it as? Number)?.toInt() }.orEmpty()
            val next = pointer?.copy(
                season = if (showItem.nextToWatch?.startsWith("S", ignoreCase = true) == true) pointer.season
                else showItem.nextToWatchInfo?.season ?: mappedSeasons.singleOrNull() ?: pointer.season,
                title = showItem.nextToWatchInfo?.title,
                date = showItem.nextToWatchInfo?.date
            )
            if (next != null && status == "watching") {
                val season = next.season ?: 1
                val episode = next.episode ?: return@forEach
                val airedTotal = ((showItem.totalEpisodesCount ?: 0) - (showItem.notAiredEpisodesCount ?: 0))
                    .coerceAtLeast(0)
                cachedContinueWatching[MediaType.TV to showTmdb] = ContinueWatchingItem(
                    id = showTmdb,
                    title = show.title.orEmpty(),
                    mediaType = MediaType.TV,
                    progress = 0,
                    season = season,
                    episode = episode,
                    episodeTitle = next.title?.takeIf { it.isNotBlank() } ?: "Episode $episode",
                    year = show.year?.toString().orEmpty(),
                    durationSeconds = show.runtime?.times(60L) ?: 0L,
                    isUpNext = true,
                    updatedAtMs = parseTimestamp(showItem.lastWatchedAt),
                    watchedEpisodes = showItem.watchedEpisodesCount ?: 0,
                    totalEpisodes = airedTotal
                )
            }
        }
    }

    private fun processPlayback(items: List<SimklPlaybackItem>) {
        items.forEach { row ->
            val movie = row.movie
            if (movie != null) {
                val tmdbId = resolvedTmdbId(movie.ids, MediaType.MOVIE, movie.title, movie.year) ?: return@forEach
                val progress = row.progress.toInt().coerceIn(0, 100)
                if (progress !in 1 until Constants.WATCHED_THRESHOLD) return@forEach
                val pausedAt = parseTimestamp(row.pausedAt)
                if (isCompletedPause("movie:$tmdbId", pausedAt, cachedWatchedMovies.contains(tmdbId))) return@forEach
                val durationSeconds = movie.runtime?.times(60L) ?: 0L
                cachedContinueWatching[MediaType.MOVIE to tmdbId] = ContinueWatchingItem(
                    id = tmdbId,
                    title = movie.title.orEmpty(),
                    mediaType = MediaType.MOVIE,
                    progress = progress,
                    resumePositionSeconds = (durationSeconds * row.progress / 100.0).toLong(),
                    durationSeconds = durationSeconds,
                    year = movie.year?.toString().orEmpty(),
                    updatedAtMs = pausedAt
                )
                return@forEach
            }

            val show = row.show ?: row.anime ?: return@forEach
            val tmdbId = resolvedTmdbId(show.ids, MediaType.TV, show.title, show.year) ?: return@forEach
            val season = row.episode?.season ?: return@forEach
            val episode = row.episode.number ?: return@forEach
            val progress = row.progress.toInt().coerceIn(0, 100)
            if (season < 0 || episode < 1 || progress !in 1 until Constants.WATCHED_THRESHOLD) return@forEach
            val key = episodeKey(tmdbId, season, episode)
            val pausedAt = parseTimestamp(row.pausedAt)
            val completed = completedShows.contains(tmdbId) || cachedWatchedEpisodes.contains(key)
            val completion = maxOf(completionTimes[key] ?: 0L, completionTimes["show:$tmdbId"] ?: 0L)
            if (isCompletedPause(key, pausedAt, completed, completion)) return@forEach
            val durationSeconds = show.runtime?.times(60L) ?: 0L
            cachedContinueWatching[MediaType.TV to tmdbId] = ContinueWatchingItem(
                id = tmdbId,
                title = show.title.orEmpty(),
                mediaType = MediaType.TV,
                progress = progress,
                resumePositionSeconds = (durationSeconds * row.progress / 100.0).toLong(),
                durationSeconds = durationSeconds,
                season = season,
                episode = episode,
                episodeTitle = row.episode.title ?: "Episode $episode",
                year = show.year?.toString().orEmpty(),
                updatedAtMs = pausedAt
            )
        }
    }

    private fun isCompletedPause(
        key: String,
        pausedAt: Long,
        watched: Boolean,
        completion: Long = completionTimes[key] ?: 0L
    ): Boolean {
        val recent = recentCompletions[key] ?: 0L
        val effectiveCompletion = maxOf(completion, recent)
        return watched && (effectiveCompletion == 0L || pausedAt <= effectiveCompletion)
    }

    private fun parseNextToWatch(value: String?): SimklNextToWatchInfo? {
        val raw = value?.trim()?.uppercase().orEmpty()
        if (raw.isBlank()) return null
        val match = NEXT_TO_WATCH_REGEX.matchEntire(raw) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: 1
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        return SimklNextToWatchInfo(season = season, episode = episode)
    }

    private fun externalKey(ids: SimklIds, mediaType: MediaType): String? = when {
        !ids.imdb.isNullOrBlank() -> "${mediaType.name}:imdb:${ids.imdb}"
        !ids.tvdb.isNullOrBlank() -> "${mediaType.name}:tvdb:${ids.tvdb}"
        ids.simkl != null -> "${mediaType.name}:simkl:${ids.simkl}"
        else -> null
    }

    private fun resolvedTmdbId(ids: SimklIds, mediaType: MediaType, title: String?, year: Int?): Int? {
        ids.tmdb?.let { return it }
        externalKey(ids, mediaType)?.let { key ->
            resolvedExternalIds[key]?.let { return it }
        }
        val normTitle = title?.let(::normalizeTitle)?.takeIf { it.isNotBlank() } ?: return null
        return resolvedExternalIds["${mediaType.name}:title:$normTitle:${year ?: 0}"]
    }

    private suspend fun resolveMissingTmdbIds(
        movies: SimklAllItemsResponse?,
        shows: SimklAllItemsResponse?,
        anime: SimklAllItemsResponse?,
        playback: List<SimklPlaybackItem>?
    ) {
        val apiKey = Constants.TMDB_API_KEY
        if (apiKey.isBlank()) return

        suspend fun resolveOne(ids: SimklIds, mediaType: MediaType, title: String?, year: Int?) {
            if (ids.tmdb != null) return
            val extKey = externalKey(ids, mediaType)
            if (extKey != null && resolvedExternalIds.containsKey(extKey)) return
            val foundId = runCatching {
                val imdb = ids.imdb?.takeIf { it.isNotBlank() }
                if (imdb != null) {
                    val res = tmdbApi.findByExternalId(imdb, apiKey, "imdb_id")
                    if (mediaType == MediaType.MOVIE) res.movieResults.firstOrNull()?.id
                    else res.tvResults.firstOrNull()?.id
                } else {
                    val tvdb = ids.tvdb?.takeIf { it.isNotBlank() }
                    if (tvdb != null && mediaType == MediaType.TV) {
                        tmdbApi.findByExternalId(tvdb, apiKey, "tvdb_id").tvResults.firstOrNull()?.id
                    } else null
                }
            }.getOrNull()
            if (foundId != null && foundId > 0) {
                if (extKey != null) resolvedExternalIds[extKey] = foundId
                val normTitle = title?.let(::normalizeTitle)?.takeIf { it.isNotBlank() }
                if (normTitle != null) {
                    resolvedExternalIds["${mediaType.name}:title:$normTitle:${year ?: 0}"] = foundId
                }
            }
        }

        // Only resolve items missing TMDB IDs (cap per sync to stay snappy)
        var resolvedAttempts = 0
        val maxAttempts = 20
        movies?.movies?.forEach { item ->
            val m = item.movie ?: return@forEach
            if (m.ids.tmdb == null && resolvedAttempts < maxAttempts) {
                resolvedAttempts++
                resolveOne(m.ids, MediaType.MOVIE, m.title, m.year)
            }
        }
        (shows?.shows.orEmpty() + anime?.anime.orEmpty()).forEach { item ->
            val s = item.show ?: return@forEach
            if (s.ids.tmdb == null && resolvedAttempts < maxAttempts) {
                resolvedAttempts++
                resolveOne(s.ids, MediaType.TV, s.title, s.year)
            }
        }
        playback?.forEach { item ->
            val m = item.movie
            if (m != null && m.ids.tmdb == null && resolvedAttempts < maxAttempts) {
                resolvedAttempts++
                resolveOne(m.ids, MediaType.MOVIE, m.title, m.year)
            }
            val s = item.show ?: item.anime
            if (s != null && s.ids.tmdb == null && resolvedAttempts < maxAttempts) {
                resolvedAttempts++
                resolveOne(s.ids, MediaType.TV, s.title, s.year)
            }
        }
    }

    private fun normalizeTitle(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(DIACRITICS_REGEX, "")
            .lowercase(Locale.US)
            .replace(NON_ALPHA_NUM_REGEX, " ")
            .trim()

    private fun parseTimestamp(value: String?): Long =
        runCatching { if (value.isNullOrBlank()) 0L else Instant.parse(value).toEpochMilli() }.getOrDefault(0L)

    // ========== Read APIs ==========

    fun getWatchedMoviesFromCache(): Set<Int> {
        ensureProfileScope()
        return cachedWatchedMovies.toSet()
    }

    fun getWatchedEpisodesFromCache(): Set<String> {
        ensureProfileScope()
        return cachedWatchedEpisodes.toSet()
    }

    fun isMovieWatchedFromCache(tmdbId: Int): Boolean {
        ensureProfileScope()
        return cachedWatchedMovies.contains(tmdbId)
    }

    fun hasWatchedEpisodesFromCache(showTmdbId: Int): Boolean {
        ensureProfileScope()
        val prefix = episodePrefix(showTmdbId)
        return cachedWatchedEpisodes.any { it.startsWith(prefix) }
    }

    suspend fun getWatchedMovies(): Set<Int> {
        if (!authManager.isConnected()) return emptySet()
        ensureProfileScope()
        return cachedWatchedMovies.toSet()
    }

    suspend fun getWatchedEpisodes(): Set<String> {
        if (!authManager.isConnected()) return emptySet()
        ensureProfileScope()
        return cachedWatchedEpisodes.toSet()
    }

    suspend fun getWatchedEpisodesForShow(showTmdbId: Int): Set<String> {
        if (!authManager.isConnected()) return emptySet()
        ensureProfileScope()
        val prefix = episodePrefix(showTmdbId)
        return cachedWatchedEpisodes.filter { it.startsWith(prefix) }.toSet()
    }

    suspend fun getWatchlistItems(): List<MediaItem> {
        if (!authManager.isConnected()) return emptyList()
        ensureProfileScope()
        syncIfNeeded(force = false)
        return cachedWatchlist.values.sortedByDescending { it.addedAt }
    }

    fun getCachedContinueWatching(): List<ContinueWatchingItem> {
        ensureProfileScope()
        return cachedContinueWatching.values.sortedByDescending { it.updatedAtMs }
    }

    suspend fun getContinueWatching(forceRefresh: Boolean = false): List<ContinueWatchingItem> {
        if (!authManager.isConnected()) return emptyList()
        ensureProfileScope()
        syncIfNeeded(force = forceRefresh)
        return cachedContinueWatching.values
            .filterNot { item ->
                if (item.mediaType == MediaType.MOVIE) {
                    cachedWatchedMovies.contains(item.id)
                } else {
                    val s = item.season
                    val e = item.episode
                    completedShows.contains(item.id) || (s != null && e != null && cachedWatchedEpisodes.contains(episodeKey(item.id, s, e)))
                }
            }
            .sortedByDescending { it.updatedAtMs }
    }

    // ========== Write APIs (optimistic cache + Simkl API) ==========

    suspend fun addToWatchlist(mediaType: MediaType, tmdbId: Int, isAnime: Boolean = false): Boolean {
        val token = authManager.getAccessToken() ?: return false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return false
        ensureProfileScope(token)
        val body = if (mediaType == MediaType.MOVIE) {
            SimklAddToListBody(movies = listOf(SimklAddToListMovie(to = "plantowatch", ids = SimklIds(tmdb = tmdbId))))
        } else {
            SimklAddToListBody(
                shows = listOf(
                    SimklAddToListShow(
                        to = "plantowatch",
                        ids = SimklIds(tmdb = tmdbId),
                        useTvdbAnimeSeasons = if (isAnime) true else null
                    )
                )
            )
        }
        return try {
            val res = simklApi.addToList("Bearer $token", clientId, body)
            if (res.isSuccessful) {
                cachedWatchlist[mediaType to tmdbId] = MediaItem(
                    id = tmdbId,
                    title = "",
                    mediaType = mediaType,
                    addedAt = System.currentTimeMillis()
                )
                lastActivityCheckTime = 0L
                true
            } else {
                AppLogger.e("SimklSyncService", "Failed adding to watchlist: HTTP ${res.code()}")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SimklSyncService", "Error adding to watchlist: ${e.message}")
            false
        }
    }

    suspend fun removeFromWatchlist(mediaType: MediaType, tmdbId: Int, isAnime: Boolean = false): Boolean {
        val token = authManager.getAccessToken() ?: return false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return false
        ensureProfileScope(token)
        val isWatched = if (mediaType == MediaType.MOVIE) {
            cachedWatchedMovies.contains(tmdbId)
        } else {
            cachedWatchedEpisodes.any { it.startsWith(episodePrefix(tmdbId)) }
        }
        return try {
            val res = if (isWatched) {
                val body = if (mediaType == MediaType.MOVIE) {
                    SimklAddToListBody(movies = listOf(SimklAddToListMovie(to = "completed", ids = SimklIds(tmdb = tmdbId))))
                } else {
                    SimklAddToListBody(
                        shows = listOf(
                            SimklAddToListShow(
                                to = "completed",
                                ids = SimklIds(tmdb = tmdbId),
                                useTvdbAnimeSeasons = if (isAnime) true else null
                            )
                        )
                    )
                }
                simklApi.addToList("Bearer $token", clientId, body)
            } else {
                val body = if (mediaType == MediaType.MOVIE) {
                    SimklSyncHistoryBody(movies = listOf(SimklMovieRef(ids = SimklIds(tmdb = tmdbId))))
                } else {
                    SimklSyncHistoryBody(
                        shows = listOf(
                            SimklShowRef(
                                ids = SimklIds(tmdb = tmdbId),
                                useTvdbAnimeSeasons = if (isAnime) true else null
                            )
                        )
                    )
                }
                simklApi.removeFromHistory("Bearer $token", clientId, body)
            }
            if (res.isSuccessful) {
                cachedWatchlist.remove(mediaType to tmdbId)
                lastActivityCheckTime = 0L
                true
            } else {
                AppLogger.e("SimklSyncService", "Failed removing from watchlist: HTTP ${res.code()}")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SimklSyncService", "Error removing from watchlist: ${e.message}")
            false
        }
    }

    suspend fun markWatched(
        mediaType: MediaType,
        tmdbId: Int,
        season: Int? = null,
        episode: Int? = null,
        isAnime: Boolean = false
    ): Boolean {
        val token = authManager.getAccessToken() ?: return false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return false
        ensureProfileScope(token)
        // Optimistic update for instant UI feedback
        val now = System.currentTimeMillis()
        if (mediaType == MediaType.MOVIE) {
            cachedWatchedMovies.add(tmdbId)
            recentCompletions["movie:$tmdbId"] = now
            cachedContinueWatching.remove(MediaType.MOVIE to tmdbId)
        } else if (season != null && episode != null) {
            val key = episodeKey(tmdbId, season, episode)
            cachedWatchedEpisodes.add(key)
            recentCompletions[key] = now
        }
        val body = if (mediaType == MediaType.MOVIE) {
            SimklSyncHistoryBody(movies = listOf(SimklMovieRef(ids = SimklIds(tmdb = tmdbId))))
        } else {
            SimklSyncHistoryBody(
                shows = listOf(
                    SimklShowRef(
                        ids = SimklIds(tmdb = tmdbId),
                        useTvdbAnimeSeasons = if (isAnime) true else null,
                        seasons = if (season != null && episode != null) {
                            listOf(SimklSeasonRef(number = season, episodes = listOf(SimklEpisodeRef(number = episode))))
                        } else null
                    )
                )
            )
        }
        return try {
            val res = simklApi.addToHistory("Bearer $token", clientId, body)
            if (res.isSuccessful) {
                lastActivityCheckTime = 0L
                true
            } else {
                AppLogger.e("SimklSyncService", "Failed marking watched: HTTP ${res.code()}")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SimklSyncService", "Error marking watched: ${e.message}")
            false
        }
    }

    suspend fun markUnwatched(
        mediaType: MediaType,
        tmdbId: Int,
        season: Int? = null,
        episode: Int? = null,
        isAnime: Boolean = false
    ): Boolean {
        val token = authManager.getAccessToken() ?: return false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return false
        ensureProfileScope(token)
        if (mediaType == MediaType.MOVIE) {
            cachedWatchedMovies.remove(tmdbId)
            recentCompletions.remove("movie:$tmdbId")
        } else if (season != null && episode != null) {
            val key = episodeKey(tmdbId, season, episode)
            cachedWatchedEpisodes.remove(key)
            recentCompletions.remove(key)
        }
        return try {
            val res = if (mediaType == MediaType.MOVIE) {
                val body = SimklAddToListBody(
                    movies = listOf(SimklAddToListMovie(to = "plantowatch", ids = SimklIds(tmdb = tmdbId)))
                )
                simklApi.addToList("Bearer $token", clientId, body)
            } else {
                val body = SimklSyncHistoryBody(
                    shows = listOf(
                        SimklShowRef(
                            ids = SimklIds(tmdb = tmdbId),
                            useTvdbAnimeSeasons = if (isAnime) true else null,
                            seasons = if (season != null && episode != null) {
                                listOf(SimklSeasonRef(number = season, episodes = listOf(SimklEpisodeRef(number = episode))))
                            } else null
                        )
                    )
                )
                simklApi.removeFromHistory("Bearer $token", clientId, body)
            }
            if (res.isSuccessful) {
                lastActivityCheckTime = 0L
                true
            } else {
                AppLogger.e("SimklSyncService", "Failed marking unwatched: HTTP ${res.code()}")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SimklSyncService", "Error marking unwatched: ${e.message}")
            false
        }
    }

    suspend fun markSeasonWatched(
        showTmdbId: Int,
        season: Int,
        episodes: List<Int>,
        watched: Boolean,
        isAnime: Boolean = false
    ): Boolean {
        if (episodes.isEmpty()) return true
        val token = authManager.getAccessToken() ?: return false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return false
        ensureProfileScope(token)
        val now = System.currentTimeMillis()
        episodes.forEach { episode ->
            val key = episodeKey(showTmdbId, season, episode)
            if (watched) {
                cachedWatchedEpisodes.add(key)
                recentCompletions[key] = now
            } else {
                cachedWatchedEpisodes.remove(key)
                recentCompletions.remove(key)
            }
        }
        if (!watched) cachedContinueWatching.remove(MediaType.TV to showTmdbId)
        val body = SimklSyncHistoryBody(
            shows = listOf(
                SimklShowRef(
                    ids = SimklIds(tmdb = showTmdbId),
                    useTvdbAnimeSeasons = if (isAnime) true else null,
                    seasons = listOf(
                        SimklSeasonRef(
                            number = season,
                            episodes = episodes.distinct().map { SimklEpisodeRef(number = it) }
                        )
                    )
                )
            )
        )
        return try {
            val res = if (watched) {
                simklApi.addToHistory("Bearer $token", clientId, body)
            } else {
                simklApi.removeFromHistory("Bearer $token", clientId, body)
            }
            if (res.isSuccessful) {
                lastActivityCheckTime = 0L
                true
            } else {
                AppLogger.e("SimklSyncService", "Failed updating season watched=$watched: HTTP ${res.code()}")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SimklSyncService", "Error updating season history: ${e.message}")
            false
        }
    }

    suspend fun dismissContinueWatching(
        mediaType: MediaType,
        tmdbId: Int,
        season: Int? = null,
        episode: Int? = null
    ): Boolean {
        val token = authManager.getAccessToken() ?: return false
        val clientId = authManager.clientId.takeIf { it.isNotBlank() } ?: return false
        ensureProfileScope(token)
        return try {
            val playback = simklApi.getPlayback("Bearer $token", clientId)
            val matches = playback.filter { row ->
                val resolvedId = if (mediaType == MediaType.MOVIE) {
                    row.movie?.let { resolvedTmdbId(it.ids, mediaType, it.title, it.year) }
                } else {
                    (row.show ?: row.anime)?.let { resolvedTmdbId(it.ids, mediaType, it.title, it.year) }
                }
                if (resolvedId != tmdbId) return@filter false
                if (mediaType == MediaType.MOVIE) return@filter true
                val rowEpisode = row.episode ?: return@filter false
                (season == null || rowEpisode.season == season) &&
                    (episode == null || rowEpisode.number == episode)
            }
            val successful = matches.mapNotNull { it.id }.all { id ->
                simklApi.deletePlayback("Bearer $token", clientId, id).isSuccessful
            }
            if (successful) {
                cachedContinueWatching.remove(mediaType to tmdbId)
                lastActivityCheckTime = 0L
            }
            successful
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SimklSyncService", "Error deleting playback: ${e.message}")
            false
        }
    }

    fun clearProfileCaches(deletePersisted: Boolean = false) {
        clearCachedState(deletePersisted = deletePersisted)
    }

    private fun clearCachedState(deletePersisted: Boolean) {
        hasInitialSnapshot = false
        snapshotComplete = false
        lastActivityTimestamp = null
        lastActivityCheckTime = 0L
        lastPlaybackWatermark = null
        lastSyncAttemptTime = Long.MIN_VALUE
        snapshotMovies = null
        snapshotShows = null
        snapshotAnime = null
        snapshotPlayback = null
        cachedWatchedMovies.clear()
        cachedWatchedEpisodes.clear()
        cachedWatchlist.clear()
        cachedContinueWatching.clear()
        completionTimes.clear()
        completedShows.clear()
        recentCompletions.clear()
        resolvedExternalIds.clear()
        if (deletePersisted) {
            activeProfileId?.let { profileId ->
                runCatching { snapshotCacheFile(profileId)?.delete() }
            }
        }
        activeAccountScope = null
    }
}
