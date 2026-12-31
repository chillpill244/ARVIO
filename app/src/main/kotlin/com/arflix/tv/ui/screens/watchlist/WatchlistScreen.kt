package com.arflix.tv.ui.screens.watchlist

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.arflix.tv.data.db.DownloadEntity
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.ui.components.AppTopBar
import com.arflix.tv.ui.components.AppTopBarContentTopInset
import com.arflix.tv.ui.components.CardLayoutMode
import com.arflix.tv.ui.components.LocalAppBottomBarPadding
import com.arflix.tv.ui.components.LoadingIndicator
import com.arflix.tv.ui.components.MediaCard
import com.arflix.tv.ui.components.SidebarItem
import com.arflix.tv.ui.components.Toast
import com.arflix.tv.ui.components.ToastType as ComponentToastType
import com.arflix.tv.ui.components.rememberCardLayoutMode
import com.arflix.tv.ui.components.topBarFocusedItem
import com.arflix.tv.ui.components.topBarMaxIndex
import com.arflix.tv.ui.screens.downloads.DownloadsTab
import com.arflix.tv.ui.screens.downloads.DownloadsViewModel
import com.arflix.tv.ui.screens.watchlist.calendar.LibraryCalendarPane
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.ui.theme.appBackgroundDark
import com.arflix.tv.util.LocalDeviceType
import com.arflix.tv.util.tr
import kotlinx.coroutines.delay

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun WatchlistScreen(
    viewModel: WatchlistViewModel = hiltViewModel(),
    downloadsViewModel: DownloadsViewModel = hiltViewModel(),
    initialTab: Int = 0,
    currentProfile: com.arflix.tv.data.model.Profile? = null,
    onNavigateToDetails: (MediaType, Int) -> Unit = { _, _ -> },
    onNavigateToHome: () -> Unit = {},
    onNavigateToSearch: () -> Unit = {},
    onNavigateToTv: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToDownloadedEpisodes: (tmdbId: Int, title: String) -> Unit = { _, _ -> },
    onNavigateToPlayer: (DownloadEntity) -> Unit = {},
    onSwitchProfile: () -> Unit = {},
    onBack: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val logoUrls by viewModel.logoUrls.collectAsStateWithLifecycle()
    val downloadsUiState by downloadsViewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab) }
    val isMobile = LocalDeviceType.current.isTouchDevice()
    val usePosterCards = rememberCardLayoutMode() == CardLayoutMode.POSTER
    // Match HomeScreen exact card sizes (poster / landscape, TV / mobile).
    val cardWidth: Dp = if (usePosterCards) {
        if (isMobile) 120.dp else 105.dp
    } else {
        if (isMobile) 200.dp else 210.dp
    }
    var filterDialogOpen by remember { mutableStateOf(false) }

    var isSidebarFocused by remember { mutableStateOf(false) }
    var isTabBarFocused by remember { mutableStateOf(false) }
    var focusedTvTabPos by remember { mutableIntStateOf(if (initialTab == 2) 1 else 0) }
    val hasProfile = currentProfile != null
    val maxSidebarIndex = topBarMaxIndex(hasProfile)
    var sidebarFocusIndex by remember { mutableIntStateOf(if (hasProfile) 3 else 2) }
    val rootFocusRequester = remember { FocusRequester() }
    val calendarFocusRequester = remember { FocusRequester() }
    val watchlistControlsFocusRequester = remember { FocusRequester() }
    val firstContentFocusRequester = remember { FocusRequester() }

    val filteredItems = uiState.filteredItems
    val filteredMovies = uiState.filteredMovies
    val filteredSeries = uiState.filteredSeries
    val totalRawItems = uiState.allItems.size

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(selectedTab, uiState.isLoading, totalRawItems) {
        if (isMobile) return@LaunchedEffect
        if (selectedTab == 2) {
            isSidebarFocused = false
            isTabBarFocused = false
            delay(80)
            runCatching { calendarFocusRequester.requestFocus() }
        } else if (selectedTab == 0 && !uiState.isLoading && !isSidebarFocused && !isTabBarFocused) {
            delay(80)
            if (totalRawItems > 0) {
                runCatching { watchlistControlsFocusRequester.requestFocus() }
            } else {
                isSidebarFocused = true
                sidebarFocusIndex = if (hasProfile) 3 else SidebarItem.WATCHLIST.ordinal
                runCatching { rootFocusRequester.requestFocus() }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(appBackgroundDark())
            .focusRequester(rootFocusRequester)
            .focusable()
            .onKeyEvent { event ->
                if (isMobile) return@onKeyEvent false
                // Let Calendar and Watchlist panes handle native D-pad focus when inside them;
                // Back returns cleanly to the tab bar.
                if (!isSidebarFocused && !isTabBarFocused) {
                    if (event.type == KeyEventType.KeyDown && (event.key == Key.Back || event.key == Key.Escape)) {
                        isTabBarFocused = true
                        focusedTvTabPos = if (selectedTab == 2) 1 else 0
                        runCatching { rootFocusRequester.requestFocus() }
                        return@onKeyEvent true
                    }
                    return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.Back, Key.Escape -> {
                            if (isSidebarFocused) {
                                onBack()
                            } else {
                                isTabBarFocused = false
                                isSidebarFocused = true
                            }
                            true
                        }
                        Key.DirectionLeft -> {
                            when {
                                isTabBarFocused -> focusedTvTabPos = (focusedTvTabPos - 1).coerceAtLeast(0)
                                sidebarFocusIndex > 0 -> sidebarFocusIndex = (sidebarFocusIndex - 1).coerceIn(0, maxSidebarIndex)
                            }
                            true
                        }
                        Key.DirectionRight -> {
                            when {
                                isTabBarFocused -> focusedTvTabPos = (focusedTvTabPos + 1).coerceAtMost(1)
                                sidebarFocusIndex < maxSidebarIndex -> sidebarFocusIndex = (sidebarFocusIndex + 1).coerceIn(0, maxSidebarIndex)
                            }
                            true
                        }
                        Key.DirectionUp -> {
                            if (isTabBarFocused) {
                                isTabBarFocused = false
                                isSidebarFocused = true
                            }
                            true
                        }
                        Key.DirectionDown -> {
                            when {
                                isSidebarFocused -> {
                                    isSidebarFocused = false
                                    isTabBarFocused = true
                                    focusedTvTabPos = if (selectedTab == 2) 1 else 0
                                }
                                isTabBarFocused -> {
                                    isTabBarFocused = false
                                    if (selectedTab == 2) {
                                        runCatching { calendarFocusRequester.requestFocus() }
                                    } else {
                                        runCatching { watchlistControlsFocusRequester.requestFocus() }
                                    }
                                }
                            }
                            true
                        }
                        Key.Enter, Key.DirectionCenter -> {
                            if (isSidebarFocused) {
                                if (hasProfile && sidebarFocusIndex == 0) {
                                    onSwitchProfile()
                                } else {
                                    when (topBarFocusedItem(sidebarFocusIndex, hasProfile)) {
                                        SidebarItem.SEARCH -> onNavigateToSearch()
                                        SidebarItem.HOME -> onNavigateToHome()
                                        SidebarItem.WATCHLIST -> {}
                                        SidebarItem.TV -> onNavigateToTv()
                                        SidebarItem.SETTINGS -> onNavigateToSettings()
                                        null -> Unit
                                    }
                                }
                            } else if (isTabBarFocused) {
                                isTabBarFocused = false
                                if (focusedTvTabPos == 1) {
                                    selectedTab = 2
                                } else {
                                    selectedTab = 0
                                    runCatching { watchlistControlsFocusRequester.requestFocus() }
                                }
                            }
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        if (!isMobile) {
            AppTopBar(
                selectedItem = SidebarItem.WATCHLIST,
                isFocused = isSidebarFocused,
                focusedIndex = sidebarFocusIndex,
                profile = currentProfile
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = if (isMobile) 0.dp else AppTopBarContentTopInset)
        ) {
            // Segmented control:
            // Mobile: Watchlist (0) | Downloads (1) | Calendar (2)
            // TV:     Watchlist (0) | Calendar (2)
            val tabs = if (isMobile) {
                listOf(0 to tr("Watchlist"), 1 to tr("Downloads"), 2 to "Calendar")
            } else {
                listOf(0 to tr("Watchlist"), 2 to "Calendar")
            }

            if (isMobile) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.1f))
                        .padding(4.dp)
                ) {
                    tabs.forEach { (tabId, label) ->
                        val isSelected = selectedTab == tabId
                        val bgColor by animateColorAsState(
                            targetValue = if (isSelected) Color.White else Color.Transparent,
                            animationSpec = tween(durationMillis = 180),
                            label = "tabBg$tabId"
                        )
                        val textColor by animateColorAsState(
                            targetValue = if (isSelected) Color(0xFF111111) else Color.White.copy(alpha = 0.45f),
                            animationSpec = tween(durationMillis = 180),
                            label = "tabText$tabId"
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(bgColor)
                                .clickable { selectedTab = tabId }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = ArflixTypography.label.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = textColor
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 32.dp, end = 32.dp, top = 8.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        tabs.forEachIndexed { pos, (tabId, label) ->
                            val isSelected = selectedTab == tabId
                            val tabFocused = isTabBarFocused && focusedTvTabPos == pos
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        when {
                                            tabFocused -> Color.White
                                            isSelected -> Color.White.copy(alpha = 0.22f)
                                            else -> Color.Transparent
                                        }
                                    )
                                    .clickable {
                                        isSidebarFocused = false
                                        isTabBarFocused = false
                                        focusedTvTabPos = pos
                                        selectedTab = tabId
                                    }
                                    .padding(horizontal = 18.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    style = ArflixTypography.label.copy(
                                        fontWeight = if (isSelected || tabFocused) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (tabFocused) Color(0xFF111111) else Color.White
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (selectedTab == 0 && totalRawItems > 0) {
                        val countLabel = if (uiState.hasActiveFilter) {
                            "${filteredItems.size} of $totalRawItems titles"
                        } else {
                            "$totalRawItems titles"
                        }
                        Text(
                            text = countLabel,
                            style = ArflixTypography.caption.copy(fontSize = 13.sp),
                            color = TextSecondary
                        )
                    }
                }
            }

            if (selectedTab == 2) {
                LibraryCalendarPane(
                    onOpenDetails = { type, id -> onNavigateToDetails(type, id) },
                    modifier = Modifier.weight(1f),
                    initialFocusRequester = calendarFocusRequester,
                    onExitUp = {
                        isTabBarFocused = true
                        focusedTvTabPos = 1
                        runCatching { rootFocusRequester.requestFocus() }
                    }
                )
            } else if (isMobile && selectedTab == 1) {
                DownloadsTab(
                    uiState = downloadsUiState,
                    onPlayMovie = { onNavigateToPlayer(it) },
                    onSeriesClick = { tmdbId, title -> onNavigateToDownloadedEpisodes(tmdbId, title) },
                    onPause = { downloadsViewModel.pause(it) },
                    onResume = { downloadsViewModel.resume(it) },
                    onCancel = { downloadsViewModel.cancel(it) },
                    onDelete = { downloadsViewModel.delete(it) },
                    onRetry = { downloadsViewModel.retry(it) },
                    onDeleteAllSeries = { downloadsViewModel.deleteAllForSeries(it) }
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = if (isMobile) 16.dp else 32.dp)
                ) {
                    if (totalRawItems > 0) {
                        WatchlistControlsBar(
                            uiState = uiState,
                            isMobile = isMobile,
                            initialFocusRequester = if (!isMobile) watchlistControlsFocusRequester else null,
                            onExitUp = if (!isMobile) {
                                {
                                    isTabBarFocused = true
                                    focusedTvTabPos = 0
                                    runCatching { rootFocusRequester.requestFocus() }
                                }
                            } else null,
                            onExitDown = if (!isMobile) {
                                {
                                    runCatching { firstContentFocusRequester.requestFocus() }.isSuccess
                                }
                            } else null,
                            onSelectType = viewModel::setTypeFilter,
                            onCycleSort = {
                                val all = WatchlistSortOption.entries
                                val next = all[(all.indexOf(uiState.sortOption) + 1) % all.size]
                                viewModel.setSortOption(next)
                            },
                            onCycleWatched = {
                                val all = WatchlistWatchedFilter.entries
                                val next = all[(all.indexOf(uiState.watchedFilter) + 1) % all.size]
                                viewModel.setWatchedFilter(next)
                            },
                            onToggleLayout = viewModel::toggleLayoutMode,
                            onOpenFilters = { filterDialogOpen = true },
                            onSearchQueryChange = viewModel::setSearchQuery,
                            onClearFilters = {
                                if (!isMobile) {
                                    runCatching { watchlistControlsFocusRequester.requestFocus() }
                                }
                                viewModel.clearFilters()
                            }
                        )
                        Spacer(modifier = Modifier.height(if (isMobile) 10.dp else 14.dp))
                    }

                    when {
                        uiState.isLoading -> {
                            Box(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                LoadingIndicator(color = Pink, size = 64.dp)
                            }
                        }
                        totalRawItems == 0 -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.Outlined.Bookmark,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.2f),
                                        modifier = Modifier.size(80.dp)
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        text = tr("Your watchlist is empty"),
                                        style = ArflixTypography.body,
                                        color = Color.White.copy(alpha = 0.5f)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = tr("Add movies and shows for later"),
                                        style = ArflixTypography.caption,
                                        color = Color.White.copy(alpha = 0.3f)
                                    )
                                }
                            }
                        }
                        filteredItems.isEmpty() -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = "No titles match your filters",
                                        style = ArflixTypography.sectionTitle.copy(fontSize = 18.sp),
                                        color = TextPrimary
                                    )
                                    FilterChipPill(
                                        label = "Clear filters",
                                        selected = false,
                                        modifier = if (!isMobile) Modifier.focusRequester(firstContentFocusRequester) else Modifier,
                                        onClick = {
                                            if (!isMobile) {
                                                runCatching { watchlistControlsFocusRequester.requestFocus() }
                                            }
                                            viewModel.clearFilters()
                                        }
                                    )
                                }
                            }
                        }
                        uiState.layoutMode == WatchlistLayoutMode.GRID -> {
                            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                val gap = if (isMobile) 12.dp else 14.dp
                                val cols = ((maxWidth + gap) / (cardWidth + gap)).toInt().coerceAtLeast(1)
                                val gridContentWidth = (cardWidth * cols) + (gap * (cols - 1))
                                val sideInset = ((maxWidth - gridContentWidth) / 2).coerceAtLeast(0.dp)
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(cols),
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(
                                        start = sideInset,
                                        end = sideInset,
                                        top = 6.dp,
                                        bottom = 24.dp + LocalAppBottomBarPadding.current
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(gap),
                                    verticalArrangement = Arrangement.spacedBy(if (isMobile) 14.dp else 16.dp)
                                ) {
                                    itemsIndexed(
                                        items = filteredItems,
                                        key = { _, item -> "grid_${item.mediaType.name}_${item.id}" }
                                    ) { idx, item ->
                                        val isWatched = uiState.isItemWatched(item)
                                        val logoUrl = logoUrls["${item.mediaType}_${item.id}"]
                                        WatchlistMediaCard(
                                            item = item,
                                            width = cardWidth,
                                            isLandscape = !usePosterCards,
                                            logoUrl = logoUrl,
                                            isWatched = isWatched,
                                            isMobile = isMobile,
                                            modifier = if (idx == 0 && !isMobile) Modifier.focusRequester(firstContentFocusRequester) else Modifier,
                                            onClick = { onNavigateToDetails(item.mediaType, item.id) },
                                            onLongClick = { viewModel.removeFromWatchlist(item) }
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            val sections = buildList {
                                if (filteredMovies.isNotEmpty()) add("movies" to filteredMovies)
                                if (filteredSeries.isNotEmpty()) add("series" to filteredSeries)
                            }
                            val listState = rememberLazyListState()
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentPadding = PaddingValues(
                                    top = 4.dp,
                                    bottom = 24.dp + LocalAppBottomBarPadding.current
                                ),
                                verticalArrangement = Arrangement.spacedBy(if (isMobile) 20.dp else 18.dp)
                            ) {
                                itemsIndexed(
                                    items = sections,
                                    key = { _, (type, _) -> "row_$type" }
                                ) { sectionIdx, (sectionType, items) ->
                                    val title = if (sectionType == "movies") tr("Movies") else tr("Series")
                                    WatchlistItemsSection(
                                        title = "$title (${items.size})",
                                        items = items,
                                        uiState = uiState,
                                        logoUrls = logoUrls,
                                        cardWidth = cardWidth,
                                        isLandscape = !usePosterCards,
                                        isMobile = isMobile,
                                        firstItemFocusRequester = if (sectionIdx == 0 && !isMobile) firstContentFocusRequester else null,
                                        onItemClick = { item -> onNavigateToDetails(item.mediaType, item.id) },
                                        onItemLongPress = { item -> viewModel.removeFromWatchlist(item) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filterDialogOpen) {
            WatchlistFilterDialog(
                uiState = uiState,
                isTouch = isMobile,
                onSelectSort = viewModel::setSortOption,
                onSelectType = viewModel::setTypeFilter,
                onSelectWatched = viewModel::setWatchedFilter,
                onSelectSource = viewModel::setSourceFilter,
                onSelectGenre = viewModel::setGenreFilter,
                onSelectYear = viewModel::setYearFilter,
                onSelectLayout = viewModel::setLayoutMode,
                onClearAll = viewModel::clearFilters,
                onDismiss = { filterDialogOpen = false }
            )
        }

        uiState.toastMessage?.let { message ->
            Toast(
                message = message,
                type = when (uiState.toastType) {
                    ToastType.SUCCESS -> ComponentToastType.SUCCESS
                    ToastType.ERROR -> ComponentToastType.ERROR
                    ToastType.INFO -> ComponentToastType.INFO
                },
                isVisible = true,
                onDismiss = { viewModel.dismissToast() }
            )
        }
    }
}

@Composable
private fun WatchlistControlsBar(
    uiState: WatchlistUiState,
    isMobile: Boolean,
    initialFocusRequester: FocusRequester?,
    onExitUp: (() -> Unit)?,
    onExitDown: (() -> Boolean)?,
    onSelectType: (WatchlistTypeFilter) -> Unit,
    onCycleSort: () -> Unit,
    onCycleWatched: () -> Unit,
    onToggleLayout: () -> Unit,
    onOpenFilters: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearFilters: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { event ->
                if (!isMobile && event.type == KeyEventType.KeyDown) {
                    when {
                        onExitUp != null && event.key == Key.DirectionUp -> {
                            onExitUp()
                            true
                        }
                        onExitDown != null && event.key == Key.DirectionDown -> {
                            onExitDown()
                        }
                        else -> false
                    }
                } else false
            },
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isMobile) {
            // Compact search input for mobile
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (uiState.searchQuery.isEmpty()) {
                        Text(
                            text = "Search watchlist…",
                            style = ArflixTypography.body.copy(fontSize = 14.sp),
                            color = TextSecondary
                        )
                    }
                    BasicTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
                        cursorBrush = SolidColor(Pink),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (uiState.searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear search",
                        tint = TextSecondary,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { onSearchQueryChange("") }
                    )
                }
            }
        }

        // Scrollable chip/action row matching NuvioTV & NuvioMobile
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WatchlistActionPill(
                label = "All (${uiState.allItems.size})",
                selected = uiState.typeFilter == WatchlistTypeFilter.ALL,
                modifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier,
                onClick = { onSelectType(WatchlistTypeFilter.ALL) }
            )
            WatchlistActionPill(
                label = "Movies (${uiState.movies.size})",
                selected = uiState.typeFilter == WatchlistTypeFilter.MOVIE,
                onClick = { onSelectType(WatchlistTypeFilter.MOVIE) }
            )
            WatchlistActionPill(
                label = "Series (${uiState.series.size})",
                selected = uiState.typeFilter == WatchlistTypeFilter.TV,
                onClick = { onSelectType(WatchlistTypeFilter.TV) }
            )
            WatchlistActionPill(
                label = uiState.sortOption.shortLabel,
                selected = uiState.sortOption != WatchlistSortOption.DEFAULT,
                leadingIcon = Icons.Default.SwapVert,
                onClick = onCycleSort
            )
            WatchlistActionPill(
                label = when (uiState.watchedFilter) {
                    WatchlistWatchedFilter.ALL -> "Watched: All"
                    WatchlistWatchedFilter.UNWATCHED -> "Unwatched"
                    WatchlistWatchedFilter.WATCHED -> "Watched"
                },
                selected = uiState.watchedFilter != WatchlistWatchedFilter.ALL,
                onClick = onCycleWatched
            )
            WatchlistActionPill(
                label = if (uiState.activeFilterCount > 0) "Filter (${uiState.activeFilterCount})" else "Filter",
                selected = uiState.activeFilterCount > 0,
                leadingIcon = Icons.Default.FilterList,
                onClick = onOpenFilters
            )
            WatchlistActionPill(
                label = if (uiState.layoutMode == WatchlistLayoutMode.GRID) "Rows" else "Grid",
                selected = false,
                leadingIcon = if (uiState.layoutMode == WatchlistLayoutMode.GRID) Icons.Default.ViewAgenda else Icons.Default.GridView,
                onClick = onToggleLayout
            )
            if (uiState.hasActiveFilter) {
                WatchlistActionPill(
                    label = "Clear",
                    selected = false,
                    leadingIcon = Icons.Default.Close,
                    onClick = onClearFilters
                )
            }
        }
    }
}

