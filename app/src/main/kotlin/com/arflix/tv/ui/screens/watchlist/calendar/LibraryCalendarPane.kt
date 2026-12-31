package com.arflix.tv.ui.screens.watchlist.calendar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Refresh
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.arflix.tv.data.model.CalendarCard
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.CalendarReleaseKind
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.ReleaseCalendarSource
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.LocalDeviceType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val CalendarPillBg = Color(0xCC1B1C1E)
private val EpisodeDotColor = Color(0xFF4FC3F7)
private val MovieDotColor = Color(0xFFFFB74D)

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
        // Header controls: Coming up | Month segmented pill + Filter + Refresh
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
            CalendarUpcomingContent(
                state = state,
                isTouch = isTouch,
                onToggleReminder = onToggleReminder,
                onOpenDetails = onOpenDetails
            )
        } else {
            CalendarMonthContent(
                state = state,
                isTouch = isTouch,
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
                label = "Coming up",
                selected = state.view == CalendarView.UPCOMING,
                isTouch = isTouch,
                transparentUnselected = true,
                modifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier,
                onClick = { onSelectView(CalendarView.UPCOMING) }
            )
            CalendarPillButton(
                label = "Month",
                selected = state.view == CalendarView.MONTH,
                isTouch = isTouch,
                transparentUnselected = true,
                onClick = { onSelectView(CalendarView.MONTH) }
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (state.isLoading) {
            CircularProgressIndicator(
                color = Pink,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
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
                .size(if (isTouch) 38.dp else 34.dp)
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
private fun CalendarPillButton(
    label: String,
    selected: Boolean,
    isTouch: Boolean,
    transparentUnselected: Boolean = false,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> if (isTouch) Color.White else Color.White.copy(alpha = 0.25f)
            transparentUnselected -> Color.Transparent
            else -> CalendarPillBg
        },
        animationSpec = tween(140),
        label = "calPillBg"
    )
    val fg = when {
        focused -> Color.Black
        selected && isTouch -> Color.Black
        else -> Color.White
    }
    Row(
        modifier = modifier
            .heightIn(min = if (isTouch) 36.dp else 30.dp)
            .clip(CircleShape)
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(horizontal = if (isTouch) 14.dp else 13.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = label,
            fontSize = if (isTouch) 13.sp else 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
private fun CalendarUpcomingContent(
    state: ReleaseCalendarUiState,
    isTouch: Boolean,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    val agenda = state.agenda
    if (agenda.isEmpty && state.isLoading) {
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

    if (agenda.isEmpty) {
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
                    text = "Add shows or movies to your watchlist to track their release dates.",
                    style = ArflixTypography.caption,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        if (agenda.outNow.isNotEmpty()) {
            item(key = "section_out_now") {
                CalendarCardRowSection(
                    title = "Out now",
                    subtitle = "Unwatched recent releases",
                    cards = agenda.outNow,
                    today = state.today,
                    followedKeys = state.followedKeys,
                    isTouch = isTouch,
                    onToggleReminder = onToggleReminder,
                    onOpenDetails = onOpenDetails
                )
            }
        }

        items(agenda.days, key = { "day_${it.date}" }) { day ->
            CalendarCardRowSection(
                title = formatDayHeading(day.date, state.today),
                subtitle = null,
                cards = day.cards,
                today = state.today,
                followedKeys = state.followedKeys,
                isTouch = isTouch,
                onToggleReminder = onToggleReminder,
                onOpenDetails = onOpenDetails
            )
        }

        if (agenda.later.isNotEmpty()) {
            item(key = "section_later") {
                CalendarCardRowSection(
                    title = "Coming later",
                    subtitle = "Upcoming movies in the next 6 months",
                    cards = agenda.later,
                    today = state.today,
                    followedKeys = state.followedKeys,
                    isTouch = isTouch,
                    onToggleReminder = onToggleReminder,
                    onOpenDetails = onOpenDetails
                )
            }
        }
    }
}

@Composable
private fun CalendarCardRowSection(
    title: String,
    subtitle: String?,
    cards: List<CalendarCard>,
    today: LocalDate,
    followedKeys: Set<String>,
    isTouch: Boolean,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(
                text = title,
                style = ArflixTypography.sectionTitle.copy(
                    fontSize = if (isTouch) 17.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = TextPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = ArflixTypography.caption.copy(fontSize = 12.sp),
                    color = TextSecondary
                )
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(if (isTouch) 12.dp else 16.dp)
        ) {
            items(cards, key = { it.key }) { card ->
                val followed = "${card.media.mediaType.name}:${card.media.id}" in followedKeys
                CalendarReleaseCard(
                    card = card,
                    today = today,
                    isFollowed = followed,
                    isTouch = isTouch,
                    onToggleReminder = { onToggleReminder(card.lead) },
                    onClick = { onOpenDetails(card.media.mediaType, card.media.id) }
                )
            }
        }
    }
}

@Composable
private fun CalendarReleaseCard(
    card: CalendarCard,
    today: LocalDate,
    isFollowed: Boolean,
    isTouch: Boolean,
    onToggleReminder: () -> Unit,
    onClick: () -> Unit
) {
    val lead = card.lead
    val imageUrl = lead.stillUrl?.takeIf { it.isNotBlank() }
        ?: card.media.backdrop?.takeIf { it.isNotBlank() }
        ?: card.media.image
    var focused by remember { mutableStateOf(false) }
    val width = if (isTouch) 216.dp else 256.dp

    val badgeLabel = when {
        card.watched -> "Watched"
        card.isWholeSeason -> "Season ${lead.seasonNumber} • ${card.episodeCount} eps"
        card.episodeCount > 1 -> "S${lead.seasonNumber} • ${card.episodeCount} eps"
        card.isNewSeason -> "New Season • S${lead.seasonNumber} E${lead.episodeNumber}"
        card.isEpisode -> "S${lead.seasonNumber} E${lead.episodeNumber}"
        else -> "Movie"
    }
    val badgeColor = when {
        card.watched -> Color(0xFF2E7D32)
        card.isEpisode -> EpisodeDotColor
        else -> MovieDotColor
    }
    val secondaryText = when {
        card.isEpisode && !lead.episodeTitle.isNullOrBlank() -> lead.episodeTitle
        lead.date != today -> lead.date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
        else -> "Today"
    }

    Column(
        modifier = Modifier
            .width(width)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .border(
                    width = if (focused) 2.5.dp else 1.dp,
                    color = if (focused) Color.White else Color.White.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp)
                )
        ) {
            if (imageUrl.isNotBlank()) {
                AsyncImage(
                    model = imageUrl,
                    contentDescription = card.media.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                        )
                    )
            )
            // Top-left type/episode badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badgeLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeColor,
                    maxLines = 1
                )
            }
            if (card.upToDate && !card.watched) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF10B981).copy(alpha = 0.9f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "Up to date",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black
                    )
                }
            } else if (!card.watched && !card.outNow) {
                var bellFocused by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                bellFocused -> Color.White
                                isFollowed -> Pink.copy(alpha = 0.9f)
                                else -> Color.Black.copy(alpha = 0.65f)
                            }
                        )
                        .onFocusChanged { bellFocused = it.isFocused }
                        .clickable(onClick = onToggleReminder)
                        .focusable(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isFollowed) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                        contentDescription = if (isFollowed) "Remove reminder" else "Remind me",
                        tint = if (bellFocused) Color.Black else Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Text(
                text = card.media.title,
                style = ArflixTypography.body.copy(
                    fontSize = if (isTouch) 13.sp else 14.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            text = secondaryText,
            style = ArflixTypography.caption.copy(fontSize = 12.sp),
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CalendarMonthContent(
    state: ReleaseCalendarUiState,
    isTouch: Boolean,
    onChangeMonth: (Long) -> Unit,
    onJumpToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    val entriesByDate = state.monthEntriesByDate
    val month = state.month
    val firstOfMonth = month.atDay(1)
    val startOffset = (firstOfMonth.dayOfWeek.value - DayOfWeek.MONDAY.value + 7) % 7
    val totalDays = month.lengthOfMonth()
    val weeks = ((startOffset + totalDays) + 6) / 7
    val monthLabel = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
    val selectedReleases = entriesByDate[state.selectedDate].orEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "month_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = { onChangeMonth(-1) }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = "Previous month",
                        tint = TextPrimary
                    )
                }
                Text(
                    text = monthLabel,
                    style = ArflixTypography.sectionTitle.copy(
                        fontSize = if (isTouch) 19.sp else 22.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
                IconButton(onClick = { onChangeMonth(1) }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = "Next month",
                        tint = TextPrimary
                    )
                }
                CalendarPillButton(
                    label = "Today",
                    selected = false,
                    isTouch = isTouch,
                    onClick = onJumpToday
                )
            }
        }

        item(key = "month_grid") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.04f))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                    .padding(if (isTouch) 8.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Weekday labels
                Row(modifier = Modifier.fillMaxWidth()) {
                    DayOfWeek.entries.forEach { dow ->
                        Text(
                            text = dow.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(3),
                            style = ArflixTypography.caption.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                for (week in 0 until weeks) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (col in 0 until 7) {
                            val cellIndex = week * 7 + col
                            val dayNumber = cellIndex - startOffset + 1
                            if (dayNumber !in 1..totalDays) {
                                Spacer(modifier = Modifier.weight(1f).height(if (isTouch) 46.dp else 54.dp))
                            } else {
                                val date = month.atDay(dayNumber)
                                val dayReleases = entriesByDate[date].orEmpty()
                                val hasEpisodes = dayReleases.any { it.kind == CalendarReleaseKind.EPISODE }
                                val hasMovies = dayReleases.any { it.kind == CalendarReleaseKind.MOVIE }
                                val isSelected = date == state.selectedDate
                                val isToday = date == state.today
                                var focused by remember { mutableStateOf(false) }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(if (isTouch) 46.dp else 54.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                focused -> Color.White
                                                isSelected -> Color.White.copy(alpha = 0.22f)
                                                dayReleases.isNotEmpty() -> Color.White.copy(alpha = 0.06f)
                                                else -> Color.Transparent
                                            }
                                        )
                                        .then(
                                            if (isToday && !focused) {
                                                Modifier.border(1.5.dp, Pink, RoundedCornerShape(10.dp))
                                            } else Modifier
                                        )
                                        .onFocusChanged { focused = it.isFocused }
                                        .clickable { onSelectDate(date) }
                                        .focusable(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = dayNumber.toString(),
                                            fontSize = if (isTouch) 13.sp else 14.sp,
                                            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium,
                                            color = if (focused) Color.Black else TextPrimary
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            if (hasEpisodes) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .background(EpisodeDotColor, CircleShape)
                                                )
                                            }
                                            if (hasMovies) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .background(MovieDotColor, CircleShape)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Selected day releases list
        item(key = "selected_day_header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = formatDayHeading(state.selectedDate, state.today),
                    style = ArflixTypography.sectionTitle.copy(fontSize = if (isTouch) 17.sp else 20.sp),
                    color = TextPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CalendarLegendDot(color = EpisodeDotColor, label = "Series")
                    CalendarLegendDot(color = MovieDotColor, label = "Movies")
                }
            }
        }

        if (selectedReleases.isEmpty()) {
            item(key = "selected_day_empty") {
                Text(
                    text = if (state.isLoading) "Loading releases…" else "No releases scheduled for this day.",
                    style = ArflixTypography.body,
                    color = TextSecondary,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        } else {
            items(selectedReleases, key = { "month_rel_${it.id}" }) { release ->
                val watched = state.watched.isWatched(release)
                val followed = "${release.media.mediaType.name}:${release.media.id}" in state.followedKeys
                CalendarMonthReleaseRow(
                    release = release,
                    watched = watched,
                    isFollowed = followed,
                    isTouch = isTouch,
                    onToggleReminder = { onToggleReminder(release) },
                    onClick = { onOpenDetails(release.media.mediaType, release.media.id) }
                )
            }
        }
    }
}

@Composable
private fun CalendarLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(6.dp).background(color, CircleShape))
        Text(text = label, style = ArflixTypography.caption.copy(fontSize = 11.sp), color = TextSecondary)
    }
}

