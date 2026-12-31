package com.arflix.tv.ui.screens.watchlist.calendar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.nextCalendarDayWithReleases
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sign

private const val GRID_CELLS = 42
private const val TV_ARTWORK_STACK_MAX = 3
private val TvPanelWidth = 336.dp
private val TvCellGap = 6.dp
private val TvArtworkWidth = 19.dp
private val TvArtworkHeight = 28.dp
private val TvArtworkStep = 13.dp
private val MonthSlideDistance = 28.dp
private const val MONTH_SLIDE_MS = 210

private data class MonthGridCell(
    val date: LocalDate,
    val inMonth: Boolean,
    val isToday: Boolean,
    val releases: List<CalendarRelease>,
    val artwork: List<String>,
    val overflow: Int,
    val leadPoster: String?
)

private fun buildMonthGridCells(
    month: YearMonth,
    firstDayOfWeek: DayOfWeek,
    today: LocalDate,
    entriesByDate: Map<LocalDate, List<CalendarRelease>>,
    maxArtwork: Int
): List<MonthGridCell> {
    val firstDay = month.atDay(1)
    val leading = (firstDay.dayOfWeek.value - firstDayOfWeek.value + 7) % 7
    val start = firstDay.minusDays(leading.toLong())
    return List(GRID_CELLS) { idx ->
        val date = start.plusDays(idx.toLong())
        val releases = entriesByDate[date].orEmpty()
        val uniqueShows = releases.distinctBy { it.media.mediaType to it.media.id }
        val posters = uniqueShows
            .mapNotNull { r -> r.media.image.takeIf { it.isNotBlank() } ?: r.media.backdrop?.takeIf { it.isNotBlank() } }
        MonthGridCell(
            date = date,
            inMonth = date.year == month.year && date.month == month.month,
            isToday = date == today,
            releases = releases,
            artwork = posters.take(maxArtwork),
            overflow = (uniqueShows.size - maxArtwork).coerceAtLeast(0),
            leadPoster = posters.firstOrNull()
        )
    }
}

