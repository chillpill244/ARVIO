package com.arflix.tv.ui.screens.collections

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.arflix.tv.data.model.CatalogConfig
import com.arflix.tv.data.model.CollectionSourceConfig
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.cleanCatalogTitle
import com.arflix.tv.data.repository.MediaRepository
import com.arflix.tv.ui.components.MediaCard
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.ui.theme.appBackgroundDark
import com.arflix.tv.util.LocalDeviceType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

internal data class CollectionFolderRow(
    val sourceIndex: Int,
    val title: String,
    val items: List<MediaItem> = emptyList(),
    val isLoading: Boolean = true
)

internal data class CollectionFolderRowsUiState(
    val folderId: String? = null,
    val rows: List<CollectionFolderRow> = emptyList(),
    val isInitialLoading: Boolean = true
)

@HiltViewModel
internal class CollectionFolderRowsViewModel @Inject constructor(
    private val mediaRepository: MediaRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(CollectionFolderRowsUiState())
    val uiState: StateFlow<CollectionFolderRowsUiState> = _uiState.asStateFlow()

    private val _cardLogoUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val cardLogoUrls: StateFlow<Map<String, String>> = _cardLogoUrls.asStateFlow()

    private var loadedFolderId: String? = null
    private var sources: List<CollectionSourceConfig> = emptyList()
    private val loadingIndices = mutableSetOf<Int>()
    private val loadedIndices = mutableSetOf<Int>()
    private val logoRequested = mutableSetOf<String>()
    private val fetchSemaphore = Semaphore(3)

    private companion object {
        const val INITIAL_ROWS_BATCH = 6
        const val PREFETCH_AHEAD_ROWS = 4
        const val ROW_PREVIEW_LIMIT = 18
    }

    fun bind(folder: CatalogConfig) {
        if (loadedFolderId == folder.id && _uiState.value.rows.isNotEmpty()) return
        loadedFolderId = folder.id
        sources = folder.collectionSources
        loadingIndices.clear()
        loadedIndices.clear()

        val initialRows = sources.mapIndexed { index, source ->
            CollectionFolderRow(
                sourceIndex = index,
                title = cleanCatalogTitle(source.title) ?: "${folder.title} ${index + 1}",
                isLoading = true
            )
        }
        _uiState.value = CollectionFolderRowsUiState(
            folderId = folder.id,
            rows = initialRows,
            isInitialLoading = true
        )
        loadRowRange(0 until minOf(INITIAL_ROWS_BATCH, sources.size))
    }

    fun ensureLoadedAround(lastVisibleRowIndex: Int) {
        if (sources.isEmpty()) return
        val start = (lastVisibleRowIndex - 1).coerceAtLeast(0)
        val endExclusive = (lastVisibleRowIndex + PREFETCH_AHEAD_ROWS + 1).coerceAtMost(sources.size)
        if (start < endExclusive) {
            loadRowRange(start until endExclusive)
        }
    }

    private fun loadRowRange(range: IntRange) {
        val pending = range.filter { idx ->
            idx in sources.indices && idx !in loadedIndices && idx !in loadingIndices
        }
        if (pending.isEmpty()) return
        pending.forEach { loadingIndices.add(it) }

        viewModelScope.launch {
            pending.map { idx ->
                async {
                    val items = fetchSemaphore.withPermit {
                        runCatching {
                            mediaRepository.loadCollectionSourcePreviewItems(
                                source = sources[idx],
                                limit = ROW_PREVIEW_LIMIT
                            )
                        }.getOrDefault(emptyList())
                    }
                    loadingIndices.remove(idx)
                    loadedIndices.add(idx)
                    updateRow(idx, items)
                }
            }.awaitAll()
            if (_uiState.value.isInitialLoading) {
                _uiState.value = _uiState.value.copy(isInitialLoading = false)
            }
        }
    }

    private fun updateRow(sourceIndex: Int, items: List<MediaItem>) {
        val current = _uiState.value
        val updatedRows = current.rows.map { row ->
            if (row.sourceIndex == sourceIndex) {
                row.copy(items = items, isLoading = false)
            } else {
                row
            }
        }
        val stillInitial = current.isInitialLoading && updatedRows.take(3).all { it.isLoading }
        _uiState.value = current.copy(rows = updatedRows, isInitialLoading = stillInitial)
    }

    fun preloadLogos(items: List<MediaItem>) {
        val missing = items.filter { item ->
            val key = "${item.mediaType}_${item.id}"
            !_cardLogoUrls.value.containsKey(key) && logoRequested.add(key)
        }.take(6)
        if (missing.isEmpty()) return
        viewModelScope.launch {
            val fetched = missing.map { item ->
                async {
                    val url = runCatching { mediaRepository.getLogoUrl(item.mediaType, item.id) }.getOrNull()
                    if (!url.isNullOrBlank()) "${item.mediaType}_${item.id}" to url else null
                }
            }.awaitAll().filterNotNull()
            if (fetched.isNotEmpty()) {
                _cardLogoUrls.value = _cardLogoUrls.value + fetched
            }
        }
    }
}