@Composable
private fun WatchlistActionPill(
    label: String,
    selected: Boolean,
    leadingIcon: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> Color.White.copy(alpha = 0.24f)
            else -> Color(0xCC1B1C1E)
        },
        animationSpec = tween(130),
        label = "wlPillBg"
    )
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(
                width = 1.dp,
                color = when {
                    focused -> Color.White
                    selected -> Pink.copy(alpha = 0.55f)
                    else -> Color.White.copy(alpha = 0.12f)
                },
                shape = CircleShape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = if (focused) Color.Black else Color.White,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (focused) Color.Black else Color.White,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun WatchlistMediaCard(
    item: MediaItem,
    width: Dp,
    isLandscape: Boolean,
    logoUrl: String?,
    isWatched: Boolean,
    isMobile: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .width(width)
            .then(
                if (!isMobile) {
                    Modifier
                        .onFocusChanged { focused = it.isFocused }
                        .combinedClickable(
                            onClick = onClick,
                            onLongClick = onLongClick
                        )
                } else {
                    Modifier
                }
            )
    ) {
        MediaCard(
            item = item,
            width = width,
            isLandscape = isLandscape,
            logoImageUrl = logoUrl,
            showTitle = true,
            showSubtitle = false,
            enableSystemFocus = false,
            isFocusedOverride = focused,
            onClick = if (isMobile) onClick else ({}),
            onLongClick = if (isMobile) onLongClick else null
        )
        if (isWatched) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2E7D32)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Watched",
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun WatchlistItemsSection(
    title: String,
    items: List<MediaItem>,
    uiState: WatchlistUiState,
    logoUrls: Map<String, String>,
    cardWidth: Dp,
    isLandscape: Boolean,
    isMobile: Boolean,
    firstItemFocusRequester: FocusRequester? = null,
    onItemClick: (MediaItem) -> Unit,
    onItemLongPress: (MediaItem) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = ArflixTypography.sectionTitle,
            color = TextPrimary,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = items,
                key = { _, item -> "${item.mediaType.name}-${item.id}" },
                contentType = { _, item -> "${item.mediaType.name}_card" }
            ) { idx, item ->
                val logoUrl = logoUrls["${item.mediaType}_${item.id}"]
                val isWatched = uiState.isItemWatched(item)
                WatchlistMediaCard(
                    item = item,
                    width = cardWidth,
                    isLandscape = isLandscape,
                    logoUrl = logoUrl,
                    isWatched = isWatched,
                    isMobile = isMobile,
                    modifier = if (idx == 0 && firstItemFocusRequester != null) Modifier.focusRequester(firstItemFocusRequester) else Modifier,
                    onClick = { onItemClick(item) },
                    onLongClick = { onItemLongPress(item) }
                )
            }
        }
    }
}
