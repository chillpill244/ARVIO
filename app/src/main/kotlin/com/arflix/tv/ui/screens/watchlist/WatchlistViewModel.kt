package com.arflix.tv.ui.screens.watchlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arflix.tv.data.api.TmdbApi
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.data.model.MediaType.MOVIE
import com.arflix.tv.data.model.MediaType.TV
import com.arflix.tv.data.repository.CloudSyncRepository
import com.arflix.tv.data.repository.MediaRepository
import com.arflix.tv.data.repository.TraktRepository
import com.arflix.tv.data.repository.WatchlistRepository
import com.arflix.tv.data.repository.simkl.SimklAuthManager
import com.arflix.tv.data.repository.simkl.SimklSyncService
import com.arflix.tv.util.AppLogger
import com.arflix.tv.util.Constants
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import javax.inject.Inject

enum class ToastType {
    SUCCESS, ERROR, INFO
}

data class WatchlistUiState(
    val isLoading: Boolean = true,
    val movies: List<MediaItem> = emptyList(),
    val series: List<MediaItem> = emptyList(),
    val error: String? = null,
    val toastMessage: String? = null,
    val toastType: ToastType = ToastType.INFO,
    // Nuvio-style display, filter, and sort state
    val layoutMode: WatchlistLayoutMode = WatchlistLayoutMode.GRID,
    val typeFilter: WatchlistTypeFilter = WatchlistTypeFilter.ALL,
    val sortOption: WatchlistSortOption = WatchlistSortOption.DEFAULT,
    val watchedFilter: WatchlistWatchedFilter = WatchlistWatchedFilter.ALL,
    val selectedSourceId: String = WatchlistSourceFilter.ALL.id,
    val selectedGenre: String? = null,
    val selectedYear: String? = null,
    val searchQuery: String = "",
    // Metadata & source tracking
    val availableSources: List<WatchlistSourceFilter> = listOf(WatchlistSourceFilter.ALL, WatchlistSourceFilter.LOCAL),
    val itemSources: Map<String, Set<String>> = emptyMap(),
    val watchedMovieIds: Set<Int> = emptySet(),
    val watchedShowIds: Set<Int> = emptySet(),
    val genreIdsByKey: Map<String, List<Int>> = emptyMap(),
    val yearByKey: Map<String, String> = emptyMap(),
    val ratingByKey: Map<String, String> = emptyMap()
) {
    val isEmpty: Boolean get() = movies.isEmpty() && series.isEmpty()
    val allItems: List<MediaItem> get() = movies + series

    val hasActiveFilter: Boolean
        get() = typeFilter != WatchlistTypeFilter.ALL ||
            watchedFilter != WatchlistWatchedFilter.ALL ||
            selectedSourceId != WatchlistSourceFilter.ALL.id ||
            selectedGenre != null ||
            selectedYear != null ||
            searchQuery.isNotBlank()

    val activeFilterCount: Int
        get() = listOf(
            typeFilter != WatchlistTypeFilter.ALL,
            watchedFilter != WatchlistWatchedFilter.ALL,
            selectedSourceId != WatchlistSourceFilter.ALL.id,
            selectedGenre != null,
            selectedYear != null
        ).count { it }

    fun isItemWatched(item: MediaItem): Boolean =
        item.isWatched || if (item.mediaType == MOVIE) {
            item.id in watchedMovieIds
        } else {
            item.id in watchedShowIds
        }

    private val sourceFilteredItems: List<MediaItem>
        get() {
            val query = searchQuery.trim().lowercase(Locale.ROOT)
            return allItems.filter { item ->
                val key = watchlistItemKey(item)
                val matchesSource = selectedSourceId == WatchlistSourceFilter.ALL.id ||
                    selectedSourceId in itemSources[key].orEmpty()
                val matchesQuery = query.isEmpty() || item.title.lowercase(Locale.ROOT).contains(query)
                matchesSource && matchesQuery
            }
        }

    private val typeAndSourceItems: List<MediaItem>
        get() = sourceFilteredItems.filter { item ->
            when (typeFilter) {
                WatchlistTypeFilter.ALL -> true
                WatchlistTypeFilter.MOVIE -> item.mediaType == MOVIE
                WatchlistTypeFilter.TV -> item.mediaType == TV
            }
        }

    val filteredItems: List<MediaItem>
        get() {
            val filtered = typeAndSourceItems.filter { item ->
                val matchesGenre = selectedGenre == null ||
                    selectedGenre in watchlistItemGenres(item, genreIdsByKey)
                val matchesYear = selectedYear == null ||
                    watchlistReleaseYear(item, yearByKey) == selectedYear
                val matchesWatched = when (watchedFilter) {
                    WatchlistWatchedFilter.ALL -> true
                    WatchlistWatchedFilter.WATCHED -> isItemWatched(item)
                    WatchlistWatchedFilter.UNWATCHED -> !isItemWatched(item)
                }
                matchesGenre && matchesYear && matchesWatched
            }
            val ratingEnriched = if (sortOption == WatchlistSortOption.RATING_DESC && ratingByKey.isNotEmpty()) {
                filtered.map { item ->
                    if (item.tmdbRating.isBlank() && item.imdbRating.isBlank()) {
                        val r = ratingByKey[watchlistItemKey(item)]
                        if (!r.isNullOrBlank()) item.copy(tmdbRating = r) else item
                    } else item
                }
            } else filtered
            return sortWatchlistItems(ratingEnriched, sortOption, yearByKey)
        }

    val filteredMovies: List<MediaItem> get() = filteredItems.filter { it.mediaType == MOVIE }
    val filteredSeries: List<MediaItem> get() = filteredItems.filter { it.mediaType == TV }

    val sourceOptions: List<WatchlistFilterOption>
        get() = availableSources.map { src ->
            val count = if (src == WatchlistSourceFilter.ALL) {
                allItems.size
            } else {
                allItems.count { src.id in itemSources[watchlistItemKey(it)].orEmpty() }
            }
            WatchlistFilterOption(src.id, src.label, count)
        }

    val genreOptions: List<WatchlistFilterOption>
        get() {
            val counts = mutableMapOf<String, Int>()
            typeAndSourceItems.forEach { item ->
                watchlistItemGenres(item, genreIdsByKey).forEach { name ->
                    counts[name] = (counts[name] ?: 0) + 1
                }
            }
            return counts.entries
                .sortedBy { it.key.lowercase(Locale.ROOT) }
                .map { WatchlistFilterOption(it.key, it.key, it.value) }
        }

    val yearOptions: List<WatchlistFilterOption>
        get() {
            val counts = mutableMapOf<String, Int>()
            typeAndSourceItems.forEach { item ->
                watchlistReleaseYear(item, yearByKey)?.let { y ->
                    counts[y] = (counts[y] ?: 0) + 1
                }
            }
            return counts.entries
                .sortedByDescending { it.key }
                .map { WatchlistFilterOption(it.key, it.key, it.value) }
        }
}

