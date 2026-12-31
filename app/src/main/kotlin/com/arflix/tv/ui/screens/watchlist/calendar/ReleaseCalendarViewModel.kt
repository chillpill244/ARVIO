package com.arflix.tv.ui.screens.watchlist.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arflix.tv.data.model.CalendarAgenda
import com.arflix.tv.data.model.CalendarDaySection
import com.arflix.tv.data.model.CalendarPeriod
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.CalendarWatched
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.ReleaseCalendarSource
import com.arflix.tv.data.model.asPeriod
import com.arflix.tv.data.model.calendarAgenda
import com.arflix.tv.data.model.calendarFocusDayIndex
import com.arflix.tv.data.model.calendarTimelineDays
import com.arflix.tv.data.model.calendarUnifiedPeriod
import com.arflix.tv.data.repository.CalendarReminderRepository
import com.arflix.tv.data.repository.ReleaseCalendarRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

enum class CalendarView { UPCOMING, MONTH }

data class ReleaseCalendarUiState(
    val view: CalendarView = CalendarView.UPCOMING,
    val today: LocalDate = LocalDate.now(),
    val month: YearMonth = YearMonth.now(),
    val selectedDate: LocalDate = LocalDate.now(),
    val sources: List<ReleaseCalendarSource> = listOf(ReleaseCalendarSource.ALL, ReleaseCalendarSource.LOCAL),
    val selectedSourceId: String = ReleaseCalendarSource.ALL.id,
    val typeFilter: MediaType? = null,
    val hideWatched: Boolean = false,
    val allEntries: List<CalendarRelease> = emptyList(),
    val extraMonthEntries: Map<YearMonth, List<CalendarRelease>> = emptyMap(),
    val loadedWindow: CalendarPeriod? = null,
    val watched: CalendarWatched = CalendarWatched(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val warnings: List<String> = emptyList(),
    val hasLoadedOnce: Boolean = false,
    val followedKeys: Set<String> = emptySet()
) {
    val hasFilter: Boolean
        get() = selectedSourceId != ReleaseCalendarSource.ALL.id || typeFilter != null || hideWatched

    private val mergedEntries: List<CalendarRelease>
        get() {
            if (extraMonthEntries.isEmpty()) return allEntries
            val map = LinkedHashMap<String, CalendarRelease>(allEntries.size + 32)
            allEntries.forEach { map[it.id] = it }
            extraMonthEntries.values.forEach { list -> list.forEach { map[it.id] = it } }
            return map.values.toList()
        }

    private fun applyFilters(entries: List<CalendarRelease>): List<CalendarRelease> = entries.filter { release ->
        val matchesSource = selectedSourceId == ReleaseCalendarSource.ALL.id || selectedSourceId in release.sourceIds
        val matchesType = typeFilter == null || release.media.mediaType == typeFilter
        val matchesWatched = !hideWatched || !watched.isWatched(release)
        matchesSource && matchesType && matchesWatched
    }

    val filteredAllEntries: List<CalendarRelease>
        get() = applyFilters(mergedEntries)

    val allEntriesByDate: Map<LocalDate, List<CalendarRelease>>
        get() = filteredAllEntries.groupBy { it.date }

    val timelineDays: List<CalendarDaySection>
        get() = calendarTimelineDays(
            entries = applyFilters(allEntries),
            watched = watched,
            today = today,
            hideWatched = hideWatched
        )

    val focusDayIndex: Int
        get() = calendarFocusDayIndex(timelineDays, today)

    val agenda: CalendarAgenda
        get() = calendarAgenda(
            entries = applyFilters(allEntries),
            watched = watched,
            today = today,
            hideWatched = hideWatched
        )

    val filteredMonthEntries: List<CalendarRelease>
        get() = filteredAllEntries.filter { YearMonth.from(it.date) == month }

    val monthEntriesByDate: Map<LocalDate, List<CalendarRelease>>
        get() = allEntriesByDate

    val firstMonth: YearMonth
        get() = YearMonth.from(today).minusMonths(1)

    val lastMonth: YearMonth
        get() {
            val defaultMax = YearMonth.from(today).plusMonths(4)
            val latestData = mergedEntries.maxOfOrNull { YearMonth.from(it.date) }
            return if (latestData != null && latestData > defaultMax) latestData else defaultMax
        }

    val sourceCounts: Map<String, Int>
        get() {
            val base = (if (view == CalendarView.UPCOMING) allEntries else mergedEntries.filter { YearMonth.from(it.date) == month })
                .filter { typeFilter == null || it.media.mediaType == typeFilter }
                .filter { !hideWatched || !watched.isWatched(it) }
            val counts = mutableMapOf<String, Int>()
            counts[ReleaseCalendarSource.ALL.id] = base.size
            sources.filter { it != ReleaseCalendarSource.ALL }.forEach { src ->
                counts[src.id] = base.count { src.id in it.sourceIds }
            }
            return counts
        }
}

@HiltViewModel
class ReleaseCalendarViewModel @Inject constructor(
    private val calendarRepository: ReleaseCalendarRepository,
    private val reminderRepository: CalendarReminderRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(ReleaseCalendarUiState())
    val uiState: StateFlow<ReleaseCalendarUiState> = _uiState.asStateFlow()

    private var unifiedJob: Job? = null
    private var monthJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching { reminderRepository.getFollowedKeys() }.getOrNull()?.let { keys ->
                _uiState.update { it.copy(followedKeys = keys) }
            }
        }
    }

    fun isFollowed(mediaType: MediaType, mediaId: Int): Boolean =
        reminderRepository.titleKey(mediaType, mediaId) in _uiState.value.followedKeys

    fun toggleReminder(release: CalendarRelease) {
        viewModelScope.launch {
            val state = _uiState.value
            val allKnown = (state.allEntries + state.extraMonthEntries.values.flatten()).distinctBy { it.id }
            val followed = reminderRepository.toggleFollow(
                mediaType = release.media.mediaType,
                mediaId = release.media.id,
                title = release.media.title,
                upcomingReleases = allKnown
            )
            val key = reminderRepository.titleKey(release.media.mediaType, release.media.id)
            _uiState.update { current ->
                val nextKeys = if (followed) current.followedKeys + key else current.followedKeys - key
                current.copy(followedKeys = nextKeys)
            }
        }
    }

    fun ensureLoaded(forceRefresh: Boolean = false) {
        val state = _uiState.value
        if (!state.hasLoadedOnce || forceRefresh) {
            loadUnifiedWindow(forceRefresh)
        }
    }

    fun selectView(view: CalendarView) {
        if (_uiState.value.view == view) return
        _uiState.update { it.copy(view = view) }
        if (!_uiState.value.hasLoadedOnce) {
            loadUnifiedWindow(false)
        } else if (view == CalendarView.MONTH) {
            ensureMonthCovered(_uiState.value.month, forceRefresh = false)
        }
    }

    fun selectSource(sourceId: String) {
        _uiState.update { it.copy(selectedSourceId = sourceId) }
    }

    fun selectType(mediaType: MediaType?) {
        _uiState.update { it.copy(typeFilter = mediaType) }
    }

    fun setHideWatched(hide: Boolean) {
        _uiState.update { it.copy(hideWatched = hide) }
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                selectedSourceId = ReleaseCalendarSource.ALL.id,
                typeFilter = null,
                hideWatched = false
            )
        }
    }

    fun changeMonth(delta: Long) {
        val next = _uiState.value.month.plusMonths(delta)
        val today = LocalDate.now()
        val selected = if (YearMonth.from(today) == next) today else next.atDay(1)
        _uiState.update { it.copy(month = next, selectedDate = selected, today = today) }
        ensureMonthCovered(next, forceRefresh = false)
    }

    fun jumpToToday() {
        val today = LocalDate.now()
        val currentMonth = YearMonth.from(today)
        _uiState.update { it.copy(today = today, month = currentMonth, selectedDate = today) }
        ensureMonthCovered(currentMonth, forceRefresh = false)
    }

    fun selectDate(date: LocalDate) {
        val ym = YearMonth.from(date)
        val monthChanged = ym != _uiState.value.month
        _uiState.update { it.copy(selectedDate = date, month = ym) }
        if (monthChanged) ensureMonthCovered(ym, forceRefresh = false)
    }

    fun refresh() {
        calendarRepository.clearCache()
        loadUnifiedWindow(forceRefresh = true)
        val state = _uiState.value
        val window = state.loadedWindow
        val monthPeriod = state.month.asPeriod()
        if (state.view == CalendarView.MONTH && (window == null || monthPeriod.first < window.first || monthPeriod.last > window.last)) {
            ensureMonthCovered(state.month, forceRefresh = true)
        }
    }

    private fun loadUnifiedWindow(forceRefresh: Boolean) {
        unifiedJob?.cancel()
        val today = LocalDate.now()
        val window = calendarUnifiedPeriod(today)
        _uiState.update {
            it.copy(
                today = today,
                isLoading = !it.hasLoadedOnce,
                isRefreshing = true
            )
        }
        unifiedJob = viewModelScope.launch {
            calendarRepository.loadPeriod(
                period = window,
                forceRefresh = forceRefresh
            ) { snap ->
                _uiState.update {
                    it.copy(
                        allEntries = snap.entries,
                        loadedWindow = window,
                        watched = snap.watched,
                        sources = snap.availableSources,
                        warnings = snap.warnings,
                        isLoading = !snap.isComplete && snap.entries.isEmpty(),
                        isRefreshing = !snap.isComplete,
                        hasLoadedOnce = snap.isComplete || snap.entries.isNotEmpty()
                    )
                }
            }
        }
    }

    private fun ensureMonthCovered(month: YearMonth, forceRefresh: Boolean) {
        val state = _uiState.value
        val monthPeriod = month.asPeriod()
        val window = state.loadedWindow
        if (!forceRefresh && window != null && monthPeriod.first >= window.first && monthPeriod.last <= window.last) {
            return
        }
        if (!forceRefresh && month in state.extraMonthEntries) return

        monthJob?.cancel()
        _uiState.update { it.copy(isRefreshing = true) }
        monthJob = viewModelScope.launch {
            calendarRepository.loadPeriod(
                period = monthPeriod,
                forceRefresh = forceRefresh
            ) { snap ->
                _uiState.update { current ->
                    current.copy(
                        extraMonthEntries = current.extraMonthEntries + (month to snap.entries),
                        watched = snap.watched,
                        sources = snap.availableSources,
                        warnings = snap.warnings,
                        isRefreshing = !snap.isComplete,
                        hasLoadedOnce = true
                    )
                }
            }
        }
    }
}