/**
 * Displays every named collection inside a folder (e.g. Netflix's Top 10, New, Popular, Genres;
 * Action's New, Popular, Top All Time; Academy Awards categories) as its own horizontal carousel
 * row, each with a "View all" button that opens that single sub-collection's full paginated grid.
 * Works on both TV (D-pad focus + restore) and touch devices.
 */
@Composable
internal fun CollectionFolderRowsView(
    folder: CatalogConfig,
    onOpenItem: (MediaType, Int) -> Unit,
    onOpenSubCollection: (Int) -> Unit,
    onBack: () -> Unit,
    viewModel: CollectionFolderRowsViewModel = hiltViewModel()
) {
    LaunchedEffect(folder.id) { viewModel.bind(folder) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val cardLogoUrls by viewModel.cardLogoUrls.collectAsStateWithLifecycle()
    val isTouch = LocalDeviceType.current.isTouchDevice()
    val listState = rememberLazyListState()
    val cardWidth = if (isTouch) 118.dp else 148.dp

    val visibleRows = remember(uiState.rows) {
        uiState.rows.filter { it.isLoading || it.items.isNotEmpty() }
    }

    // Track last focused row & item for TV back-navigation focus restoration.
    var lastFocusedRowIndex by rememberSaveable(folder.id) { mutableStateOf(0) }
    var lastFocusedItemIndex by rememberSaveable(folder.id) { mutableStateOf(0) }
    var hasInitialFocus by rememberSaveable(folder.id) { mutableStateOf(false) }
    val firstItemFocusRequester = remember { FocusRequester() }
    var pendingRestoreKey by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // Progressive row loading as the user scrolls down the folder.
    LaunchedEffect(listState, visibleRows.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { lastListIndex ->
                val rowIdx = (lastListIndex - 1).coerceAtLeast(0)
                val sourceIndex = visibleRows.getOrNull(rowIdx)?.sourceIndex ?: rowIdx
                viewModel.ensureLoadedAround(sourceIndex)
            }
    }

    // Initial TV focus on the first loaded card.
    LaunchedEffect(visibleRows.firstOrNull()?.items?.isNotEmpty()) {
        if (!isTouch && !hasInitialFocus && visibleRows.firstOrNull()?.items?.isNotEmpty() == true) {
            delay(180)
            runCatching { firstItemFocusRequester.requestFocus() }
            hasInitialFocus = true
        }
    }

    // Restore focus when returning from Details or a "View all" grid.
    DisposableEffect(lifecycleOwner, isTouch) {
        val observer = LifecycleEventObserver { _, event ->
            if (!isTouch && event == Lifecycle.Event.ON_RESUME && hasInitialFocus) {
                scope.launch {
                    delay(260)
                    runCatching { listState.scrollToItem((lastFocusedRowIndex + 1).coerceAtLeast(0)) }
                    pendingRestoreKey = lastFocusedRowIndex to lastFocusedItemIndex
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backdrop = folder.collectionHeroImageUrl?.takeIf { it.isNotBlank() }
        ?: folder.collectionCoverImageUrl?.takeIf { it.isNotBlank() }
    val clearLogo = folder.collectionClearLogoUrl?.takeIf { it.isNotBlank() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(appBackgroundDark())
    ) {
        if (backdrop != null) {
            AsyncImage(
                model = backdrop,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTouch) 240.dp else 320.dp),
                contentScale = ContentScale.Crop,
                alpha = 0.35f
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTouch) 240.dp else 320.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                appBackgroundDark().copy(alpha = 0.65f),
                                appBackgroundDark()
                            )
                        )
                    )
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = if (isTouch) 12.dp else 28.dp,
                bottom = 56.dp
            ),
            verticalArrangement = Arrangement.spacedBy(if (isTouch) 20.dp else 26.dp)
        ) {
            item(key = "folder_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (isTouch) 16.dp else 44.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isTouch) {
                        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = TextPrimary
                            )
                        }
                    }
                    if (clearLogo != null) {
                        AsyncImage(
                            model = clearLogo,
                            contentDescription = folder.title,
                            modifier = Modifier
                                .height(if (isTouch) 44.dp else 64.dp)
                                .width(if (isTouch) 180.dp else 280.dp),
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart
                        )
                    } else {
                        Text(
                            text = folder.title,
                            style = ArflixTypography.heroTitle.copy(
                                fontSize = if (isTouch) 26.sp else 36.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "${folder.collectionSources.size} collections",
                        style = ArflixTypography.caption.copy(fontSize = if (isTouch) 12.sp else 14.sp),
                        color = TextSecondary
                    )
                }
            }

            if (visibleRows.isEmpty() && uiState.isInitialLoading) {
                item(key = "folder_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = TextPrimary,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
            } else if (visibleRows.isEmpty()) {
                item(key = "folder_empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Nothing to show in this folder yet.",
                            style = ArflixTypography.body,
                            color = TextSecondary
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = visibleRows,
                    key = { _, row -> "folder_row_${row.sourceIndex}" }
                ) { displayIndex, row ->
                    FolderCollectionRowSection(
                        row = row,
                        cardWidth = cardWidth,
                        isTouch = isTouch,
                        cardLogoUrls = cardLogoUrls,
                        firstItemRequester = if (displayIndex == 0) firstItemFocusRequester else null,
                        restoreItemIndex = pendingRestoreKey?.takeIf { it.first == displayIndex }?.second,
                        onClearRestore = { pendingRestoreKey = null },
                        onOpenItem = onOpenItem,
                        onViewAll = { onOpenSubCollection(row.sourceIndex) },
                        onItemFocused = { item, itemIdx ->
                            lastFocusedRowIndex = displayIndex
                            lastFocusedItemIndex = itemIdx
                            viewModel.preloadLogos(listOf(item))
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderCollectionRowSection(
    row: CollectionFolderRow,
    cardWidth: androidx.compose.ui.unit.Dp,
    isTouch: Boolean,
    cardLogoUrls: Map<String, String>,
    firstItemRequester: FocusRequester?,
    restoreItemIndex: Int?,
    onClearRestore: () -> Unit,
    onOpenItem: (MediaType, Int) -> Unit,
    onViewAll: () -> Unit,
    onItemFocused: (MediaItem, Int) -> Unit
) {
    val rowState = rememberLazyListState()
    var viewAllFocused by remember { mutableStateOf(false) }

    LaunchedEffect(restoreItemIndex) {
        if (restoreItemIndex != null && restoreItemIndex in row.items.indices) {
            runCatching { rowState.scrollToItem(restoreItemIndex) }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (isTouch) 8.dp else 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isTouch) 16.dp else 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = row.title,
                style = ArflixTypography.sectionTitle.copy(
                    fontSize = if (isTouch) 16.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (row.items.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (viewAllFocused) Color.White else Color.White.copy(alpha = 0.08f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (viewAllFocused) Color.White else Color.White.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(16.dp)
                        )
                        .onFocusChanged { viewAllFocused = it.isFocused }
                        .clickable { onViewAll() }
                        .focusable()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "View all",
                        fontSize = if (isTouch) 12.sp else 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (viewAllFocused) Color.Black else TextPrimary
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = if (viewAllFocused) Color.Black else TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        if (row.isLoading && row.items.isEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = if (isTouch) 16.dp else 44.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isTouch) 10.dp else 14.dp)
            ) {
                items(6) {
                    Box(
                        modifier = Modifier
                            .width(cardWidth)
                            .height(cardWidth * 1.5f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                    )
                }
            }
        } else {
            LazyRow(
                state = rowState,
                contentPadding = PaddingValues(horizontal = if (isTouch) 16.dp else 44.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isTouch) 10.dp else 14.dp)
            ) {
                itemsIndexed(
                    items = row.items,
                    key = { _, item -> "${row.sourceIndex}_${item.mediaType}_${item.id}" }
                ) { itemIdx, item ->
                    val requester = remember(itemIdx, restoreItemIndex, firstItemRequester) {
                        when {
                            restoreItemIndex == itemIdx -> FocusRequester()
                            firstItemRequester != null && itemIdx == 0 -> firstItemRequester
                            else -> null
                        }
                    }
                    LaunchedEffect(restoreItemIndex) {
                        if (restoreItemIndex == itemIdx && requester != null) {
                            delay(80)
                            runCatching { requester.requestFocus() }
                            onClearRestore()
                        }
                    }
                    MediaCard(
                        item = item,
                        width = cardWidth,
                        isLandscape = false,
                        logoImageUrl = cardLogoUrls["${item.mediaType}_${item.id}"],
                        showTitle = true,
                        modifier = if (requester != null) Modifier.focusRequester(requester) else Modifier,
                        onFocused = { onItemFocused(item, itemIdx) },
                        onClick = { onOpenItem(item.mediaType, item.id) }
                    )
                }
            }
        }
    }
}
