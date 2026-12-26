package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.AmoledBlack
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.rkd.audiobasics.data.Song
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.utils.HapticUtils
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private fun <T> MutableList<T>.move(fromIndex: Int, toIndex: Int) {
    add(toIndex, removeAt(fromIndex))
}

fun formatCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    // Hours once it passes an hour (70 min -> 1:10:00), plain m:ss below that.
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
fun QueueScreen(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onAddTo: (com.rkd.audiobasics.data.Song) -> Unit = {}
) {
    val context = LocalContext.current
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val queue by vm.queue.collectAsState()
    val currentSong by vm.currentSong.collectAsState()
    val likedSongs by vm.likedSongs.collectAsState()
    val cachingSongIds by vm.cachingSongIds.collectAsState()
    val isPlaying by vm.isPlaying.collectAsState()
    val currentPosition by vm.currentPosition.collectAsState()
    val duration by vm.duration.collectAsState()
    val repeatMode by vm.repeatMode.collectAsState()

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)
    val surfaceColor = if (isDarkMode) Color(0xFF1E1E1E) else Color.White

    var draggingIndex by remember { mutableStateOf<Int?>(null) }

    val sleepTimerMode by vm.sleepTimerMode.collectAsState()
    val sleepTimerRemaining by vm.sleepTimerRemaining.collectAsState()
    var showSleepDialog by remember { mutableStateOf(false) }

    val initialQueueIndex = remember {
        queue.indexOfFirst { it.id == currentSong?.id }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialQueueIndex)
    var hasHandledInitialScroll by remember { mutableStateOf(false) }
    // The song the user just tapped in this list. When it becomes the current song, the list stays where
    // it is instead of scrolling it to the top.
    var tappedSongId by remember { mutableStateOf<String?>(null) }

    // Local, live-editable copy of the queue. The LazyColumn renders this list, so
    // dragging an armed item reorders it instantly (with animated reflow of the
    // other rows) without waiting for the ViewModel/controller round-trip. It's
    // kept in sync with the real queue whenever that changes for any other reason.
    val liveQueue = remember { mutableStateListOf<Song>().apply { addAll(queue) } }
    LaunchedEffect(queue) {
        liveQueue.clear()
        liveQueue.addAll(queue)
    }

    // Shuffle: the rows fade out, the new order goes in while they are invisible, then fade back.
    val scope = rememberCoroutineScope()
    val listAlpha = remember { Animatable(1f) }
    var shuffling by remember { mutableStateOf(false) }

    // Where the current song sits in the list as it is shown right now; everything before it is "past".
    val currentQueueIndex by remember {
        derivedStateOf { liveQueue.indexOfFirst { it.id == currentSong?.id } }
    }

    var pendingReorder by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val current = pendingReorder
        pendingReorder = if (current == null) from.index to to.index else current.first to to.index
        liveQueue.move(from.index, to.index)
        // The dragged item's rendered index changes every time it crosses another
        // row. draggingIndex ("armed") must follow it, or the next recomposition
        // renders this song at `to.index` with armed == false, its drag handle
        // modifier disappears mid-gesture, and the drag silently stops — which is
        // exactly the "moves one song then gives up" symptom.
        draggingIndex = to.index
    }

    // Only commit to the ViewModel (and unarm) once the finger actually lifts —
    // this is what "settles" the drag, matching Metrolist's approach. Reading
    // isAnyItemDragging (rather than watching liveQueue) means a reorder never
    // fires from anything except a real drag release.
    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            pendingReorder?.let { (from, to) ->
                if (from != to) vm.reorderQueue(from, to)
            }
            pendingReorder = null
            draggingIndex = null
        }
    }

    val scrollProgress = remember(listState, queue.size) {
        derivedStateOf {
            if (queue.size <= 1) return@derivedStateOf 0f
            val layoutInfo = listState.layoutInfo
            val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            (lastVisibleIndex.toFloat() / (queue.size - 1).toFloat()).coerceIn(0f, 1f)
        }
    }

    LaunchedEffect(currentSong?.id) {
        val idx = queue.indexOfFirst { it.id == currentSong?.id }
        if (idx < 0) return@LaunchedEffect
        if (!hasHandledInitialScroll) {
            // Screen just opened — listState was already seeded to this index,
            // so no animation here; just mark it handled.
            hasHandledInitialScroll = true
        } else if (tappedSongId == currentSong?.id) {
            // The user tapped this song in the list; it is already on screen, so don't move the list.
            tappedSongId = null
        } else {
            // The currently playing song changed on its own (track advanced / skipped from elsewhere)
            // — animate to its new position. Reordering the queue does NOT change currentSong?.id,
            // so it never re-triggers this effect.
            tappedSongId = null
            listState.animateScrollToItem(idx)
        }
    }

    if (showSleepDialog) {
        SleepTimerFlow(
            vm = vm,
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onDismiss = { showSleepDialog = false }
        )
    }

    FloatingBarHost(
        listState = listState,
        bar = {
            QueueNavPill(
                isDarkMode = isDarkMode,
                timerText = when (sleepTimerMode) {
                    MusicViewModel.SLEEP_TIMER_END_OF_SONG -> "End of song"
                    MusicViewModel.SLEEP_TIMER_CUSTOM -> formatCountdown(sleepTimerRemaining)
                    else -> null
                },
                repeatMode = repeatMode,
                onBack = onBack,
                onSleepTimer = {
                    if (queue.isEmpty()) {
                        Toast.makeText(context, "Nothing is playing", Toast.LENGTH_SHORT).show()
                    } else {
                        // Running or not, the flow decides: countdown with Stop/Edit, or the picker.
                        showSleepDialog = true
                    }
                },
                onToggleRepeat = { vm.toggleRepeatMode() },
                onShuffle = {
                    // Ignored while a shuffle is still animating or a row is armed for reorder.
                    if (!shuffling && draggingIndex == null && queue.size > 1) {
                        shuffling = true
                        scope.launch {
                            try {
                                listAlpha.animateTo(0f, tween(180))
                                vm.shuffleQueue()?.let { shuffled ->
                                    liveQueue.clear()
                                    liveQueue.addAll(shuffled)
                                    listState.scrollToItem(0)
                                }
                                listAlpha.animateTo(1f, tween(220))
                            } finally {
                                shuffling = false
                            }
                        }
                    }
                },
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
          Column(modifier = Modifier.fillMaxWidth().background(bgColor)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.QueueMusic,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (draggingIndex != null) "Drag and drop" else "Queue",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    color = textColor
                )
                Spacer(Modifier.weight(1f))
                if (draggingIndex == null) {
                    Text(
                        text = "${queue.size} songs",
                        fontFamily = BodyFont,
                        fontSize = 13.sp,
                        color = Color.Gray
                    )
                }
            }

            DashedDivider(
                modifier = Modifier.fillMaxWidth(),
                isDarkMode = isDarkMode,
                scrollProgress = scrollProgress.value
            )
          }

            if (queue.isEmpty()) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Queue is empty",
                        fontFamily = BodyFont,
                        color = Color.Gray,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer { alpha = listAlpha.value },
                    state = listState
                ) {
                    itemsIndexed(
                        items = liveQueue,
                        key = { _, song -> song.id }
                    ) { index, song ->
                        val isCurrentSong = song.id == currentSong?.id
                        val isLiked = likedSongs.any { it.id == song.id }
                        val armed = draggingIndex == index
                        val isPast = currentQueueIndex >= 0 && index < currentQueueIndex
                        // The red bar follows the cover as the current song grows and shrinks.
                        val barHeight by animateDpAsState(
                            targetValue = if (isCurrentSong) 80.dp else 52.dp,
                            animationSpec = tween(250),
                            label = "queueBarHeight"
                        )

                        ReorderableItem(
                            state = reorderableState,
                            key = song.id,
                            // The library slides rows into place by default; off during a shuffle
                            // so the new order only fades in.
                            animateItemModifier = if (shuffling) Modifier else Modifier.animateItem()
                        ) { isActivelyDragging ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val s = if (isActivelyDragging) 1.02f else 1f
                                        scaleX = s
                                        scaleY = s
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
                                            isCurrentSong -> if (isDarkMode)
                                                Color.White.copy(alpha = 0.05f)
                                            else Color.Black.copy(alpha = 0.04f)
                                            else -> Color.Transparent
                                        }
                                    )
                            ) {
                                if (isCurrentSong) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterStart)
                                            .width(3.dp)
                                            .height(barHeight)
                                            .background(Color.Red)
                                    )
                                }

                                SongItem(
                                    song = song,
                                    isDarkMode = isDarkMode,
                                    isLiked = isLiked,
                                    isInQueue = true,
                                    isPlaying = isCurrentSong,
                                    hapticsEnabled = hapticsEnabled,
                                    context = context,
                                    onClick = {
                                        // While any item is armed for reorder, taps must not change
                                        // playback — a press-and-release-without-moving can otherwise
                                        // race the drag gesture and fire this as a normal click.
                                        if (draggingIndex == null && !shuffling) {
                                            if (song.id != currentSong?.id) tappedSongId = song.id
                                            vm.playWithQueue(song, queue)
                                        }
                                    },
                                    onLike = { vm.toggleLike(song) },
                                    onShare = {},
                                    onRemoveFromQueue = { vm.removeFromQueue(song) },
                                    onReorder = {
                                        draggingIndex = if (armed) null else index
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    },
                                    onRetryCache = { vm.retryCache(song) },
                                    onRemoveLike = { vm.toggleLike(song) },
                                    showRemoveInHeartDialog = false,
                                    onAddTo = { onAddTo(song) },
                                    isDragging = armed,
                                    reorderActive = draggingIndex != null,
                                    isCaching = song.id in cachingSongIds,
                                    isPast = isPast
                                )
                            }
                        }
                    }
                }
            }


        }
    }
}
