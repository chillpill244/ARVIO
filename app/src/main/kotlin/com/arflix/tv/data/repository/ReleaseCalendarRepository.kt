package com.arflix.tv.data.repository

import com.arflix.tv.data.api.TmdbApi
import com.arflix.tv.data.model.CalendarPeriod
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.CalendarReleaseKind
import com.arflix.tv.data.model.CalendarWatched
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.ReleaseCalendarSource
import com.arflix.tv.data.model.calendarReleaseOrder
import com.arflix.tv.data.repository.simkl.SimklAuthManager
import com.arflix.tv.data.repository.simkl.SimklSyncService
import com.arflix.tv.util.Constants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal data class CalendarMergedTitle(
    val media: MediaItem,
    val sourceIds: Set<String>
)

internal data class CalendarLoadSnapshot(
    val entries: List<CalendarRelease>,
    val watched: CalendarWatched,
    val availableSources: List<ReleaseCalendarSource>,
    val warnings: List<String>,
    val isComplete: Boolean
)

@Singleton
class ReleaseCalendarRepository @Inject constructor(
    private val watchlistRepository: WatchlistRepository,
    private val traktRepository: TraktRepository,
    private val simklAuthManager: SimklAuthManager,
    private val simklSyncService: SimklSyncService,
    private val watchHistoryRepository: WatchHistoryRepository,
    private val tmdbApi: TmdbApi,
    private val profileManager: ProfileManager
) {
    private val apiKey = Constants.TMDB_API_KEY
    private val tmdbSemaphore = Semaphore(4)

    private data class CacheEntry(
        val profileId: String,
        val period: CalendarPeriod,
        val snapshot: CalendarLoadSnapshot,
        val timestampMs: Long
    )

    private val periodCache = ConcurrentHashMap<String, CacheEntry>()
    private val CACHE_TTL_MS = 15 * 60 * 1000L

    private fun cacheKey(profileId: String, period: CalendarPeriod): String =
        "$profileId|${period.first}|${period.last}"

    private fun findFreshCoveringCache(profileId: String, period: CalendarPeriod): CalendarLoadSnapshot? {
        val now = System.currentTimeMillis()
        // Exact hit first
        periodCache[cacheKey(profileId, period)]?.let { cached ->
            if (now - cached.timestampMs < CACHE_TTL_MS) return cached.snapshot
        }
        // Superset hit (e.g. Month view or Home Coming Up reusing the unified 6-month snapshot)
        val covering = periodCache.values
            .filter { it.profileId == profileId && now - it.timestampMs < CACHE_TTL_MS }
            .firstOrNull { it.period.first <= period.first && it.period.last >= period.last }
            ?: return null
        return covering.snapshot.copy(
            entries = covering.snapshot.entries.filter { it.date in period }
        )
    }

    fun clearCache() {
        periodCache.clear()
    }

    internal suspend fun loadPeriod(
        period: CalendarPeriod,
        forceRefresh: Boolean = false,
        onProgress: suspend (CalendarLoadSnapshot) -> Unit = {}
    ): CalendarLoadSnapshot = withContext(Dispatchers.IO) {
        val profileId = profileManager.getProfileIdSync().ifBlank { "default" }
        val key = cacheKey(profileId, period)
        if (!forceRefresh) {
            findFreshCoveringCache(profileId, period)?.let { cachedSnapshot ->
                onProgress(cachedSnapshot)
                return@withContext cachedSnapshot
            }
        }

        val warnings = mutableListOf<String>()
        val sourceItems = linkedMapOf<ReleaseCalendarSource, List<MediaItem>>()
        val availableSources = mutableListOf(ReleaseCalendarSource.ALL, ReleaseCalendarSource.LOCAL)

        val traktConnected = runCatching { traktRepository.isAuthenticated.first() }.getOrDefault(false)
        val simklConnected = runCatching { simklAuthManager.isConnected(profileId) }.getOrDefault(false)
        if (traktConnected) availableSources.add(ReleaseCalendarSource.TRAKT)
        if (simklConnected) availableSources.add(ReleaseCalendarSource.SIMKL)

        // Load watchlists + watched state in parallel
        val watchedMovies = mutableSetOf<Int>()
        val watchedEpisodes = mutableSetOf<String>()

        coroutineScope {
            val localJob = async {
                runCatching { watchlistRepository.getWatchlistItems() }
                    .onFailure { warnings.add("Could not read MUVIO watchlist.") }
                    .getOrDefault(emptyList())
            }
            val traktJob = async {
                if (!traktConnected) return@async emptyList()
                runCatching { traktRepository.getWatchlist() }
                    .onFailure { warnings.add("Could not refresh Trakt watchlist.") }
                    .getOrDefault(emptyList())
            }
            val simklJob = async {
                if (!simklConnected) return@async emptyList()
                runCatching { simklSyncService.getWatchlistItems() }
                    .onFailure { warnings.add("Could not refresh SIMKL watchlist.") }
                    .getOrDefault(emptyList())
            }
            val traktWatchedMoviesJob = async {
                if (traktConnected) runCatching { traktRepository.getWatchedMovies() }.getOrDefault(emptySet())
                else runCatching { traktRepository.getWatchedMoviesFromCache() }.getOrDefault(emptySet())
            }
            val traktWatchedEpisodesJob = async {
                if (traktConnected) runCatching { traktRepository.getWatchedEpisodes() }.getOrDefault(emptySet())
                else runCatching { traktRepository.getWatchedEpisodesFromCache() }.getOrDefault(emptySet())
            }
            val simklWatchedMoviesJob = async {
                if (simklConnected) runCatching { simklSyncService.getWatchedMovies() }.getOrDefault(emptySet())
                else emptySet()
            }
            val simklWatchedEpisodesJob = async {
                if (simklConnected) runCatching { simklSyncService.getWatchedEpisodes() }.getOrDefault(emptySet())
                else emptySet()
            }
            // Also include in-progress watching shows (not just watchlisted items!)
            val traktWatchingJob = async {
                if (traktConnected) {
                    runCatching { traktRepository.getContinueWatching(forceRefresh = false) }
                        .getOrDefault(emptyList())
                        .filter { it.mediaType == MediaType.TV }
                        .map { it.toCalendarMediaItem() }
                } else emptyList()
            }
            val simklWatchingJob = async {
                if (simklConnected) {
                    runCatching { simklSyncService.getContinueWatching(forceRefresh = false) }
                        .getOrDefault(emptyList())
                        .filter { it.mediaType == MediaType.TV }
                        .map { it.toCalendarMediaItem() }
                } else emptyList()
            }

            val localHistoryJob = async {
                runCatching { watchHistoryRepository.getContinueWatching() }
                    .getOrDefault(emptyList())
            }
            val localCwJob = async {
                runCatching { traktRepository.getLocalContinueWatching() }
                    .getOrDefault(emptyList())
            }

            val traktWatching = traktWatchingJob.await()
            val simklWatching = simklWatchingJob.await()
            val localHistory = localHistoryJob.await()
            val localCw = localCwJob.await()
            val localHistoryTv = localHistory
                .filter { it.media_type.equals("tv", ignoreCase = true) && it.show_tmdb_id > 0 }
                .map { it.toCalendarMediaItem() }
            val localCwTv = localCw
                .filter { it.mediaType == MediaType.TV && it.id > 0 }
                .map { it.toCalendarMediaItem() }
            sourceItems[ReleaseCalendarSource.LOCAL] = (localJob.await() + localCwTv + localHistoryTv)
                .distinctBy { it.mediaType to it.id }
            if (traktConnected) {
                sourceItems[ReleaseCalendarSource.TRAKT] = (traktJob.await() + traktWatching)
                    .distinctBy { it.mediaType to it.id }
            }
            if (simklConnected) {
                sourceItems[ReleaseCalendarSource.SIMKL] = (simklJob.await() + simklWatching)
                    .distinctBy { it.mediaType to it.id }
            }

            watchedMovies.addAll(traktWatchedMoviesJob.await())
            watchedMovies.addAll(simklWatchedMoviesJob.await())
            watchedEpisodes.addAll(traktWatchedEpisodesJob.await())
            watchedEpisodes.addAll(simklWatchedEpisodesJob.await())
            localHistory.forEach { entry ->
                if (entry.progress >= 0.9f && entry.show_tmdb_id > 0) {
                    if (entry.media_type.equals("movie", ignoreCase = true)) {
                        watchedMovies.add(entry.show_tmdb_id)
                    } else if (entry.season != null && entry.episode != null) {
                        watchedEpisodes.add("show_tmdb:${entry.show_tmdb_id}:${entry.season}:${entry.episode}")
                    }
                }
            }
        }

        val watched = CalendarWatched(movies = watchedMovies, episodes = watchedEpisodes)
        val mergedTitles = mergeWatchlists(sourceItems)

        if (mergedTitles.isEmpty()) {
            val emptySnap = CalendarLoadSnapshot(
                entries = emptyList(),
                watched = watched,
                availableSources = availableSources,
                warnings = warnings,
                isComplete = true
            )
            periodCache[key] = CacheEntry(profileId, period, emptySnap, System.currentTimeMillis())
            onProgress(emptySnap)
            return@withContext emptySnap
        }

        // Emit initial empty-but-known-sources snapshot
        val mutex = Mutex()
        val accumulated = linkedMapOf<String, CalendarRelease>()

        coroutineScope {
            mergedTitles.map { title ->
                async {
                    try {
                        val releases = tmdbSemaphore.withPermit {
                            fetchReleasesForTitle(title, period)
                        }
                        if (releases.isNotEmpty()) {
                            mutex.withLock {
                                releases.forEach { accumulated[it.id] = it }
                                onProgress(
                                    CalendarLoadSnapshot(
                                        entries = accumulated.values.sortedWith(calendarReleaseOrder),
                                        watched = watched,
                                        availableSources = availableSources,
                                        warnings = warnings.toList(),
                                        isComplete = false
                                    )
                                )
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Skip individual title failures so the calendar still renders everything else.
                    }
                }
            }.awaitAll()
        }

        val finalSnap = CalendarLoadSnapshot(
            entries = accumulated.values.sortedWith(calendarReleaseOrder),
            watched = watched,
            availableSources = availableSources,
            warnings = warnings.distinct(),
            isComplete = true
        )
        periodCache[key] = CacheEntry(profileId, period, finalSnap, System.currentTimeMillis())
        onProgress(finalSnap)
        finalSnap
    }

    private fun mergeWatchlists(
        sourceItems: Map<ReleaseCalendarSource, List<MediaItem>>
    ): List<CalendarMergedTitle> {
        val mediaByKey = LinkedHashMap<Pair<MediaType, Int>, MediaItem>()
        val sourcesByKey = LinkedHashMap<Pair<MediaType, Int>, MutableSet<String>>()
        sourceItems.forEach { (source, items) ->
            items.forEach { item ->
                if (item.id <= 0) return@forEach
                val key = item.mediaType to item.id
                if (!mediaByKey.containsKey(key)) mediaByKey[key] = item
                sourcesByKey.getOrPut(key) { linkedSetOf() }.add(source.id)
            }
        }
        return mediaByKey.map { (key, media) ->
            CalendarMergedTitle(media = media, sourceIds = sourcesByKey[key].orEmpty())
        }
    }

    private suspend fun fetchReleasesForTitle(
        title: CalendarMergedTitle,
        period: CalendarPeriod
    ): List<CalendarRelease> {
        val media = title.media
        return if (media.mediaType == MediaType.MOVIE) {
            fetchMovieRelease(title, period)
        } else {
            fetchTvReleases(title, period)
        }
    }

    private suspend fun fetchMovieRelease(
        title: CalendarMergedTitle,
        period: CalendarPeriod
    ): List<CalendarRelease> {
        val details = tmdbApi.getMovieDetails(title.media.id, apiKey)
        val date = parseLocalDate(details.releaseDate) ?: return emptyList()
        if (date !in period) return emptyList()
        val enrichedMedia = title.media.copy(
            title = details.title.ifBlank { title.media.title },
            image = details.posterPath?.let { "${Constants.IMAGE_BASE}$it" } ?: title.media.image,
            backdrop = details.backdropPath?.let { "${Constants.BACKDROP_BASE}$it" } ?: title.media.backdrop,
            releaseDate = details.releaseDate
        )
        return listOf(
            CalendarRelease(
                id = "movie:${enrichedMedia.id}:$date",
                media = enrichedMedia,
                date = date,
                kind = CalendarReleaseKind.MOVIE,
                sourceIds = title.sourceIds,
                runtimeMinutes = details.runtime
            )
        )
    }

    private suspend fun fetchTvReleases(
        title: CalendarMergedTitle,
        period: CalendarPeriod
    ): List<CalendarRelease> {
        val details = tmdbApi.getTvDetails(title.media.id, apiKey)
        // Skip shows that have already ended/canceled well before the period
        val statusLower = details.status.orEmpty().lowercase()
        val candidateSeasons = details.seasons
            .filter { it.seasonNumber >= 1 }
            .sortedByDescending { it.seasonNumber }
            .filter { season ->
                val airDate = parseLocalDate(season.airDate)
                when {
                    airDate != null && airDate in period -> true
                    airDate != null && airDate.isBefore(period.first.minusDays(450)) -> false
                    airDate != null && airDate.isAfter(period.last) -> false
                    else -> statusLower.contains("returning") ||
                        statusLower.contains("production") ||
                        statusLower.contains("planned") ||
                        season.seasonNumber == details.numberOfSeasons
                }
            }
            .take(3)
        if (candidateSeasons.isEmpty()) return emptyList()

        val enrichedMedia = title.media.copy(
            title = details.name.ifBlank { title.media.title },
            image = details.posterPath?.let { "${Constants.IMAGE_BASE}$it" } ?: title.media.image,
            backdrop = details.backdropPath?.let { "${Constants.BACKDROP_BASE}$it" } ?: title.media.backdrop
        )

        val out = mutableListOf<CalendarRelease>()
        candidateSeasons.forEach { seasonRef ->
            val season = runCatching {
                tmdbApi.getTvSeason(enrichedMedia.id, seasonRef.seasonNumber, apiKey)
            }.getOrNull() ?: return@forEach
            val sortedEpisodes = season.episodes.sortedBy { it.episodeNumber }
            sortedEpisodes.forEachIndexed { idx, ep ->
                val date = parseLocalDate(ep.airDate) ?: return@forEach
                if (date !in period) return@forEach
                val prev = if (idx > 0) {
                    val p = sortedEpisodes[idx - 1]
                    p.seasonNumber to p.episodeNumber
                } else null
                out.add(
                    CalendarRelease(
                        id = "tv:${enrichedMedia.id}:s${ep.seasonNumber}e${ep.episodeNumber}",
                        media = enrichedMedia,
                        date = date,
                        kind = CalendarReleaseKind.EPISODE,
                        seasonNumber = ep.seasonNumber,
                        episodeNumber = ep.episodeNumber,
                        episodeTitle = ep.name.takeIf { it.isNotBlank() },
                        stillUrl = ep.stillPath?.let { "${Constants.BACKDROP_BASE}$it" },
                        sourceIds = title.sourceIds,
                        runtimeMinutes = ep.runtime,
                        previousEpisode = prev
                    )
                )
            }
        }
        return out
    }

    private fun WatchHistoryEntry.toCalendarMediaItem(): MediaItem = MediaItem(
        id = show_tmdb_id,
        title = title.orEmpty().ifBlank { "Show $show_tmdb_id" },
        overview = "",
        mediaType = if (media_type.equals("movie", ignoreCase = true)) MediaType.MOVIE else MediaType.TV,
        image = poster_path.orEmpty().let { raw ->
            when {
                raw.isBlank() -> ""
                raw.startsWith("http") -> raw
                else -> "${Constants.IMAGE_BASE}$raw"
            }
        },
        backdrop = backdrop_path?.let { raw ->
            when {
                raw.isBlank() -> null
                raw.startsWith("http") -> raw
                else -> "${Constants.BACKDROP_BASE}$raw"
            }
        }
    )

    private fun ContinueWatchingItem.toCalendarMediaItem(): MediaItem = MediaItem(
        id = id,
        title = title,
        overview = overview,
        mediaType = mediaType,
        image = posterPath.orEmpty(),
        backdrop = backdropPath,
        year = year,
        releaseDate = releaseDate.takeIf { it.isNotBlank() }
    )

    private fun parseLocalDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        return runCatching { LocalDate.parse(raw.trim().take(10)) }.getOrNull()
    }
}