@HiltViewModel
class WatchlistViewModel @Inject constructor(
    private val watchlistRepository: WatchlistRepository,
    private val cloudSyncRepository: CloudSyncRepository,
    private val traktRepository: TraktRepository,
    private val mediaRepository: MediaRepository,
    private val simklAuthManager: SimklAuthManager,
    private val simklSyncService: SimklSyncService,
    private val tmdbApi: TmdbApi
) : ViewModel() {
    private val _uiState = MutableStateFlow(WatchlistUiState())
    val uiState: StateFlow<WatchlistUiState> = _uiState.asStateFlow()

    private val _logoUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val logoUrls: StateFlow<Map<String, String>> = _logoUrls.asStateFlow()
    private var traktSyncInFlight = false
    private var enrichJob: Job? = null
    private val enrichSemaphore = Semaphore(4)
    private val attemptedEnrichKeys = HashSet<String>()

    private fun watchlistDiagnosticContext(
        phase: String,
        extra: Map<String, String> = emptyMap()
    ): Map<String, String> = mutableMapOf(
        "error_area" to "Watchlist",
        "watchlist_phase" to phase,
        "visible_count" to _uiState.value.allItems.size.toString()
    ).apply { putAll(extra) }

    private fun List<MediaItem>.watchlistDisplayOrder(): List<MediaItem> = sortedWith(
        compareBy<MediaItem> { it.sourceOrder }
            .thenByDescending { it.addedAt }
    )

    private fun updateItems(
        items: List<MediaItem>,
        isLoading: Boolean = false,
        error: String? = null,
        sourceUpdates: Map<String, Set<String>>? = null,
        availableSources: List<WatchlistSourceFilter>? = null
    ) {
        _uiState.update { current ->
            val nextSources = if (sourceUpdates != null) {
                current.itemSources + sourceUpdates
            } else current.itemSources
            current.copy(
                isLoading = isLoading,
                movies = items.filter { it.mediaType == MOVIE },
                series = items.filter { it.mediaType == TV },
                error = error,
                itemSources = nextSources,
                availableSources = availableSources ?: current.availableSources
            )
        }
        refreshWatchedCache()
        enrichMissingMetadata(items)
    }

    init {
        observeWatchlistChanges()
        loadWatchlistInstant()
    }

    // ── Filter / Sort / Layout actions ──

    fun setLayoutMode(mode: WatchlistLayoutMode) {
        _uiState.update { it.copy(layoutMode = mode) }
    }

    fun toggleLayoutMode() {
        _uiState.update {
            it.copy(layoutMode = if (it.layoutMode == WatchlistLayoutMode.GRID) WatchlistLayoutMode.ROWS else WatchlistLayoutMode.GRID)
        }
    }

    fun setTypeFilter(type: WatchlistTypeFilter) {
        _uiState.update { it.copy(typeFilter = type) }
    }

    fun setSortOption(sort: WatchlistSortOption) {
        _uiState.update { it.copy(sortOption = sort) }
    }

    fun setWatchedFilter(filter: WatchlistWatchedFilter) {
        _uiState.update { it.copy(watchedFilter = filter) }
    }

    fun setSourceFilter(sourceId: String) {
        _uiState.update { it.copy(selectedSourceId = sourceId) }
    }

    fun setGenreFilter(genre: String?) {
        _uiState.update { it.copy(selectedGenre = genre) }
    }

    fun setYearFilter(year: String?) {
        _uiState.update { it.copy(selectedYear = year) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                typeFilter = WatchlistTypeFilter.ALL,
                watchedFilter = WatchlistWatchedFilter.ALL,
                selectedSourceId = WatchlistSourceFilter.ALL.id,
                selectedGenre = null,
                selectedYear = null,
                searchQuery = ""
            )
        }
    }

    private fun refreshWatchedCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val traktMovies = runCatching { traktRepository.getWatchedMoviesFromCache() }.getOrDefault(emptySet())
            val traktEpisodes = runCatching { traktRepository.getWatchedEpisodesFromCache() }.getOrDefault(emptySet())
            val simklMovies = runCatching { simklSyncService.getWatchedMoviesFromCache() }.getOrDefault(emptySet())
            val simklEpisodes = runCatching { simklSyncService.getWatchedEpisodesFromCache() }.getOrDefault(emptySet())

            val watchedShows = buildSet {
                (traktEpisodes + simklEpisodes).forEach { key ->
                    // format: "show_tmdb:<id>:<season>:<episode>"
                    val parts = key.split(':')
                    if (parts.size >= 2) parts[1].toIntOrNull()?.let(::add)
                }
            }
            _uiState.update {
                it.copy(
                    watchedMovieIds = traktMovies + simklMovies,
                    watchedShowIds = watchedShows
                )
            }
        }
    }

    private fun enrichMissingMetadata(items: List<MediaItem>) {
        val pending = items.filter { item ->
            val key = watchlistItemKey(item)
            if (key in attemptedEnrichKeys) return@filter false
            val missingGenres = item.genreIds.isEmpty() && key !in _uiState.value.genreIdsByKey
            val missingYear = item.year.isBlank() && item.releaseDate.isNullOrBlank() && key !in _uiState.value.yearByKey
            missingGenres || missingYear
        }
        if (pending.isEmpty()) return
        pending.forEach { attemptedEnrichKeys.add(watchlistItemKey(it)) }

        enrichJob?.cancel()
        enrichJob = viewModelScope.launch(Dispatchers.IO) {
            val apiKey = Constants.TMDB_API_KEY
            val newGenres = mutableMapOf<String, List<Int>>()
            val newYears = mutableMapOf<String, String>()
            val newRatings = mutableMapOf<String, String>()

            coroutineScope {
                pending.take(80).map { item ->
                    async {
                        enrichSemaphore.withPermit {
                            val key = watchlistItemKey(item)
                            if (item.mediaType == MOVIE) {
                                runCatching { tmdbApi.getMovieDetails(item.id, apiKey) }.getOrNull()?.let { d ->
                                    val gIds = d.genres.map { it.id }
                                    val year = d.releaseDate?.take(4).orEmpty()
                                    val rating = if (d.voteAverage > 0f) String.format(Locale.US, "%.1f", d.voteAverage) else ""
                                    synchronized(newGenres) {
                                        if (gIds.isNotEmpty()) newGenres[key] = gIds
                                        if (year.isNotBlank()) newYears[key] = year
                                        if (rating.isNotBlank()) newRatings[key] = rating
                                    }
                                }
                            } else {
                                runCatching { tmdbApi.getTvDetails(item.id, apiKey) }.getOrNull()?.let { d ->
                                    val gIds = d.genres.map { it.id }
                                    val year = d.firstAirDate?.take(4).orEmpty()
                                    val rating = if (d.voteAverage > 0f) String.format(Locale.US, "%.1f", d.voteAverage) else ""
                                    synchronized(newGenres) {
                                        if (gIds.isNotEmpty()) newGenres[key] = gIds
                                        if (year.isNotBlank()) newYears[key] = year
                                        if (rating.isNotBlank()) newRatings[key] = rating
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()
            }

            if (newGenres.isNotEmpty() || newYears.isNotEmpty() || newRatings.isNotEmpty()) {
                _uiState.update { current ->
                    current.copy(
                        genreIdsByKey = current.genreIdsByKey + newGenres,
                        yearByKey = current.yearByKey + newYears,
                        ratingByKey = current.ratingByKey + newRatings
                    )
                }
            }
        }
    }

    private fun buildSourceTagMap(
        localItems: List<MediaItem>,
        traktItems: List<MediaItem>,
        simklItems: List<MediaItem>
    ): Map<String, Set<String>> {
        val map = mutableMapOf<String, MutableSet<String>>()
        localItems.forEach { map.getOrPut(watchlistItemKey(it)) { linkedSetOf() }.add(WatchlistSourceFilter.LOCAL.id) }
        traktItems.forEach { map.getOrPut(watchlistItemKey(it)) { linkedSetOf() }.add(WatchlistSourceFilter.TRAKT.id) }
        simklItems.forEach { map.getOrPut(watchlistItemKey(it)) { linkedSetOf() }.add(WatchlistSourceFilter.SIMKL.id) }
        return map
    }

    private fun availableSourcesList(traktConnected: Boolean, simklConnected: Boolean): List<WatchlistSourceFilter> = buildList {
        add(WatchlistSourceFilter.ALL)
        add(WatchlistSourceFilter.LOCAL)
        if (traktConnected) add(WatchlistSourceFilter.TRAKT)
        if (simklConnected) add(WatchlistSourceFilter.SIMKL)
    }

    private fun observeWatchlistChanges() {
        viewModelScope.launch {
            watchlistRepository.watchlistItems.collect { items ->
                if (traktSyncInFlight) return@collect
                val current = _uiState.value
                if (items.isNotEmpty() || (!current.isLoading && current.isEmpty)) {
                    val orderedItems = items.watchlistDisplayOrder()
                    updateItems(
                        items = orderedItems,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(orderedItems, emptyList(), emptyList())
                    )
                    fetchLogos(orderedItems)
                }
            }
        }
    }

    private fun fetchLogos(items: List<MediaItem>) {
        viewModelScope.launch {
            val currentLogos = _logoUrls.value.toMutableMap()
            for (item in items) {
                val key = "${item.mediaType}_${item.id}"
                if (key in currentLogos) continue
                val url = runCatching { mediaRepository.getLogoUrl(item.mediaType, item.id) }.getOrNull()
                if (url != null) {
                    currentLogos[key] = url
                    _logoUrls.value = currentLogos.toMap()
                }
            }
        }
    }

    private fun loadWatchlistInstant() {
        viewModelScope.launch {
            if (watchlistRepository.getCachedItems().isEmpty()) {
                runCatching { cloudSyncRepository.pullFromCloud() }
                    .onFailure { error ->
                        AppLogger.recordException(
                            throwable = error,
                            context = watchlistDiagnosticContext("startup_cloud_pull")
                        )
                    }
            }
            val traktConnected = runCatching { traktRepository.hasTrakt() }.getOrDefault(false)
            if (traktConnected) {
                val cachedItems = (watchlistRepository.getCachedItems().ifEmpty {
                    watchlistRepository.getWatchlistItems()
                }).watchlistDisplayOrder()
                updateItems(cachedItems, isLoading = cachedItems.isEmpty())
                if (cachedItems.isNotEmpty()) fetchLogos(cachedItems)
            } else {
                val cachedItems = watchlistRepository.getCachedItems()
                if (cachedItems.isNotEmpty()) {
                    updateItems(
                        items = cachedItems,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(cachedItems, emptyList(), emptyList())
                    )
                } else {
                    _uiState.update { it.copy(isLoading = true) }
                }
            }

            try {
                val syncedFromTrakt = syncTraktWatchlistSuspend()
                val simklConnected = runCatching { simklAuthManager.isConnected() }.getOrDefault(false)
                val simklItems = if (simklConnected) {
                    runCatching { simklSyncService.getWatchlistItems() }.getOrDefault(emptyList())
                } else emptyList()
                val sourcesList = availableSourcesList(traktConnected, simklConnected)
                val localItems = if (!traktConnected) watchlistRepository.getWatchlistItems() else emptyList()

                if (!syncedFromTrakt && !traktConnected && !simklConnected) {
                    val items = localItems.watchlistDisplayOrder()
                    updateItems(
                        items = items,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(items, emptyList(), emptyList()),
                        availableSources = sourcesList
                    )
                } else if (!syncedFromTrakt && traktConnected && simklItems.isEmpty()) {
                    showLocalWatchlistOrError("Failed to load Trakt watchlist", sourcesList)
                } else if (simklItems.isNotEmpty()) {
                    val existing = if (syncedFromTrakt || !traktConnected) {
                        watchlistRepository.getWatchlistItems()
                    } else emptyList()
                    val merged = (existing + simklItems)
                        .distinctBy { "${it.mediaType}:${it.id}" }
                        .watchlistDisplayOrder()
                    updateItems(
                        items = merged,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(
                            localItems = if (!traktConnected) existing else emptyList(),
                            traktItems = if (traktConnected) existing else emptyList(),
                            simklItems = simklItems
                        ),
                        availableSources = sourcesList
                    )
                    fetchLogos(merged)
                } else {
                    _uiState.update { it.copy(availableSources = sourcesList) }
                }
            } catch (e: Exception) {
                AppLogger.recordException(
                    throwable = e,
                    context = watchlistDiagnosticContext(
                        phase = "load_instant",
                        extra = mapOf("trakt_connected" to traktConnected.toString())
                    )
                )
                if (traktConnected) {
                    showLocalWatchlistOrError(e.message ?: "Failed to load Trakt watchlist")
                } else if (_uiState.value.isEmpty) {
                    _uiState.update { it.copy(isLoading = false, error = e.message) }
                } else {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = it.isEmpty) }
            try {
                val syncedFromTrakt = syncTraktWatchlistSuspend()
                val traktConnected = runCatching { traktRepository.hasTrakt() }.getOrDefault(false)
                val simklConnected = runCatching { simklAuthManager.isConnected() }.getOrDefault(false)
                val simklItems = if (simklConnected) {
                    runCatching { simklSyncService.getWatchlistItems() }.getOrDefault(emptyList())
                } else emptyList()
                val sourcesList = availableSourcesList(traktConnected, simklConnected)
                if (!syncedFromTrakt && !traktConnected && !simklConnected) {
                    val items = watchlistRepository.refreshWatchlistItems().watchlistDisplayOrder()
                    updateItems(
                        items = items,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(items, emptyList(), emptyList()),
                        availableSources = sourcesList
                    )
                } else if (!syncedFromTrakt && traktConnected && simklItems.isEmpty()) {
                    showLocalWatchlistOrError("Failed to load Trakt watchlist", sourcesList)
                } else if (simklItems.isNotEmpty()) {
                    val existing = watchlistRepository.getWatchlistItems()
                    val merged = (existing + simklItems)
                        .distinctBy { "${it.mediaType}:${it.id}" }
                        .watchlistDisplayOrder()
                    updateItems(
                        items = merged,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(
                            localItems = if (!traktConnected) existing else emptyList(),
                            traktItems = if (traktConnected) existing else emptyList(),
                            simklItems = simklItems
                        ),
                        availableSources = sourcesList
                    )
                    fetchLogos(merged)
                } else {
                    _uiState.update { it.copy(isLoading = false, availableSources = sourcesList) }
                }
            } catch (e: Exception) {
                AppLogger.recordException(
                    throwable = e,
                    context = watchlistDiagnosticContext("refresh")
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        toastMessage = "Failed to refresh",
                        toastType = ToastType.ERROR
                    )
                }
            }
        }
    }

    private suspend fun showLocalWatchlistOrError(
        message: String,
        availableSources: List<WatchlistSourceFilter>? = null
    ) {
        val cachedItems = watchlistRepository.getWatchlistItems().watchlistDisplayOrder()
        if (cachedItems.isNotEmpty()) {
            updateItems(cachedItems, isLoading = false, availableSources = availableSources)
            fetchLogos(cachedItems)
        } else {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    movies = emptyList(),
                    series = emptyList(),
                    error = message,
                    availableSources = availableSources ?: it.availableSources
                )
            }
        }
    }

    fun removeFromWatchlist(item: MediaItem) {
        viewModelScope.launch {
            try {
                val traktConnected = runCatching { traktRepository.hasTrakt() }.getOrDefault(false)
                val simklConnected = runCatching { simklAuthManager.isConnected() }.getOrDefault(false)
                if (traktConnected && !traktRepository.removeFromWatchlist(item.mediaType, item.id)) {
                    throw IllegalStateException("Failed to remove from Trakt watchlist")
                }
                if (simklConnected) {
                    runCatching { simklSyncService.removeFromWatchlist(item.mediaType, item.id) }
                }

                watchlistRepository.removeFromWatchlist(item.mediaType, item.id)

                _uiState.update { current ->
                    current.copy(
                        movies = current.movies.filter { it.id != item.id || it.mediaType != item.mediaType },
                        series = current.series.filter { it.id != item.id || it.mediaType != item.mediaType },
                        toastMessage = "Removed from watchlist",
                        toastType = ToastType.SUCCESS
                    )
                }
                runCatching { cloudSyncRepository.pushToCloud() }
                    .onFailure { error ->
                        AppLogger.recordException(
                            throwable = error,
                            context = watchlistDiagnosticContext("remove_cloud_push")
                        )
                    }
            } catch (e: Exception) {
                AppLogger.recordException(
                    throwable = e,
                    context = watchlistDiagnosticContext(
                        phase = "remove",
                        extra = mapOf("media_type" to item.mediaType.name.lowercase())
                    )
                )
                _uiState.update {
                    it.copy(
                        toastMessage = "Failed to remove from watchlist",
                        toastType = ToastType.ERROR
                    )
                }
            }
        }
    }

    private suspend fun syncTraktWatchlistSuspend(): Boolean {
        if (traktSyncInFlight) return true
        traktSyncInFlight = true
        return try {
            val (hasTraktAuth, syncResult) = traktRepository.getWatchlistSyncResultWithAuthState()
            if (!hasTraktAuth) {
                AppLogger.breadcrumb(
                    tag = "Watchlist",
                    message = "trakt_sync_no_auth",
                    severity = "info"
                )
                false
            } else {
                val traktItems = syncResult?.items.orEmpty()
                val rawCount = syncResult?.rawCount ?: 0
                AppLogger.breadcrumb(
                    tag = "Watchlist",
                    message = "trakt_sync_result raw=$rawCount hydrated=${traktItems.size}",
                    severity = "info"
                )
                if (traktItems.isNotEmpty()) {
                    watchlistRepository.clearWatchlistCache()
                    val orderedTraktItems = traktItems.watchlistDisplayOrder()
                    updateItems(
                        items = orderedTraktItems,
                        isLoading = false,
                        sourceUpdates = buildSourceTagMap(emptyList(), orderedTraktItems, emptyList())
                    )
                    fetchLogos(orderedTraktItems)

                    watchlistRepository.syncFromTraktOrder(orderedTraktItems)
                    runCatching { cloudSyncRepository.pushToCloud() }
                        .onFailure { error ->
                            AppLogger.recordException(
                                throwable = error,
                                context = watchlistDiagnosticContext(
                                    phase = "trakt_sync_cloud_push",
                                    extra = mapOf(
                                        "raw_count" to rawCount.toString(),
                                        "hydrated_count" to orderedTraktItems.size.toString()
                                    )
                                )
                            )
                        }
                } else if (rawCount == 0) {
                    val cachedItems = (watchlistRepository.getCachedItems().ifEmpty {
                        watchlistRepository.getWatchlistItems()
                    }).watchlistDisplayOrder()
                    updateItems(cachedItems, isLoading = false)
                    if (cachedItems.isNotEmpty()) fetchLogos(cachedItems)
                } else {
                    AppLogger.recordException(
                        throwable = IllegalStateException("Trakt watchlist hydrated zero items"),
                        context = watchlistDiagnosticContext(
                            phase = "trakt_hydration_empty",
                            extra = mapOf(
                                "raw_count" to rawCount.toString(),
                                "cached_count" to watchlistRepository.getCachedItems().size.toString()
                            )
                        )
                    )
                    val cachedItems = watchlistRepository.getWatchlistItems().watchlistDisplayOrder()
                    updateItems(cachedItems, isLoading = false)
                    fetchLogos(cachedItems)
                }
                true
            }
        } catch (error: Exception) {
            AppLogger.recordException(
                throwable = error,
                context = watchlistDiagnosticContext("trakt_sync")
            )
            false
        } finally {
            traktSyncInFlight = false
        }
    }

    fun dismissToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }
}
