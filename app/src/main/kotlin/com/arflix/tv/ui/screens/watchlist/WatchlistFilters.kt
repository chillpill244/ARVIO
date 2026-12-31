package com.arflix.tv.ui.screens.watchlist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import java.util.Locale

enum class WatchlistLayoutMode(val label: String) {
    GRID("Grid"),
    ROWS("Rows")
}

enum class WatchlistTypeFilter(val label: String) {
    ALL("All types"),
    MOVIE("Movies"),
    TV("Series")
}

enum class WatchlistSortOption(val label: String, val shortLabel: String) {
    DEFAULT("Default order", "Default"),
    ADDED_DESC("Recently added", "Newest added"),
    ADDED_ASC("Oldest added", "Oldest added"),
    RELEASED_DESC("Newest release", "Newest year"),
    RELEASED_ASC("Oldest release", "Oldest year"),
    RATING_DESC("Highest rated", "Top rated"),
    TITLE_ASC("Title A–Z", "A–Z"),
    TITLE_DESC("Title Z–A", "Z–A")
}

enum class WatchlistWatchedFilter(val label: String) {
    ALL("All"),
    UNWATCHED("Unwatched"),
    WATCHED("Watched")
}

enum class WatchlistSourceFilter(val id: String, val label: String) {
    ALL("all", "All sources"),
    LOCAL("local", "MUVIO"),
    TRAKT("trakt", "Trakt"),
    SIMKL("simkl", "SIMKL")
}

data class WatchlistFilterOption(
    val key: String,
    val label: String,
    val count: Int
)

internal val WatchlistGenreNames: Map<Int, String> = mapOf(
    28 to "Action",
    12 to "Adventure",
    16 to "Animation",
    35 to "Comedy",
    80 to "Crime",
    99 to "Documentary",
    18 to "Drama",
    10751 to "Family",
    14 to "Fantasy",
    36 to "History",
    27 to "Horror",
    10402 to "Music",
    9648 to "Mystery",
    10749 to "Romance",
    878 to "Sci-Fi",
    10770 to "TV Movie",
    53 to "Thriller",
    10752 to "War",
    37 to "Western",
    10759 to "Action & Adventure",
    10762 to "Kids",
    10763 to "News",
    10764 to "Reality",
    10765 to "Sci-Fi & Fantasy",
    10766 to "Soap",
    10767 to "Talk",
    10768 to "War & Politics"
)

private val LeadingTitleArticle = Regex("^(the|an|a)\\s+", RegexOption.IGNORE_CASE)
private val YearDigitsRegex = Regex("""\b(19|20)\d{2}\b""")

internal fun watchlistItemKey(item: MediaItem): String = "${item.mediaType.name}:${item.id}"

internal fun watchlistReleaseYear(item: MediaItem, yearOverrides: Map<String, String>): String? {
    val raw = item.year.takeIf { it.isNotBlank() }
        ?: item.releaseDate?.take(4)?.takeIf { it.isNotBlank() }
        ?: yearOverrides[watchlistItemKey(item)]
        ?: return null
    return YearDigitsRegex.find(raw)?.value
}

internal fun watchlistItemGenres(item: MediaItem, genreOverrides: Map<String, List<Int>>): List<String> {
    val ids = if (item.genreIds.isNotEmpty()) item.genreIds else genreOverrides[watchlistItemKey(item)].orEmpty()
    return ids.mapNotNull { WatchlistGenreNames[it] }.distinct()
}

internal fun watchlistItemRating(item: MediaItem): Float {
    val tmdb = item.tmdbRating.toFloatOrNull()
    val imdb = item.imdbRating.toFloatOrNull()
    val generic = item.rating.toFloatOrNull()
    return imdb ?: tmdb ?: generic ?: 0f
}

private fun titleSortKey(item: MediaItem): String =
    item.title.trim().lowercase(Locale.ROOT).replace(LeadingTitleArticle, "")

internal fun sortWatchlistItems(
    items: List<MediaItem>,
    sortOption: WatchlistSortOption,
    yearOverrides: Map<String, String>
): List<MediaItem> = when (sortOption) {
    WatchlistSortOption.DEFAULT -> items.sortedWith(
        compareBy<MediaItem> { it.sourceOrder }
            .thenByDescending { it.addedAt }
            .thenBy { titleSortKey(it) }
    )
    WatchlistSortOption.ADDED_DESC -> items.sortedWith(
        compareByDescending<MediaItem> { it.addedAt }
            .thenBy { it.sourceOrder }
            .thenBy { titleSortKey(it) }
    )
    WatchlistSortOption.ADDED_ASC -> items.sortedWith(
        compareBy<MediaItem> { if (it.addedAt <= 0L) Long.MAX_VALUE else it.addedAt }
            .thenByDescending { it.sourceOrder }
            .thenBy { titleSortKey(it) }
    )
    WatchlistSortOption.RELEASED_DESC -> items.sortedWith(
        compareByDescending<MediaItem> { watchlistReleaseYear(it, yearOverrides)?.toIntOrNull() ?: 0 }
            .thenBy { titleSortKey(it) }
    )
    WatchlistSortOption.RELEASED_ASC -> items.sortedWith(
        compareBy<MediaItem> { watchlistReleaseYear(it, yearOverrides)?.toIntOrNull() ?: Int.MAX_VALUE }
            .thenBy { titleSortKey(it) }
    )
    WatchlistSortOption.RATING_DESC -> items.sortedWith(
        compareByDescending<MediaItem> { watchlistItemRating(it) }
            .thenBy { titleSortKey(it) }
    )
    WatchlistSortOption.TITLE_ASC -> items.sortedWith(
        compareBy<MediaItem> { titleSortKey(it) }
            .thenBy { it.id }
    )
    WatchlistSortOption.TITLE_DESC -> items.sortedWith(
        compareByDescending<MediaItem> { titleSortKey(it) }
            .thenBy { it.id }
    )
}

