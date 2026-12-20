package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.AmoledBlack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rkd.audiobasics.data.Song
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.utils.HapticUtils
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private var savedLikedIndex = 0
private var savedLikedOffset = 0

// Bumped every time the saved position is reset. A screen instance only saves while its
// generation is current, so a scroll still gliding while the screen animates away can't
// write its end position back after the reset.
private var likedScrollGeneration = 0

// Called from MainActivity's navigateBack() specifically when Liked is the screen being
// popped (i.e. the user is leaving it, not just returning to it from something pushed on
// top like Queue or Song Info). Keeps the existing "resume where I left off" behavior for
// forward navigation while making an actual back-out start fresh at the top next time.
internal fun resetLikedScreenScroll() {
    likedScrollGeneration++
    savedLikedIndex = 0
    savedLikedOffset = 0
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LikedScreen(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onNavigateQueue: () -> Unit,
    onNavigateCacheSettings: () -> Unit,
    onAddTo: (com.rkd.audiobasics.data.Song) -> Unit = {}
) {
    val context = LocalContext.current
    val libraryRefreshing by LibraryRefresh.refreshing.collectAsState()
    val likedSongs by vm.likedSongs.collectAsState()
    val currentSong by vm.currentSong.collectAsState()
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var removeConfirm by remember { mutableStateOf<Song?>(null) }

    val scrollGeneration = remember { likedScrollGeneration }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = savedLikedIndex,
        initialFirstVisibleItemScrollOffset = savedLikedOffset
    )
    var reorderTemporarilyDisabled by remember { mutableStateOf(false) }
    val reorderEnabled = !reorderTemporarilyDisabled && searchQuery.isBlank()
    var draggingIndex by remember { mutableStateOf<Int?>(null) }

    val liveLikedSongs = remember { mutableStateListOf<Song>().apply { addAll(likedSongs) } }
    var pendingReorder by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val songOffset = 2
        val fromLocal = from.index - songOffset
        if (!reorderEnabled || liveLikedSongs.isEmpty() || fromLocal !in liveLikedSongs.indices) return@rememberReorderableLazyListState
        val toLocal = (to.index - songOffset).coerceIn(0, liveLikedSongs.size - 1)
        if (toLocal !in liveLikedSongs.indices) return@rememberReorderableLazyListState
        val current = pendingReorder
        pendingReorder = if (current == null) fromLocal to toLocal else current.first to toLocal
        val movedSong = liveLikedSongs.removeAt(fromLocal)
        liveLikedSongs.add(toLocal, movedSong)
        draggingIndex = toLocal
    }

    LaunchedEffect(likedSongs) {
        if (!reorderableState.isAnyItemDragging) {
            liveLikedSongs.clear()
            liveLikedSongs.addAll(likedSongs)
        }
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            pendingReorder?.let { (from, to) ->
                if (from != to) vm.reorderLikedSongs(from, to)
            }
            pendingReorder = null
            draggingIndex = null
        }
    }

    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val surfaceColor = if (isDarkMode) Color(0xFF1E1E1E) else Color.White
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)

    val filteredSongs = remember(likedSongs, searchQuery) {
        if (searchQuery.isBlank()) likedSongs
        else likedSongs.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
            it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    // Stream-only mode: nothing is downloaded, so nothing counts as "not downloaded".
    val streamOnly = LocalStreamOnly.current
    val uncachedCount = remember(likedSongs, streamOnly) {
        if (streamOnly) 0 else likedSongs.count { !it.isCached }
    }

    val cachingSongIds by vm.cachingSongIds.collectAsState()
    val isLikedCaching = remember(likedSongs, cachingSongIds) {
        likedSongs.any { it.id in cachingSongIds }
    }

    LaunchedEffect(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
        if (filteredSongs.isNotEmpty() && scrollGeneration == likedScrollGeneration) {
            savedLikedIndex = listState.firstVisibleItemIndex
            savedLikedOffset = listState.firstVisibleItemScrollOffset
        }
    }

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

    val totalRegularItems = filteredSongs.size + 1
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
                contextLabel = "(LIKED)",
                isSearching = isSearching,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                searchPlaceholder = "Search liked...",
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
                            Text(
                                if (isLikedCaching) "❤️‍🩹" else if (uncachedCount > 0) "💔" else "❤️",
                                fontSize = 100.sp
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
                                    .padding(start = 20.dp, top = 10.dp, end = 20.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Liked Songs (${likedSongs.size})",
                                    fontFamily = NothingFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = textColor
                                )
                                Spacer(Modifier.weight(1f))
                                IconButton(onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    vm.shuffleLiked()
                                }) {
                                    Icon(
                                        Icons.Default.Shuffle,
                                        contentDescription = "Shuffle",
                                        tint = textColor,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }

                            if (uncachedCount > 0) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (isLikedCaching) "Downloading songs. "
                                               else if (uncachedCount == likedSongs.size) "All songs aren't downloaded. " 
                                               else "$uncachedCount songs aren't downloaded. ",
                                        fontFamily = BodyFont,
                                        fontSize = 13.sp,
                                        color = Color.Gray
                                    )
                                    Text(
                                        text = if (isLikedCaching) "See progress" else "Download them?",
                                        fontFamily = BodyFont,
                                        fontSize = 13.sp,
                                        color = Color(0xFF1565C0),
                                        textDecoration = TextDecoration.Underline,
                                        modifier = Modifier.clickable {
                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                            onNavigateCacheSettings()
                                        }
                                    )
                                }
                            } else {
                                Spacer(Modifier.height(6.dp))
                            }

                            DashedDivider(
                                modifier = Modifier.fillMaxWidth(),
                                isDarkMode = isDarkMode,
                                scrollProgress = scrollProgress.value
                            )
                        }
                    }

                    itemsIndexed(
                        items = if (reorderEnabled) liveLikedSongs else filteredSongs,
                        key = { _, song -> song.id }
                    ) { index, song ->
                        val isPlaying = currentSong?.id == song.id
                        val armed = reorderEnabled && draggingIndex == index

                        ReorderableItem(
                            state = reorderableState,
                            key = song.id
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
                                                onDragStarted = { HapticUtils.performStrongHaptic(context) }
                                            )
                                        } else Modifier
                                    )
                                    .background(
                                        when {
                                            isActivelyDragging -> if (isDarkMode) Color.White.copy(alpha = 0.1f) else Color.Black.copy(alpha = 0.06f)
                                            armed -> if (isDarkMode) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
                                            else -> Color.Transparent
                                        }
                                    )
                            ) {
                                SongItem(
                                    song = song,
                                    isDarkMode = isDarkMode,
                                    isLiked = true,
                                    isInQueue = false,
                                    isPlaying = isPlaying,
                                    showExplicit = true,
                                    hapticsEnabled = hapticsEnabled,
                                    context = context,
                                    onClick = {
                                        if (draggingIndex == null) vm.playWithQueue(song, filteredSongs)
                                    },
                                    onAddToQueue = { vm.addToQueue(song) },
                                    onPlayNext = { vm.playNext(song) },
                                    onLike = { vm.toggleLike(song) },
                                    onShare = {},
                                    onReorder = null,
                                    onRetryCache = { vm.retryCache(song) },
                                    onRemoveLike = { removeConfirm = song },
                                    onAddTo = { onAddTo(song) },
                                    isDragging = armed,
                                    isCaching = song.id in cachingSongIds
                                )
                            }
                        }
                    }
                }
            }


        }
    }

    // ── Remove confirmation ────────────────────────────────────────────────
    // Yes shows a spinner on the button and keeps the dialog open until the account (and then
    // this device) has actually changed; outside tap and back do nothing while it spins.
    removeConfirm?.let { song ->
        MorphConfirmDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            message = "Remove \"${song.title}\" from \"Liked Songs\"?",
            onDismiss = { removeConfirm = null },
            onConfirm = { vm.unlikeSongAwait(song) }
        )
    }
}