@Composable
private fun CalendarMonthReleaseRow(
    release: CalendarRelease,
    watched: Boolean,
    isFollowed: Boolean,
    isTouch: Boolean,
    onToggleReminder: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val thumb = release.stillUrl ?: release.media.backdrop ?: release.media.image
    val subtitle = if (release.kind == CalendarReleaseKind.EPISODE) {
        buildString {
            append("S${release.seasonNumber} E${release.episodeNumber}")
            release.episodeTitle?.let { append(" • $it") }
        }
    } else {
        "Movie release"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f))
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.1f),
                shape = RoundedCornerShape(10.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AsyncImage(
            model = thumb,
            contentDescription = release.media.title,
            modifier = Modifier
                .width(if (isTouch) 92.dp else 120.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.08f)),
            contentScale = ContentScale.Crop
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = release.media.title,
                style = ArflixTypography.body.copy(fontWeight = FontWeight.SemiBold, fontSize = if (isTouch) 14.sp else 16.sp),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = ArflixTypography.caption.copy(fontSize = 12.sp),
                color = if (release.kind == CalendarReleaseKind.EPISODE) EpisodeDotColor else MovieDotColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (watched) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF2E7D32).copy(alpha = 0.85f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Watched", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        } else {
            IconButton(onClick = onToggleReminder, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (isFollowed) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                    contentDescription = if (isFollowed) "Remove reminder" else "Remind me",
                    tint = if (isFollowed) Pink else TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun CalendarFilterDialog(
    state: ReleaseCalendarUiState,
    isTouch: Boolean,
    onSelectSource: (String) -> Unit,
    onSelectType: (MediaType?) -> Unit,
    onToggleHideWatched: (Boolean) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.65f))
                .clickable(onClick = onDismiss),
            contentAlignment = if (isTouch) Alignment.BottomCenter else Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .then(
                        if (isTouch) {
                            Modifier
                                .fillMaxWidth()
                                .widthIn(max = 520.dp)
                                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                        } else {
                            Modifier
                                .width(380.dp)
                                .clip(RoundedCornerShape(16.dp))
                        }
                    )
                    .background(Color(0xFF18181B))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(if (isTouch) 20.dp else 16.dp))
                    .clickable(enabled = false) {}
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Filter calendar",
                        style = ArflixTypography.sectionTitle.copy(fontSize = 18.sp),
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = TextPrimary)
                    }
                }

                // Source section
                FilterSectionHeader("Watchlist")
                val counts = state.sourceCounts
                state.sources.forEach { src ->
                    CalendarFilterOptionRow(
                        label = src.label,
                        trailing = counts[src.id]?.toString(),
                        selected = state.selectedSourceId == src.id,
                        onClick = { onSelectSource(src.id) }
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                FilterSectionHeader("Type")
                CalendarFilterOptionRow(
                    label = "All types",
                    trailing = null,
                    selected = state.typeFilter == null,
                    onClick = { onSelectType(null) }
                )
                CalendarFilterOptionRow(
                    label = "Series",
                    trailing = null,
                    selected = state.typeFilter == MediaType.TV,
                    onClick = { onSelectType(MediaType.TV) }
                )
                CalendarFilterOptionRow(
                    label = "Movies",
                    trailing = null,
                    selected = state.typeFilter == MediaType.MOVIE,
                    onClick = { onSelectType(MediaType.MOVIE) }
                )

                Spacer(modifier = Modifier.height(4.dp))
                FilterSectionHeader("Watched")
                CalendarFilterOptionRow(
                    label = "Hide watched releases",
                    trailing = null,
                    selected = state.hideWatched,
                    onClick = { onToggleHideWatched(!state.hideWatched) }
                )

                if (state.hasFilter) {
                    Spacer(modifier = Modifier.height(6.dp))
                    CalendarPillButton(
                        label = "Clear filters",
                        selected = false,
                        isTouch = isTouch,
                        onClick = onClear
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterSectionHeader(text: String) {
    Text(
        text = text.uppercase(),
        style = ArflixTypography.label.copy(fontSize = 11.sp, letterSpacing = 0.8.sp),
        color = TextSecondary
    )
}

@Composable
private fun CalendarFilterOptionRow(
    label: String,
    trailing: String?,
    selected: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    focused -> Color.White
                    selected -> Color.White.copy(alpha = 0.14f)
                    else -> Color.White.copy(alpha = 0.05f)
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (focused) Color.Black else TextPrimary,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            Text(
                text = trailing,
                fontSize = 12.sp,
                color = if (focused) Color.Black.copy(alpha = 0.7f) else TextSecondary,
                modifier = Modifier.padding(end = 8.dp)
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = if (focused) Color.Black else Pink,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun formatDayHeading(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
}
