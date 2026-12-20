package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.animatedRowWeight
import com.rkd.audiobasics.ui.theme.rememberWeightWindow
import com.rkd.audiobasics.ui.theme.trackWeightWindow
import com.rkd.audiobasics.ui.theme.AmoledBlack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.rkd.audiobasics.ui.theme.AppShapes

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rkd.audiobasics.data.Album
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.ui.theme.animatedReorderWeight
import com.rkd.audiobasics.ui.theme.animatedPulseWeight
import com.rkd.audiobasics.ui.theme.bodyFontAt
import com.rkd.audiobasics.utils.HapticUtils
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private fun <T> MutableList<T>.move(fromIndex: Int, toIndex: Int) {
    add(toIndex, removeAt(fromIndex))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SavedAlbumsScreen(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onNavigateQueue: () -> Unit,
    onAlbumClick: (Album) -> Unit
) {
    val context = LocalContext.current
    val libraryRefreshing by LibraryRefresh.refreshing.collectAsState()
    val savedAlbums by vm.savedAlbums.collectAsState()
    val savedAlbumSongs by vm.savedAlbumSongs.collectAsState()
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    var draggingIndex by remember { mutableStateOf<Int?>(null) }

    // The album waiting for a Yes/No before it is removed from the saved list.
    var removeConfirm by remember { mutableStateOf<Album?>(null) }

    // Reordering is only available on the full saved-album list, not while searching.
    var reorderTemporarilyDisabled by remember { mutableStateOf(false) }
    val reorderEnabled = !reorderTemporarilyDisabled && searchQuery.isBlank()
    val liveAlbums = remember { mutableStateListOf<Album>().apply { addAll(savedAlbums) } }
    LaunchedEffect(savedAlbums) {
        liveAlbums.clear()
        liveAlbums.addAll(savedAlbums)
    }

    var pendingReorder by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        // LazyColumn indices: 0 = hero, 1 = sticky header, 2+ = albums.
        if (liveAlbums.isEmpty()) return@rememberReorderableLazyListState
        val fromLocal = from.index - 2
        if (fromLocal !in liveAlbums.indices) return@rememberReorderableLazyListState
        val toLocal = (to.index - 2).coerceIn(0, liveAlbums.lastIndex)
        val current = pendingReorder
        pendingReorder = if (current == null) fromLocal to toLocal else current.first to toLocal
        liveAlbums.move(fromLocal, toLocal)
        draggingIndex = toLocal
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            pendingReorder?.let { (from, to) ->
                if (from != to) vm.reorderSavedAlbums(from, to)
            }
            pendingReorder = null
            draggingIndex = null
        }
    }

    // Auto‑focus when entering search mode
    // The results change as the query changes, so start from the top of them (instant, no animation).
    LaunchedEffect(searchQuery) {
        if (isSearching) listState.scrollToItem(0)
    }

    LaunchedEffect(isSearching) {
        if (isSearching) {
            // Keep reorder/placement animation out of the IME transition.
            reorderTemporarilyDisabled = true
            focusRequester.requestFocus()
        } else {
            // Keep it disabled while the keyboard is still finishing its close animation.
            delay(300)
            reorderTemporarilyDisabled = false
        }
    }

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val surfaceColor = if (isDarkMode) Color(0xFF1E1E1E) else Color.White
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)

    val filteredAlbums = remember(savedAlbums, searchQuery) {
        if (searchQuery.isBlank()) savedAlbums
        else savedAlbums.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
            it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    val totalRegularItems = filteredAlbums.size + 1
    val scrollProgress = remember(listState, totalRegularItems) {
        derivedStateOf {
            if (totalRegularItems <= 1) return@derivedStateOf 0f
            val layoutInfo = listState.layoutInfo
            val visibleRegularIndices = layoutInfo.visibleItemsInfo
                .map { it.index }
                .filter { it == 0 || (it >= 2 && it <= totalRegularItems) }
            val maxVisibleIndex = visibleRegularIndices.maxOrNull() ?: 0
            (maxVisibleIndex.toFloat() / totalRegularItems).coerceIn(0f, 1f)
        }
    }

    FloatingBarHost(
        lockVisible = isSearching,
        listState = listState,
        bar = {
            ContextNavPill(
                isDarkMode = isDarkMode,
                contextLabel = "(ALBUMS)",
                isSearching = isSearching,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                searchPlaceholder = "Search albums...",
                focusRequester = focusRequester,
                onBack = onBack,
                onStartSearch = { isSearching = true },
                onCancelSearch = {
                    isSearching = false
                    searchQuery = ""
                    focusManager.clearFocus()
                },
                onQueue = onNavigateQueue,
                hapticsEnabled = hapticsEnabled,
                context = context
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bodyColor)
        ) {
            RefreshBox(
                isRefreshing = libraryRefreshing,
                onRefresh = { LibraryRefresh.pull(vm, context) },
                isDarkMode = isDarkMode,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = if (isSearching) FloatingBarClearance else 0.dp)
                ) {
                    item {
                        CollapseWhileSearching(isSearching) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bgColor)
                                .padding(bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Spacer(Modifier.height(32.dp))
                            Icon(
                                imageVector = Icons.Default.Bookmark,
                                contentDescription = "Saved Albums",
                                modifier = Modifier.size(100.dp),
                                tint = textColor
                            )
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                    }

                    stickyHeader {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() }
                                ) { }
                                .background(bgColor)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Saved Albums (${savedAlbums.size})",
                                    fontFamily = NothingFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = textColor
                                )
                            }
                            DashedDivider(
                                modifier = Modifier.fillMaxWidth(),
                                isDarkMode = isDarkMode,
                                scrollProgress = scrollProgress.value
                            )
                        }
                    }

                    if (filteredAlbums.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 80.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (searchQuery.isBlank())
                                        "No saved albums yet"
                                    else "No albums found",
                                    fontFamily = BodyFont,
                                    color = Color.Gray,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        val displayedAlbums = if (reorderEnabled) liveAlbums else filteredAlbums
                        itemsIndexed(
                            items = displayedAlbums,
                            key = { _, album -> album.id }
                        ) { index, album ->
                            val armed = reorderEnabled && draggingIndex == index
                            if (reorderEnabled) {
                                ReorderableItem(
                                    state = reorderableState,
                                    key = album.id
                                ) { isActivelyDragging ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(if (reorderEnabled) Modifier.animateItem() else Modifier)
                                            .graphicsLayer {
                                                val scale = if (isActivelyDragging) 1.02f else 1f
                                                scaleX = scale
                                                scaleY = scale
                                                alpha = if (isActivelyDragging) 0.9f else 1f
                                            }
                                            .then(
                                                if (armed) {
                                                    Modifier.longPressDraggableHandle(
                                                        onDragStarted = {
                                                            HapticUtils.performStrongHaptic(context)
                                                        }
                                                    )
                                                } else Modifier
                                            )
                                            .background(
                                                when {
                                                    isActivelyDragging -> if (isDarkMode)
                                                        Color.White.copy(alpha = 0.1f)
                                                    else Color.Black.copy(alpha = 0.06f)
                                                    armed -> if (isDarkMode)
                                                        Color.White.copy(alpha = 0.06f)
                                                    else Color.Black.copy(alpha = 0.05f)
                                                    else -> Color.Transparent
                                                }
                                            )
                                    ) {
                                        AlbumItem(
                                            album = album,
                                            isDarkMode = isDarkMode,
                                            hapticsEnabled = hapticsEnabled,
                                            context = context,
                                            isExplicit = album.isExplicit || savedAlbumSongs[album.id]?.any { it.isExplicit } == true,
                                            onClick = {
                                                if (draggingIndex == null) onAlbumClick(album)
                                            },
                                            isDragging = armed,
                                            reorderActive = draggingIndex != null,
                                            onReorder = {
                                                draggingIndex = if (armed) null else index
                                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                            },
                                            onRemoveFromSave = { draggingIndex = null; removeConfirm = album }
                                        )
                                    }
                                }
                            } else {
                                AlbumItem(
                                    album = album,
                                    isDarkMode = isDarkMode,
                                    hapticsEnabled = hapticsEnabled,
                                    context = context,
                                    isExplicit = album.isExplicit || savedAlbumSongs[album.id]?.any { it.isExplicit } == true,
                                    onClick = { onAlbumClick(album) },
                                    onRemoveFromSave = { draggingIndex = null; removeConfirm = album }
                                )
                            }
                        }
                    }
                }
            }


        }
    }

    // ── Remove confirmation ────────────────────────────────────────────────
    // Same design as the song removal confirmations: Yes spins until the account (and then
    // this device) has actually changed; outside tap and back do nothing while it spins.
    removeConfirm?.let { album ->
        MorphConfirmDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            message = "Remove \"${album.title}\" from \"Saved Albums\"?",
            onDismiss = { removeConfirm = null },
            onConfirm = { vm.unsaveAlbumAwait(album) }
        )
    }
}