@Composable
internal fun TvCalendarMonthPane(
    state: ReleaseCalendarUiState,
    onChangeMonth: (Long) -> Unit,
    onJumpToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    val locale = remember { Locale.getDefault() }
    val firstDayOfWeek = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val month = state.month
    val entriesByDate = state.monthEntriesByDate
    val cells = remember(month, firstDayOfWeek, state.today, entriesByDate) {
        buildMonthGridCells(month, firstDayOfWeek, state.today, entriesByDate, TV_ARTWORK_STACK_MAX)
    }
    val cellRequesters = remember(month, firstDayOfWeek) {
        cells.associate { it.date to FocusRequester() }
    }
    val panelRequester = remember { FocusRequester() }
    var pendingFocusDate by remember { mutableStateOf<LocalDate?>(null) }

    LaunchedEffect(pendingFocusDate, cellRequesters) {
        val target = pendingFocusDate ?: return@LaunchedEffect
        withFrameNanos { }
        cellRequesters[target]?.let { runCatching { it.requestFocus() } }
        pendingFocusDate = null
    }

    val nextDate = remember(state.selectedDate, entriesByDate) {
        nextCalendarDayWithReleases(entriesByDate, state.selectedDate)
    }
    val monthLabel = remember(month, locale) {
        month.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Left: Full-height 6-week NuvioTV Month Grid with poster mini-stacks
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            // Month navigation row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TvCircleArrowButton(
                    icon = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    contentDescription = "Previous month",
                    onClick = { onChangeMonth(-1) }
                )
                Text(
                    text = monthLabel,
                    style = ArflixTypography.sectionTitle.copy(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
                TvCircleArrowButton(
                    icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = "Next month",
                    onClick = { onChangeMonth(1) }
                )
                CalendarPillButton(
                    label = "Today",
                    selected = false,
                    isTouch = false,
                    onClick = {
                        onJumpToday()
                        pendingFocusDate = state.today
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Weekday header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(TvCellGap)
            ) {
                (0 until 7).forEach { offset ->
                    val dow = firstDayOfWeek.plus(offset.toLong())
                    Text(
                        text = dow.getDisplayName(TextStyle.SHORT, locale).uppercase(locale),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextSecondary,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Animated sliding 6-week grid
            val slidePx = with(LocalDensity.current) { MonthSlideDistance.toPx() }
            val slide = remember { Animatable(0f) }
            var shownMonth by remember { mutableStateOf(month) }
            LaunchedEffect(month) {
                val direction = month.compareTo(shownMonth).sign
                shownMonth = month
                if (direction == 0) return@LaunchedEffect
                slide.snapTo(direction.toFloat())
                slide.animateTo(0f, tween(MONTH_SLIDE_MS))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationX = slide.value * slidePx
                        alpha = 1f - abs(slide.value) * 0.55f
                    },
                verticalArrangement = Arrangement.spacedBy(TvCellGap)
            ) {
                cells.chunked(7).forEachIndexed { weekIdx, week ->
                    key(weekIdx) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(TvCellGap)
                        ) {
                            week.forEach { cell ->
                                key(cell.date.toEpochDay()) {
                                    TvMonthGridCell(
                                        cell = cell,
                                        selected = cell.date == state.selectedDate,
                                        focusRequester = cellRequesters.getValue(cell.date),
                                        onFocused = { onSelectDate(cell.date) },
                                        onClick = { runCatching { panelRequester.requestFocus() } }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Right: NuvioTV Day Panel showing selected date's releases
        TvCalendarDayPanel(
            date = state.selectedDate,
            today = state.today,
            releases = entriesByDate[state.selectedDate].orEmpty(),
            nextDate = nextDate,
            isLoading = state.isLoading,
            isRefreshing = state.isRefreshing,
            watched = state.watched,
            followedKeys = state.followedKeys,
            firstItemRequester = panelRequester,
            onExitToGrid = { cellRequesters[state.selectedDate]?.let { runCatching { it.requestFocus() } } },
            onJumpTo = { target ->
                onSelectDate(target)
                pendingFocusDate = target
            },
            onToggleReminder = onToggleReminder,
            onOpenDetails = onOpenDetails,
            modifier = Modifier
                .width(TvPanelWidth)
                .fillMaxHeight()
        )
    }
}

@Composable
private fun TvCircleArrowButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (focused) Color.White else CalendarPillBg)
            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable(),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun RowScope.TvMonthGridCell(
    cell: MonthGridCell,
    selected: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = tween(130),
        label = "tvCellScale"
    )
    val shape = RoundedCornerShape(10.dp)
    val bgColor = when {
        focused -> Color.White.copy(alpha = 0.24f)
        !cell.inMonth -> Color.Transparent
        cell.releases.isNotEmpty() -> Color.White.copy(alpha = 0.08f)
        else -> Color.White.copy(alpha = 0.03f)
    }

    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (focused) 2.dp else if (selected) 1.5.dp else 0.dp,
                color = when {
                    focused -> Color.White
                    selected -> Pink.copy(alpha = 0.78f)
                    else -> Color.Transparent
                },
                shape = shape
            )
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .focusable()
            .padding(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (cell.inMonth) 1f else 0.35f)
        ) {
            if (cell.isToday) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Pink)
                        .align(Alignment.TopStart),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = cell.date.dayOfMonth.toString(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black
                    )
                }
            } else {
                Text(
                    text = cell.date.dayOfMonth.toString(),
                    fontSize = 12.sp,
                    fontWeight = if (cell.releases.isNotEmpty()) FontWeight.Bold else FontWeight.Medium,
                    color = if (cell.releases.isNotEmpty()) TextPrimary else TextSecondary,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 2.dp)
                )
            }

            if (cell.artwork.isNotEmpty()) {
                Row(
                    modifier = Modifier.align(Alignment.BottomStart),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Box(
                        modifier = Modifier
                            .width(TvArtworkWidth + TvArtworkStep * (cell.artwork.size - 1))
                            .height(TvArtworkHeight)
                    ) {
                        cell.artwork.forEachIndexed { idx, url ->
                            Box(
                                modifier = Modifier
                                    .offset(x = TvArtworkStep * idx)
                                    .size(width = TvArtworkWidth, height = TvArtworkHeight)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Color(0xFF27272A))
                                    .border(1.dp, Color(0xFF0E0E10), RoundedCornerShape(3.dp))
                            ) {
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                    if (cell.overflow > 0) {
                        Text(
                            text = "+${cell.overflow}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextSecondary,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvCalendarDayPanel(
    date: LocalDate,
    today: LocalDate,
    releases: List<CalendarRelease>,
    nextDate: LocalDate?,
    isLoading: Boolean,
    isRefreshing: Boolean,
    watched: com.arflix.tv.data.model.CalendarWatched,
    followedKeys: Set<String>,
    firstItemRequester: FocusRequester,
    onExitToGrid: () -> Unit,
    onJumpTo: (LocalDate) -> Unit,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val relative = formatRelativeDay(date, today)
    val countText = releaseCountText(releases.size, isRefreshing)
    val subtitle = if (relative != null) "$relative · $countText" else countText

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .padding(16.dp)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft) {
                    onExitToGrid()
                    true
                } else {
                    false
                }
            }
    ) {
        Text(
            text = formatFullPanelDate(date),
            style = ArflixTypography.sectionTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = subtitle,
            style = ArflixTypography.caption.copy(fontSize = 12.sp),
            color = if (date == today) Pink else TextSecondary,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(14.dp))

        when {
            releases.isNotEmpty() -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                itemsIndexed(releases, key = { _, r -> "tv_panel_${r.id}" }) { index, release ->
                    val isFollowed = "${release.media.mediaType.name}:${release.media.id}" in followedKeys
                    CalendarEpisodeRowCard(
                        release = release,
                        today = today,
                        watched = watched.isWatched(release),
                        isFollowed = isFollowed,
                        isTouch = false,
                        thumbnailWidth = 100.dp,
                        modifier = if (index == 0) Modifier.focusRequester(firstItemRequester) else Modifier,
                        onToggleReminder = { onToggleReminder(release) },
                        onClick = { onOpenDetails(release.media.mediaType, release.media.id) }
                    )
                }
            }
            isLoading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Pink, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
            }
            else -> Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.EventBusy,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(36.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Nothing scheduled",
                    style = ArflixTypography.body.copy(fontSize = 14.sp),
                    color = TextSecondary
                )
                if (nextDate != null) {
                    Spacer(modifier = Modifier.height(16.dp))
                    CalendarPillButton(
                        label = "Next: ${formatShortJumpDate(nextDate)}",
                        selected = false,
                        isTouch = false,
                        modifier = Modifier.focusRequester(firstItemRequester),
                        onClick = { onJumpTo(nextDate) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun MobileCalendarMonthPane(
    state: ReleaseCalendarUiState,
    onChangeMonth: (Long) -> Unit,
    onJumpToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onToggleReminder: (CalendarRelease) -> Unit,
    onOpenDetails: (MediaType, Int) -> Unit
) {
    val locale = remember { Locale.getDefault() }
    val firstDayOfWeek = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val month = state.month
    val entriesByDate = state.monthEntriesByDate
    val weeks = remember(month, firstDayOfWeek, state.today, entriesByDate) {
        buildMonthGridCells(month, firstDayOfWeek, state.today, entriesByDate, 1)
            .chunked(7)
            .filter { week -> week.any { it.inMonth } }
    }
    val selectedReleases = entriesByDate[state.selectedDate].orEmpty()
    val nextDate = remember(state.selectedDate, entriesByDate) {
        nextCalendarDayWithReleases(entriesByDate, state.selectedDate)
    }
    val monthLabel = remember(month, locale) {
        month.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
    }
    val relative = formatRelativeDay(state.selectedDate, state.today)
    val countText = releaseCountText(selectedReleases.size, state.isRefreshing)
    val selectedIds = remember(selectedReleases) { selectedReleases.map { it.id }.toSet() }
    val upcomingInMonth = remember(state.filteredMonthEntries, selectedIds, state.today) {
        state.filteredMonthEntries
            .filter { it.id !in selectedIds && it.date >= state.today }
            .sortedBy { it.date }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Month navigation header (NuvioMobile style: Title left, Today + < > right)
        item(key = "mobile_month_nav") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = monthLabel,
                    style = ArflixTypography.sectionTitle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (state.selectedDate != state.today) {
                    CalendarPillButton(
                        label = "Today",
                        selected = false,
                        isTouch = true,
                        onClick = onJumpToday
                    )
                }
                IconButton(onClick = { onChangeMonth(-1) }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = "Previous month",
                        tint = TextPrimary
                    )
                }
                IconButton(onClick = { onChangeMonth(1) }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = "Next month",
                        tint = TextPrimary
                    )
                }
            }
        }

        // Poster-filled Month Grid (NuvioMobile style)
        item(key = "mobile_month_grid") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    (0 until 7).forEach { offset ->
                        val dow = firstDayOfWeek.plus(offset.toLong())
                        Text(
                            text = dow.getDisplayName(TextStyle.SHORT, locale).take(3),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                weeks.forEach { week ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        week.forEach { cell ->
                            MobileMonthCell(
                                cell = cell,
                                selected = cell.date == state.selectedDate,
                                onClick = { onSelectDate(cell.date) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Selected Day Header
        item(key = "mobile_day_header") {
            Column(modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    text = formatFullPanelDate(state.selectedDate),
                    style = ArflixTypography.sectionTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                    color = TextPrimary
                )
                Text(
                    text = if (relative != null) "$relative · $countText" else countText,
                    style = ArflixTypography.caption.copy(fontSize = 12.sp),
                    color = if (state.selectedDate == state.today) Pink else TextSecondary
                )
            }
        }

        if (selectedReleases.isEmpty()) {
            if (nextDate != null) {
                item(key = "mobile_day_next_airing") {
                    CalendarPillButton(
                        label = "Next airing: ${formatShortJumpDate(nextDate)}",
                        selected = false,
                        isTouch = true,
                        onClick = { onSelectDate(nextDate) }
                    )
                }
            }
        } else {
            itemsIndexed(selectedReleases, key = { _, r -> "mob_sel_${r.id}" }) { _, release ->
                val isFollowed = "${release.media.mediaType.name}:${release.media.id}" in state.followedKeys
                CalendarEpisodeRowCard(
                    release = release,
                    today = state.today,
                    watched = state.watched.isWatched(release),
                    isFollowed = isFollowed,
                    isTouch = true,
                    onToggleReminder = { onToggleReminder(release) },
                    onClick = { onOpenDetails(release.media.mediaType, release.media.id) }
                )
            }
        }

        if (upcomingInMonth.isNotEmpty()) {
            item(key = "mobile_month_upcoming_header") {
                Text(
                    text = "Coming up in ${month.format(DateTimeFormatter.ofPattern("MMMM", locale))}",
                    style = ArflixTypography.sectionTitle.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                    color = TextPrimary,
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
            itemsIndexed(upcomingInMonth, key = { _, r -> "mob_up_${r.id}" }) { _, release ->
                val isFollowed = "${release.media.mediaType.name}:${release.media.id}" in state.followedKeys
                CalendarEpisodeRowCard(
                    release = release,
                    today = state.today,
                    watched = state.watched.isWatched(release),
                    isFollowed = isFollowed,
                    isTouch = true,
                    datePrefix = formatDayHeading(release.date, state.today),
                    onToggleReminder = { onToggleReminder(release) },
                    onClick = { onOpenDetails(release.media.mediaType, release.media.id) }
                )
            }
        }
    }
}

@Composable
private fun MobileMonthCell(
    cell: MonthGridCell,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .aspectRatio(0.74f)
            .clip(shape)
            .background(if (cell.inMonth) CalendarCardBg else Color.Transparent)
            .then(
                if (selected) Modifier.border(2.dp, Pink, shape)
                else Modifier
            )
            .clickable(onClick = onClick)
    ) {
        if (cell.leadPoster != null) {
            AsyncImage(
                model = cell.leadPoster,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (cell.inMonth) 1f else 0.35f)
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.68f),
                            0.55f to Color.Transparent
                        )
                    )
            )
        }
        Text(
            text = cell.date.dayOfMonth.toString(),
            fontSize = 11.sp,
            fontWeight = if (cell.isToday || cell.releases.isNotEmpty()) FontWeight.Bold else FontWeight.SemiBold,
            color = when {
                cell.isToday -> Color.Black
                cell.inMonth -> TextPrimary
                else -> TextSecondary.copy(alpha = 0.5f)
            },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp)
                .then(
                    if (cell.isToday) {
                        Modifier
                            .clip(CircleShape)
                            .background(Pink)
                    } else Modifier
                )
                .padding(horizontal = if (cell.isToday) 5.dp else 2.dp, vertical = 1.dp)
        )
        if (cell.overflow > 0) {
            Text(
                text = "+${cell.overflow}",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }
    }
}