@Composable
internal fun WatchlistFilterDialog(
    uiState: WatchlistUiState,
    isTouch: Boolean,
    onSelectSort: (WatchlistSortOption) -> Unit,
    onSelectType: (WatchlistTypeFilter) -> Unit,
    onSelectWatched: (WatchlistWatchedFilter) -> Unit,
    onSelectSource: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onSelectYear: (String?) -> Unit,
    onSelectLayout: (WatchlistLayoutMode) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val firstOptionFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!isTouch) {
            delay(60)
            runCatching { firstOptionFocusRequester.requestFocus() }
        }
    }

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
                                .heightIn(max = 640.dp)
                                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                        } else {
                            Modifier
                                .width(420.dp)
                                .heightIn(max = 600.dp)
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
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        text = "Filter & sort watchlist",
                        style = ArflixTypography.sectionTitle.copy(fontSize = 18.sp),
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    var closeFocused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(if (closeFocused) Color.White else Color.Transparent)
                            .onFocusChanged { closeFocused = it.isFocused }
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Close",
                            tint = if (closeFocused) Color.Black else TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                FilterGroupTitle("Layout")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WatchlistLayoutMode.entries.forEachIndexed { idx, mode ->
                        FilterChipPill(
                            label = mode.label,
                            selected = uiState.layoutMode == mode,
                            onClick = { onSelectLayout(mode) },
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) Modifier.focusRequester(firstOptionFocusRequester) else Modifier)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                FilterGroupTitle("Type")
                val movieCount = uiState.movies.size
                val seriesCount = uiState.series.size
                FilterOptionRow(
                    label = "All types",
                    trailing = "${uiState.allItems.size}",
                    selected = uiState.typeFilter == WatchlistTypeFilter.ALL,
                    onClick = { onSelectType(WatchlistTypeFilter.ALL) }
                )
                FilterOptionRow(
                    label = "Movies",
                    trailing = "$movieCount",
                    selected = uiState.typeFilter == WatchlistTypeFilter.MOVIE,
                    onClick = { onSelectType(WatchlistTypeFilter.MOVIE) }
                )
                FilterOptionRow(
                    label = "Series",
                    trailing = "$seriesCount",
                    selected = uiState.typeFilter == WatchlistTypeFilter.TV,
                    onClick = { onSelectType(WatchlistTypeFilter.TV) }
                )

                if (uiState.availableSources.size > 2) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FilterGroupTitle("Source")
                    uiState.sourceOptions.forEach { opt ->
                        FilterOptionRow(
                            label = opt.label,
                            trailing = "${opt.count}",
                            selected = uiState.selectedSourceId == opt.key,
                            onClick = { onSelectSource(opt.key) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                FilterGroupTitle("Watched")
                WatchlistWatchedFilter.entries.forEach { wf ->
                    FilterOptionRow(
                        label = wf.label,
                        trailing = null,
                        selected = uiState.watchedFilter == wf,
                        onClick = { onSelectWatched(wf) }
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                FilterGroupTitle("Sort by")
                WatchlistSortOption.entries.forEach { sort ->
                    FilterOptionRow(
                        label = sort.label,
                        trailing = null,
                        selected = uiState.sortOption == sort,
                        onClick = { onSelectSort(sort) }
                    )
                }

                if (uiState.genreOptions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FilterGroupTitle("Genre")
                    FilterOptionRow(
                        label = "All genres",
                        trailing = null,
                        selected = uiState.selectedGenre == null,
                        onClick = { onSelectGenre(null) }
                    )
                    uiState.genreOptions.forEach { opt ->
                        FilterOptionRow(
                            label = opt.label,
                            trailing = "${opt.count}",
                            selected = uiState.selectedGenre == opt.key,
                            onClick = { onSelectGenre(opt.key) }
                        )
                    }
                }

                if (uiState.yearOptions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FilterGroupTitle("Year")
                    FilterOptionRow(
                        label = "All years",
                        trailing = null,
                        selected = uiState.selectedYear == null,
                        onClick = { onSelectYear(null) }
                    )
                    uiState.yearOptions.take(20).forEach { opt ->
                        FilterOptionRow(
                            label = opt.label,
                            trailing = "${opt.count}",
                            selected = uiState.selectedYear == opt.key,
                            onClick = { onSelectYear(opt.key) }
                        )
                    }
                }

                if (uiState.hasActiveFilter) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FilterChipPill(
                        label = "Clear filters",
                        selected = false,
                        onClick = onClearAll,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterGroupTitle(text: String) {
    Text(
        text = text.uppercase(Locale.ROOT),
        style = ArflixTypography.label.copy(fontSize = 11.sp, letterSpacing = 0.8.sp),
        color = TextSecondary
    )
}

@Composable
internal fun FilterChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(
                when {
                    focused -> Color.White
                    selected -> Color.White.copy(alpha = 0.22f)
                    else -> Color.White.copy(alpha = 0.08f)
                }
            )
            .border(
                width = 1.dp,
                color = if (selected && !focused) Pink.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.1f),
                shape = CircleShape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (focused) Color.Black else Color.White,
            maxLines = 1
        )
    }
}

@Composable
private fun FilterOptionRow(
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
