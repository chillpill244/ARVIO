package com.arflix.tv.ui.screens.watchlist.calendar

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arflix.tv.data.model.CalendarDaySection
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.LocalDeviceType

@Composable
fun LibraryCalendarPane(
    onOpenDetails: (MediaType, Int) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ReleaseCalendarViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    onExitUp: (() -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isTouch = LocalDeviceType.current.isTouchDevice()
    val context = LocalContext.current
    var filterOpen by remember { mutableStateOf(false) }
    var pendingReminderRelease by remember { mutableStateOf<CalendarRelease?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingReminderRelease
        pendingReminderRelease = null
        if (granted && pending != null) {
            viewModel.toggleReminder(pending)
        }
    }
    val onToggleReminder: (CalendarRelease) -> Unit = { release ->
        val alreadyFollowed = "${release.media.mediaType.name}:${release.media.id}" in state.followedKeys
        if (!alreadyFollowed && isTouch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingReminderRelease = release
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.toggleReminder(release)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.ensureLoaded()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = if (isTouch) 16.dp else 32.dp)
    ) {
        CalendarControlsBar(
            state = state,
            isTouch = isTouch,
            onSelectView = viewModel::selectView,
            onOpenFilter = { filterOpen = true },
            onRefresh = viewModel::refresh,
            initialFocusRequester = initialFocusRequester,
            onExitUp = onExitUp
        )

        Spacer(modifier = Modifier.height(if (isTouch) 12.dp else 16.dp))

        if (state.view == CalendarView.UPCOMING) {
            CalendarAgendaPane(
                state = state,
                isTouch = isTouch,
                onToggleReminder = onToggleReminder,
                onOpenDetails = onOpenDetails
            )
        } else if (isTouch) {
            MobileCalendarMonthPane(
                state = state,
                onChangeMonth = viewModel::changeMonth,
                onJumpToday = viewModel::jumpToToday,
                onSelectDate = viewModel::selectDate,
                onToggleReminder = onToggleReminder,
                onOpenDetails = onOpenDetails
            )
        } else {
            TvCalendarMonthPane(
                state = state,
                onChangeMonth = viewModel::changeMonth,
                onJumpToday = viewModel::jumpToToday,
                onSelectDate = viewModel::selectDate,
                onToggleReminder = onToggleReminder,
                onOpenDetails = onOpenDetails
            )
        }
    }

    if (filterOpen) {
        CalendarFilterDialog(
            state = state,
            isTouch = isTouch,
            onSelectSource = viewModel::selectSource,
            onSelectType = viewModel::selectType,
            onToggleHideWatched = viewModel::setHideWatched,
            onClear = viewModel::clearFilters,
            onDismiss = { filterOpen = false }
        )
    }
}

@Composable
private fun CalendarControlsBar(
    state: ReleaseCalendarUiState,
    isTouch: Boolean,
    onSelectView: (CalendarView) -> Unit,
    onOpenFilter: () -> Unit,
    onRefresh: () -> Unit,
    initialFocusRequester: FocusRequester? = null,
    onExitUp: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { event ->
                if (!isTouch && onExitUp != null &&
                    event.type == KeyEventType.KeyDown &&
                    event.key == Key.DirectionUp
                ) {
                    onExitUp()
                    true
                } else {
                    false
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(CalendarPillBg)
                .border(1.dp, Color.White.copy(alpha = 0.1f), CircleShape)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            CalendarPillButton(
                label = "Agenda",
                selected = state.view == CalendarView.UPCOMING,
                isTouch = isTouch,
                transparentUnselected = true,
                leadingIcon = Icons.Default.ViewAgenda,
                modifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier,
                onClick = { onSelectView(CalendarView.UPCOMING) }
            )
            CalendarPillButton(
                label = "Month",
                selected = state.view == CalendarView.MONTH,
                isTouch = isTouch,
                transparentUnselected = true,
                leadingIcon = Icons.Default.CalendarMonth,
                onClick = { onSelectView(CalendarView.MONTH) }
            )
        }

        if (state.isRefreshing && state.hasLoadedOnce && !isTouch) {
            Text(
                text = "Updating…",
                style = ArflixTypography.caption.copy(fontSize = 12.sp),
                color = TextSecondary,
                modifier = Modifier.padding(start = 6.dp)
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (state.isRefreshing) {
            CircularProgressIndicator(
                color = Pink,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp)
            )
        }

        CalendarPillButton(
            label = if (state.hasFilter) "Filter •" else "Filter",
            selected = state.hasFilter,
            isTouch = isTouch,
            leadingIcon = Icons.Default.FilterList,
            onClick = onOpenFilter
        )

        var refreshFocused by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .size(if (isTouch) 36.dp else 34.dp)
                .clip(CircleShape)
                .background(if (refreshFocused) Color.White else CalendarPillBg)
                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                .onFocusChanged { refreshFocused = it.isFocused }
                .clickable(onClick = onRefresh)
                .focusable(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Refresh calendar",
                tint = if (refreshFocused) Color.Black else Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun CalendarAgendaPane(
    state: ReleaseCalendarUiState,
    isTouch: Boolean,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    val days = state.timelineDays
    val listState = rememberLazyListState()
    var didAutoScroll by remember { mutableStateOf(false) }

    LaunchedEffect(days.isNotEmpty(), state.focusDayIndex) {
        if (!didAutoScroll && days.isNotEmpty()) {
            listState.scrollToItem(state.focusDayIndex.coerceIn(0, days.lastIndex))
            didAutoScroll = true
        }
    }

    if (days.isEmpty() && (state.isLoading || state.isRefreshing)) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(color = Pink, strokeWidth = 2.5.dp, modifier = Modifier.size(34.dp))
                Text(
                    text = "Loading release calendar…",
                    style = ArflixTypography.body,
                    color = TextSecondary
                )
            }
        }
        return
    }

    if (days.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (state.hasFilter) "No releases match these filters" else "No upcoming releases",
                    style = ArflixTypography.sectionTitle.copy(fontSize = 18.sp),
                    color = TextPrimary
                )
                Text(
                    text = "Watch or add shows and movies to your watchlist to track their release dates.",
                    style = ArflixTypography.caption,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(if (isTouch) 16.dp else 22.dp)
    ) {
        items(days, key = { "agenda_day_${it.date}" }) { day ->
            if (isTouch) {
                MobileAgendaDayRow(
                    day = day,
                    state = state,
                    onToggleReminder = onToggleReminder,
                    onOpenDetails = onOpenDetails
                )
            } else {
                TvAgendaDayRow(
                    day = day,
                    state = state,
                    onToggleReminder = onToggleReminder,
                    onOpenDetails = onOpenDetails
                )
            }
        }
    }
}

@Composable
private fun TvAgendaDayRow(
    day: CalendarDaySection,
    state: ReleaseCalendarUiState,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CalendarDateBadge(
            date = day.date,
            today = state.today,
            width = 68.dp,
            compact = false
        )
        LazyRow(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(day.cards, key = { "tv_card_${day.date}_${it.lead.id}" }) { card ->
                val isFollowed = "${card.media.mediaType.name}:${card.media.id}" in state.followedKeys
                CalendarEpisodeTileCard(
                    card = card,
                    today = state.today,
                    isFollowed = isFollowed,
                    onToggleReminder = { onToggleReminder(card.lead) },
                    onClick = { onOpenDetails(card.media.mediaType, card.media.id) }
                )
            }
        }
    }
}

@Composable
private fun MobileAgendaDayRow(
    day: CalendarDaySection,
    state: ReleaseCalendarUiState,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        CalendarDateBadge(
            date = day.date,
            today = state.today,
            width = 50.dp,
            compact = true,
            modifier = Modifier.padding(top = 6.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            day.cards.forEach { card ->
                val release = card.lead
                val isFollowed = "${release.media.mediaType.name}:${release.media.id}" in state.followedKeys
                CalendarEpisodeRowCard(
                    release = release,
                    today = state.today,
                    watched = card.watched,
                    isFollowed = isFollowed,
                    isTouch = true,
                    thumbnailWidth = 100.dp,
                    onToggleReminder = { onToggleReminder(release) },
                    onClick = { onOpenDetails(release.media.mediaType, release.media.id) }
                )
            }
        }
    }
}
