package com.arflix.tv.ui.screens.watchlist.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arflix.tv.data.model.CalendarAgenda
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.CalendarWatched
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.ReleaseCalendarSource
import com.arflix.tv.data.model.asPeriod
import com.arflix.tv.data.model.calendarAgenda
import com.arflix.tv.data.model.calendarUpcomingPeriod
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
    val upcomingEntries: List<CalendarRelease> = emptyList(),
    val monthEntries: List<CalendarRelease> = emptyList(),
    val watched: CalendarWatched = CalendarWatched(),
    val isLoading: Boolean = false,
    val warnings: List<String> = emptyList(),
    val hasLoadedOnce: Boolean = false,
    val followedKeys: Set<String> = emptySet()
) {
    val hasFilter: Boolean
        get() = selectedSourceId != ReleaseCalendarSource.ALL.id || typeFilter != null || hideWatched

    private fun applyFilters(entries: List<CalendarRelease>): List<CalendarRelease> = entries.filter { release ->
        val matchesSource = selectedSourceId == ReleaseCalendarSource.ALL.id || selectedSourceId in release.sourceIds
        val matchesType = typeFilter == null || release.media.mediaType == typeFilter
        val matchesWatched = !hideWatched || !watched.isWatched(release)
        matchesSource && matchesType && matchesWatched
    }

    val agenda: CalendarAgenda
        get() = calendarAgenda(
            entries = applyFilters(upcomingEntries),
            watched = watched,
            today = today,
            hideWatched = hideWatched
        )

    val filteredMonthEntries: List<CalendarRelease>
        get() = applyFilters(monthEntries)

    val monthEntriesByDate: Map<LocalDate, List<CalendarRelease>>
        get() = filteredMonthEntries.groupBy { it.date }

    val sourceCounts: Map<String, Int>
        get() {
            val base = (if (view == CalendarView.UPCOMING) upcomingEntries else monthEntries)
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

    private var upcomingJob: Job? = null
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
            val allKnown = (_uiState.value.upcomingEntries + _uiState.value.monthEntries).distinctBy { it.id }
            val followed = reminderRepository.toggleFollow(
                mediaType = release.media.mediaType,
                mediaId = release.media.id,
                title = release.media.title,
                upcomingReleases = allKnown
            )
            val key = reminderRepository.titleKey(release.media.mediaType, release.media.id)
            _uiState.update { state ->
                val nextKeys = if (followed) state.followedKeys + key else state.followedKeys - key
                state.copy(followedKeys = nextKeys)
            }
        }
    }

    fun ensureLoaded(forceRefresh: Boolean = false) {
        val state = _uiState.value
        if (state.view == CalendarView.UPCOMING) {
            if (!state.hasLoadedOnce || forceRefresh) loadUpcoming(forceRefresh)
        } else {
            loadMonth(state.month, forceRefresh)
        }
    }

    fun selectView(view: CalendarView) {
        if (_uiState.value.view == view) return
        _uiState.update { it.copy(view = view) }
        if (view == CalendarView.UPCOMING) {
            if (!_uiState.value.hasLoadedOnce) loadUpcoming(false)
        } else {
            loadMonth(_uiState.value.month, false)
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
        loadMonth(next, false)
    }

    fun jumpToToday() {
        val today = LocalDate.now()
        val currentMonth = YearMonth.from(today)
        _uiState.update { it.copy(today = today, month = currentMonth, selectedDate = today) }
        loadMonth(currentMonth, false)
    }

    fun selectDate(date: LocalDate) {
        val ym = YearMonth.from(date)
        val monthChanged = ym != _uiState.value.month
        _uiState.update { it.copy(selectedDate = date, month = ym) }
        if (monthChanged) loadMonth(ym, false)
    }

    fun refresh() {
        val state = _uiState.value
        if (state.view == CalendarView.UPCOMING) {
            loadUpcoming(true)
        } else {
            loadMonth(state.month, true)
        }
    }

    private fun loadUpcoming(forceRefresh: Boolean) {
        upcomingJob?.cancel()
        val today = LocalDate.now()
        _uiState.update { it.copy(today = today, isLoading = true) }
        upcomingJob = viewModelScope.launch {
            calendarRepository.loadPeriod(
                period = calendarUpcomingPeriod(today),
                forceRefresh = forceRefresh
            ) { snap ->
                _uiState.update {
                    it.copy(
                        upcomingEntries = snap.entries,
                        watched = snap.watched,
                        sources = snap.availableSources,
                        warnings = snap.warnings,
                        isLoading = !snap.isComplete,
                        hasLoadedOnce = snap.isComplete || snap.entries.isNotEmpty()
                    )
                }
            }
        }
    }

    private fun loadMonth(month: YearMonth, forceRefresh: Boolean) {
        monthJob?.cancel()
        _uiState.update { it.copy(isLoading = true) }
        monthJob = viewModelScope.launch {
            calendarRepository.loadPeriod(
                period = month.asPeriod(),
                forceRefresh = forceRefresh
            ) { snap ->
                _uiState.update {
                    it.copy(
                        monthEntries = snap.entries,
                        watched = snap.watched,
                        sources = snap.availableSources,
                        warnings = snap.warnings,
                        isLoading = !snap.isComplete,
                        hasLoadedOnce = true
                    )
                }
            }
        }
    }
}
