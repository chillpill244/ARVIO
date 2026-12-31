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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.arflix.tv.data.model.CalendarCard
import com.arflix.tv.data.model.CalendarRelease
import com.arflix.tv.data.model.CalendarReleaseKind
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.episodeCode
import com.arflix.tv.data.model.isNewSeasonPremiere
import com.arflix.tv.data.model.isPremiere
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

internal val CalendarPillBg = Color(0xCC1B1C1E)
internal val CalendarCardBg = Color(0xFF1A1B1E)
internal val EpisodeAccentColor = Color(0xFF4FC3F7)
internal val MovieBadgeColor = Color(0xFFB45309)
internal val MovieAccentColor = Color(0xFFFFB74D)
internal val PremiereBadgeColor = Color(0xFF7C3AED)
internal val NewSeasonBadgeColor = Color(0xFFB45309)
internal val WatchedBadgeColor = Color(0xFF2E7D32)
internal val UpcomingChipBg = Color(0xFF2A2B30)
internal const val PAST_DAY_ALPHA = 0.55f

@Composable
internal fun CalendarPillButton(
    label: String,
    selected: Boolean,
    isTouch: Boolean,
    transparentUnselected: Boolean = false,
    leadingIcon: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> if (isTouch) Color.White else Color.White.copy(alpha = 0.24f)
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
            .heightIn(min = if (isTouch) 36.dp else 32.dp)
            .clip(CircleShape)
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(horizontal = if (isTouch) 13.dp else 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
internal fun CalendarDateBadge(
    date: LocalDate,
    today: LocalDate,
    width: Dp,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val locale = remember { Locale.getDefault() }
    val isToday = date == today
    val weekday = remember(date, isToday, locale) {
        if (isToday) "TODAY"
        else date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).uppercase(locale)
    }
    val month = remember(date, locale) {
        date.month.getDisplayName(TextStyle.SHORT, locale).uppercase(locale)
    }
    Column(
        modifier = modifier
            .width(width)
            .alpha(if (date.isBefore(today)) PAST_DAY_ALPHA else 1f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = weekday,
            fontSize = if (compact) 10.sp else 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp,
            color = if (isToday) Pink else TextSecondary,
            maxLines = 1
        )
        Text(
            text = date.dayOfMonth.toString(),
            fontSize = if (compact) 24.sp else 28.sp,
            fontWeight = FontWeight.Bold,
            color = if (isToday) Pink else TextPrimary,
            maxLines = 1
        )
        Text(
            text = month,
            fontSize = if (compact) 10.sp else 11.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            color = TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
internal fun CalendarStatusChip(
    release: CalendarRelease,
    today: LocalDate,
    watched: Boolean,
    showAired: Boolean = true,
    modifier: Modifier = Modifier
) {
    val hasAired = !release.date.isAfter(today)
    val daysUntil = ChronoUnit.DAYS.between(today, release.date)
    val countdown = when {
        daysUntil == 0L -> "Today"
        daysUntil == 1L -> "Tomorrow"
        daysUntil in 2L..30L -> "In ${daysUntil}d"
        else -> release.date.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))
    }

    val (label, bg, fg) = when {
        watched -> Triple("Watched", WatchedBadgeColor.copy(alpha = 0.9f), Color.White)
        release.isPremiere() -> Triple("Premiere", PremiereBadgeColor, Color.White)
        release.isNewSeasonPremiere() -> Triple(
            if (hasAired) "New season" else countdown,
            NewSeasonBadgeColor,
            Color.White
        )
        release.kind == CalendarReleaseKind.MOVIE -> Triple(
            if (hasAired) "Movie · Out" else "Movie · $countdown",
            MovieAccentColor.copy(alpha = 0.22f),
            MovieAccentColor
        )
        !hasAired -> Triple(countdown, UpcomingChipBg, TextPrimary)
        showAired -> Triple("Aired", Color.Transparent, TextSecondary)
        else -> return
    }

    Text(
        text = label,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = fg,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .padding(
                horizontal = if (bg == Color.Transparent) 0.dp else 6.dp,
                vertical = 2.dp
            )
    )
}

@Composable
internal fun CalendarEpisodeTileCard(
    card: CalendarCard,
    today: LocalDate,
    isFollowed: Boolean,
    modifier: Modifier = Modifier,
    onToggleReminder: () -> Unit,
    onClick: () -> Unit
) {
    val lead = card.lead
    val imageUrl = lead.stillUrl?.takeIf { it.isNotBlank() }
        ?: card.media.backdrop?.takeIf { it.isNotBlank() }
        ?: card.media.image
    var focused by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .width(268.dp)
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(12.dp))
            .background(CalendarCardBg)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.1f),
                shape = RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
    ) {
        if (imageUrl.isNotBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = card.media.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.25f to Color.Transparent,
                        0.72f to Color.Black.copy(alpha = 0.68f),
                        1f to Color.Black.copy(alpha = 0.92f)
                    )
                )
        )

        // Top row: status chip left, reminder bell right (if upcoming & unwatched)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopStart)
                .padding(8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CalendarStatusChip(
                release = lead,
                today = today,
                watched = card.watched,
                showAired = false
            )
            if (!card.watched && lead.date >= today) {
                var bellFocused by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                bellFocused -> Color.White
                                isFollowed -> Pink.copy(alpha = 0.92f)
                                else -> Color.Black.copy(alpha = 0.6f)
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
                        tint = if (bellFocused || (isFollowed && !bellFocused)) Color.Black else Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Bottom metadata block matching NuvioTV / NuvioMobile EpisodeCard
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            val codeText = lead.episodeCode() ?: if (lead.kind == CalendarReleaseKind.MOVIE) "MOVIE" else null
            if (codeText != null) {
                Text(
                    text = codeText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (lead.kind == CalendarReleaseKind.MOVIE) MovieAccentColor else EpisodeAccentColor,
                    maxLines = 1
                )
            }
            Text(
                text = card.media.title,
                style = ArflixTypography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (lead.kind == CalendarReleaseKind.EPISODE && !lead.episodeTitle.isNullOrBlank()) {
                Text(
                    text = lead.episodeTitle,
                    style = ArflixTypography.caption.copy(fontSize = 11.sp),
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun CalendarEpisodeRowCard(
    release: CalendarRelease,
    today: LocalDate,
    watched: Boolean,
    isFollowed: Boolean,
    isTouch: Boolean,
    thumbnailWidth: Dp = if (isTouch) 104.dp else 112.dp,
    datePrefix: String? = null,
    modifier: Modifier = Modifier,
    onToggleReminder: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val thumb = release.stillUrl?.takeIf { it.isNotBlank() }
        ?: release.media.backdrop?.takeIf { it.isNotBlank() }
        ?: release.media.image
    val subtitle = if (release.kind == CalendarReleaseKind.EPISODE) {
        buildString {
            if (datePrefix != null) append("$datePrefix · ")
            append(release.episodeCode().orEmpty())
            release.episodeTitle?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
    } else {
        if (datePrefix != null) "$datePrefix · Movie release" else "Movie release"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    focused -> Color.White.copy(alpha = 0.16f)
                    else -> Color.White.copy(alpha = 0.04f)
                }
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.07f),
                shape = RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(if (isTouch) 8.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .width(thumbnailWidth)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.08f))
        ) {
            if (thumb.isNotBlank()) {
                AsyncImage(
                    model = thumb,
                    contentDescription = release.media.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = release.media.title,
                style = ArflixTypography.body.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = if (isTouch) 14.sp else 14.sp
                ),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = ArflixTypography.caption.copy(fontSize = 12.sp),
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            CalendarStatusChip(
                release = release,
                today = today,
                watched = watched,
                showAired = true
            )
        }
        if (!watched && release.date >= today) {
            var bellFocused by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            bellFocused -> Color.White
                            isFollowed -> Pink.copy(alpha = 0.2f)
                            else -> Color.Transparent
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
                    tint = when {
                        bellFocused -> Color.Black
                        isFollowed -> Pink
                        else -> TextSecondary
                    },
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
internal fun CalendarFilterDialog(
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
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.65f))
                .clickable(onClick = onDismiss)
                .then(if (isTouch) Modifier else Modifier.padding(vertical = 24.dp, horizontal = 24.dp)),
            contentAlignment = if (isTouch) Alignment.BottomCenter else Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .then(
                        if (isTouch) {
                            Modifier
                                .fillMaxWidth()
                                .widthIn(max = 520.dp)
                                .heightIn(max = 600.dp)
                                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                        } else {
                            Modifier
                                .width(380.dp)
                                .heightIn(max = 560.dp)
                                .clip(RoundedCornerShape(16.dp))
                        }
                    )
                    .background(Color(0xFF18181B))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(if (isTouch) 20.dp else 16.dp))
                    .clickable(enabled = false) {}
                    .then(if (isTouch) Modifier.navigationBarsPadding() else Modifier)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = if (isTouch) 12.dp else 20.dp,
                        bottom = if (isTouch) 36.dp else 28.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isTouch) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .background(Color.White.copy(alpha = 0.3f), CircleShape)
                        )
                    }
                }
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

internal fun formatDayHeading(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
}

internal fun formatFullPanelDate(date: LocalDate): String {
    val pattern = if (date.year == LocalDate.now().year) "EEEE, MMMM d" else "EEEE, MMMM d, yyyy"
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}

internal fun formatShortJumpDate(date: LocalDate): String {
    val pattern = if (date.year == LocalDate.now().year) "EEE, MMM d" else "EEE, MMM d, yyyy"
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}

internal fun formatRelativeDay(date: LocalDate, today: LocalDate): String? = when (date) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> null
}

internal fun releaseCountText(count: Int, isRefreshing: Boolean): String = when {
    count == 1 -> "1 release"
    count > 1 -> "$count releases"
    isRefreshing -> "Updating…"
    else -> "Nothing scheduled"
}
