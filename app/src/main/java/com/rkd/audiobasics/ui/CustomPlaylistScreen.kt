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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rkd.audiobasics.api.account.PlaylistAccess
import com.rkd.audiobasics.data.Song
import com.rkd.audiobasics.data.db.PlaylistEntity
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.utils.HapticUtils
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private val savedPlaylistScroll = mutableMapOf<String, Pair<Int, Int>>()

// See likedScrollGeneration in LikedScreen: stops a glide that is still running while the
// screen animates away from writing its end position back after the reset.
private var playlistScrollGeneration = 0

internal fun resetCustomPlaylistScroll(playlistId: String) {
    playlistScrollGeneration++
    savedPlaylistScroll.remove(playlistId)
}

/** A fresh app start: every playlist opens at the top, including after the app was cleared from recents. */
internal fun resetAllCustomPlaylistScroll() {
    playlistScrollGeneration++
    savedPlaylistScroll.clear()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CustomPlaylistScreen(
    vm: MusicViewModel,
    playlist: PlaylistEntity,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onAddTo: (Song) -> Unit,
    onNavigateQueue: () -> Unit = {},
    onNavigateCacheSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val libraryRefreshing by LibraryRefresh.refreshing.collectAsState()
    val access by PlaylistAccess.flags.collectAsState()
    val playlistReadOnly = access.isReadOnly(playlist.cloudId)
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val likedSongs by vm.likedSongs.collectAsState()
    val currentSong by vm.currentSong.collectAsState()
    val openSongs by vm.openPlaylistSongs.collectAsState()
    // The ViewModel keeps one shared list for whichever playlist was opened last, so on opening
    // a different playlist it still holds the previous one's songs for a frame, until this
    // playlist's own load lands. Only ever show rows that belong to THIS playlist.
    val playlistSongs = remember(openSongs, playlist.id) {
        openSongs.filter { it.playlistId == playlist.id }
    }

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val surfaceColor = if (isDarkMode) Color(0xFF1E1E1E) else Color.White
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)

    var removeConfirm by remember { mutableStateOf<Song?>(null) }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val scrollGeneration = remember(playlist.id) { playlistScrollGeneration }
    val (savedIndex, savedOffset) = remember(playlist.id) {
        savedPlaylistScroll[playlist.id] ?: (0 to 0)
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = savedIndex,
        initialFirstVisibleItemScrollOffset = savedOffset
    )
    var reorderTemporarilyDisabled by remember { mutableStateOf(false) }
    val reorderEnabled = !reorderTemporarilyDisabled && searchQuery.isBlank()
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    val livePlaylistSongs = remember { mutableStateListOf<com.rkd.audiobasics.data.db.PlaylistSongEntity>().apply { addAll(playlistSongs) } }
    var pendingReorder by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val songOffset = 2
        val fromLocal = from.index - songOffset
        if (!reorderEnabled || livePlaylistSongs.isEmpty() || fromLocal !in livePlaylistSongs.indices) return@rememberReorderableLazyListState
        val toLocal = (to.index - songOffset).coerceIn(0, livePlaylistSongs.size - 1)
        if (toLocal !in livePlaylistSongs.indices) return@rememberReorderableLazyListState
        val current = pendingReorder
        pendingReorder = if (current == null) fromLocal to toLocal else current.first to toLocal
        val movedSong = livePlaylistSongs.removeAt(fromLocal)
        livePlaylistSongs.add(toLocal, movedSong)
        draggingIndex = toLocal
    }

    LaunchedEffect(playlistSongs) {
        if (!reorderableState.isAnyItemDragging) {
            livePlaylistSongs.clear()
            livePlaylistSongs.addAll(playlistSongs)
        }
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            pendingReorder?.let { (from, to) ->
                if (from != to) vm.reorderPlaylistSongs(playlist.id, from, to)
            }
            pendingReorder = null
            draggingIndex = null
        }
    }

    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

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
    LaunchedEffect(playlist.id) { vm.loadPlaylistSongs(playlist.id) }

    val filteredSongs = remember(playlistSongs, searchQuery) {
        if (searchQuery.isBlank()) playlistSongs
        else playlistSongs.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
            it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    LaunchedEffect(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
        if (filteredSongs.isNotEmpty() && scrollGeneration == playlistScrollGeneration) {
            savedPlaylistScroll[playlist.id] =
                listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
    }

    val cachingSongIds by vm.cachingSongIds.collectAsState()

    // Stream-only mode: nothing is downloaded, so nothing counts as "not downloaded".
    val streamOnly = LocalStreamOnly.current
    val uncachedCount = remember(playlistSongs, context, cachingSongIds, streamOnly) {
        if (streamOnly) 0
        else playlistSongs.count { !com.rkd.audiobasics.cache.CacheManager.isCached(context, it.songId) }
    }

    val isPlaylistCaching = remember(playlistSongs, cachingSongIds) {
        playlistSongs.any { it.songId in cachingSongIds }
    }

    val totalItems = filteredSongs.size + 1
    val scrollProgress = remember(listState, totalItems) {
        derivedStateOf {
            if (totalItems <= 1) return@derivedStateOf 0f
            val max = listState.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index } ?: 0
            (max.toFloat() / totalItems).coerceIn(0f, 1f)
        }
    }

    FloatingBarHost(
        lockVisible = isSearching,
        listState = listState,
        bar = {
            ContextNavPill(
                isDarkMode = isDarkMode,
                contextLabel = "(PLAYLIST)",
                isSearching = isSearching,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                searchPlaceholder = "Search in playlist...",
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
        Column(modifier = Modifier.fillMaxSize().background(bodyColor)) {

            RefreshBox(
                isRefreshing = libraryRefreshing,
                onRefresh = { LibraryRefresh.pull(vm, context) },
                isDarkMode = isDarkMode,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = if (isSearching) FloatingBarClearance else 0.dp)) {

                    // ── Hero emoji (like LikedScreen) ──────────────────────────────
                    item {
                        CollapseWhileSearching(isSearching) {
                        Column(
                            modifier = Modifier.fillMaxWidth().background(bgColor).padding(bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Spacer(Modifier.height(32.dp))
                            Text(
                                text = if (isPlaylistCaching) "❤️‍🩹" else if (uncachedCount > 0) "💔" else playlist.emoji,
                                fontSize = 100.sp
                            )
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                    }

                    // ── Sticky header: name + count + shuffle ──────────────────────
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
                            // Same long-name behaviour as the album header: two lines with an
                            // ellipsis, tap to expand (the shuffle button steps aside while expanded).
                            var titleOverflowed by remember(playlist.id) { mutableStateOf(false) }
                            var titleExpanded by remember(playlist.id) { mutableStateOf(false) }
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable(enabled = titleOverflowed || titleExpanded) {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        titleExpanded = !titleExpanded
                                    }
                                    .padding(start = 20.dp, top = 10.dp, end = 20.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${playlist.name} (${playlistSongs.size})",
                                    fontFamily = NothingFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = textColor,
                                    maxLines = if (titleExpanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis,
                                    onTextLayout = { result ->
                                        if (!titleExpanded && result.hasVisualOverflow) titleOverflowed = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                if (!titleExpanded) {
                                    Spacer(Modifier.width(8.dp))
                                    IconButton(onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        vm.shuffleCustomPlaylist(playlist.id)
                                    }) {
                                        Icon(Icons.Default.Shuffle, contentDescription = "Shuffle",
                                            tint = textColor, modifier = Modifier.size(24.dp))
                                    }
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
                                        text = if (isPlaylistCaching) "Downloading songs. "
                                               else if (uncachedCount == playlistSongs.size) "All songs aren't downloaded. "
                                               else "$uncachedCount songs aren't downloaded. ",
                                        fontFamily = BodyFont,
                                        fontSize = 13.sp,
                                        color = Color.Gray
                                    )
                                    Text(
                                        text = if (isPlaylistCaching) "See progress" else "Download them?",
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

                    // ── Empty state ────────────────────────────────────────────────
                    if (filteredSongs.isEmpty() && searchQuery.isNotBlank()) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(top = 60.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No results for \"$searchQuery\"",
                                    fontFamily = BodyFont,
                                    color = Color.Gray,
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }

                    // ── Songs ──────────────────────────────────────────────────────
                    itemsIndexed(
                        items = if (reorderEnabled) livePlaylistSongs else filteredSongs,
                        key = { _, entity -> entity.songId }
                    ) { index, entity ->
                        val songIsCached = remember(entity.songId, uncachedCount) {
                            com.rkd.audiobasics.cache.CacheManager.isCached(context, entity.songId)
                        }
                        val song = Song(
                            id = entity.songId,
                            title = entity.title,
                            artist = entity.artist,
                            thumbnail = entity.thumbnail,
                            duration = entity.duration,
                            isExplicit = entity.isExplicit,
                            albumId = entity.albumId,
                            isCached = songIsCached,
                            cacheFailed = !songIsCached && !streamOnly,
                            artistNames = Song.decodeArtistNames(entity.artistNames),
                            artistIds = Song.decodeArtistIds(entity.artistIds)
                        )
                        val armed = reorderEnabled && draggingIndex == index

                        ReorderableItem(
                            state = reorderableState,
                            key = entity.songId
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
                                    isLiked = likedSongs.any { it.id == song.id },
                                    isPlaying = currentSong?.id == song.id,
                                    hapticsEnabled = hapticsEnabled,
                                    context = context,
                                    showCacheIndicator = true,
                                    removeLabel = "Remove from playlist",
                                    onClick = {
                                        if (draggingIndex == null) {
                                            val queue = (if (reorderEnabled) livePlaylistSongs else filteredSongs).map {
                                                Song(id = it.songId, title = it.title, artist = it.artist, thumbnail = it.thumbnail, duration = it.duration, albumId = it.albumId, artistNames = Song.decodeArtistNames(it.artistNames), artistIds = Song.decodeArtistIds(it.artistIds))
                                            }
                                            vm.playWithQueue(song, queue)
                                        }
                                    },
                                    onLike = { vm.toggleLike(song) },
                                    onShare = {},
                                    onAddToQueue = { vm.addToQueue(song) },
                                    onPlayNext = { vm.playNext(song) },
                                    onReorder = null,
                                    onAddTo = { onAddTo(song) },
                                    onRetryCache = { vm.retryCacheInPlaylist(song) },
                                    onRemoveLike = if (playlistReadOnly) null else ({ removeConfirm = song }),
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
            message = "Remove \"${song.title}\" from \"${playlist.name}\"?",
            onDismiss = { removeConfirm = null },
            onConfirm = { vm.removeSongFromCustomPlaylistAwait(playlist.id, song) }
        )
    }
}