@Composable
fun AlbumItem(
    album: Album,
    isDarkMode: Boolean,
    hapticsEnabled: Boolean,
    context: android.content.Context,
    onClick: () -> Unit,
    isExplicit: Boolean = album.isExplicit,
    isDragging: Boolean = false,
    // True while any album in the list is picked up for reordering (this one or another).
    reorderActive: Boolean = false,
    onReorder: (() -> Unit)? = null,
    onRemoveFromSave: (() -> Unit)? = null
) {
    var contextMenuOpen by remember { mutableStateOf(false) }
    val window = rememberWeightWindow()
    val playPulse = LocalPlayPulse.current
    val pulsedHere = playPulse.active && playPulse.songId == "album:${album.id}"
    val titleDisplayWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, reorderActive = reorderActive, armed = isDragging,
        pulseActive = playPulse.active, pulsed = pulsedHere,
        base = 700, menuWeight = 900, armedWeight = 900, thinWeight = 300, pulsedWeight = 300, othersWeight = 900
    )
    val subDisplayWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, reorderActive = reorderActive, armed = isDragging,
        pulseActive = playPulse.active, pulsed = pulsedHere,
        base = 400, menuWeight = 700, armedWeight = 650, thinWeight = 200, pulsedWeight = 200, othersWeight = 650
    )
    val pulseInteraction = rememberPlayPulseInteractionSource("album:${album.id}", enabled = !reorderActive)
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
    val bgColor = if (isDarkMode) AmoledBlack else Color.White
    val rowAnchor = rememberMorphAnchor()
    val menuAnchor = rememberMorphAnchor()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .trackWeightWindow(window)
            .morphAnchor(rowAnchor)
            .background(bgColor)
            .clickable(
                interactionSource = pulseInteraction,
                indication = LocalIndication.current
            ) {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isDragging) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(AppShapes.Small)
                    .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFE0E0E0)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.SwapVert,
                    contentDescription = "Reordering",
                    tint = textColor,
                    modifier = Modifier.size(30.dp)
                )
            }
        } else {
            AsyncImage(
                model = album.thumbnail,
                contentDescription = null,
                modifier = Modifier
                    .size(56.dp)
                    .clip(AppShapes.Small),
                contentScale = ContentScale.Crop
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            FadeText(
                text = album.title,
                fontFamily = bodyFontAt(titleDisplayWeight),
                fontWeight = FontWeight(titleDisplayWeight),
                fontSize = 14.sp,
                color = textColor,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isExplicit) {
                    ExplicitBadge(isDarkMode)
                    Spacer(Modifier.width(5.dp))
                }
                FadeText(
                    text = album.artist,
                    fontFamily = bodyFontAt(subDisplayWeight),
                    fontWeight = FontWeight(subDisplayWeight),
                    fontSize = 12.sp,
                    color = subTextColor,
                )
            }
            if (album.songCount > 0) {
                Text(
                    text = "${album.songCount} songs · ${formatTime(album.duration)}",
                    fontFamily = BodyFont,
                    fontSize = 11.sp,
                    color = Color.Gray,
                    maxLines = 1
                )
            }
        }

        val overlay = LocalMorphOverlay.current
        IconButton(
            onClick = {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                contextMenuOpen = true
                overlay.show(
                    anchor = menuAnchor.bounds(),
                    placement = MorphPlacement.Anchored,
                    highlightBounds = rowAnchor.bounds(),
                    onDismissRequest = { contextMenuOpen = false }
                ) { close ->
                    MorphMenuColumn {
                        if (onReorder != null) {
                            MorphMenuItem(
                                text = if (isDragging) "Cancel reorder" else "Reorder",
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    onReorder.invoke()
                                }
                            )
                        }
                        MorphMenuItem(
                            text = "Remove from save",
                            textColor = Color.Red,
                            onClick = {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                close()
                                onRemoveFromSave?.invoke()
                            }
                        )
                    }
                }
            },
            modifier = Modifier.morphAnchor(menuAnchor)
        ) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "Menu",
                tint = subTextColor
            )
        }
    }
}
