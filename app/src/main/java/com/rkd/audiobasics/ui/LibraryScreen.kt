package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.animatedRowWeight
import com.rkd.audiobasics.ui.theme.rememberWeightWindow
import com.rkd.audiobasics.ui.theme.trackWeightWindow
import com.rkd.audiobasics.ui.theme.AmoledBlack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.LocalIndication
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
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rkd.audiobasics.api.account.PlaylistAccess
import com.rkd.audiobasics.data.db.PlaylistEntity
import com.rkd.audiobasics.ui.theme.NothingFont
import androidx.compose.material.icons.filled.LibraryMusic
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.ui.theme.animatedReorderWeight
import com.rkd.audiobasics.ui.theme.animatedPulseWeight
import com.rkd.audiobasics.ui.theme.bodyFontAt
import com.rkd.audiobasics.utils.HapticUtils
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.rkd.audiobasics.ui.theme.AppShapes

private fun <T> MutableList<T>.move(fromIndex: Int, toIndex: Int) {
    add(toIndex, removeAt(fromIndex))
}

@Composable
fun LibraryScreen(
    vm: MusicViewModel,
    onBack: () -> Unit,
    onNavigateLiked: () -> Unit,
    onNavigateAlbums: () -> Unit,
    onNavigatePlaylist: (PlaylistEntity) -> Unit,
    onNavigateQueue: () -> Unit = {}
) {
    val context = LocalContext.current
    val libraryRefreshing by LibraryRefresh.refreshing.collectAsState()
    val access by PlaylistAccess.flags.collectAsState()
    val isDarkMode by vm.isDarkMode.collectAsState()
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val likedSongs by vm.likedSongs.collectAsState()
    val savedAlbums by vm.savedAlbums.collectAsState()
    val customPlaylists by vm.customPlaylists.collectAsState()
    val cacheSize by vm.cacheSize.collectAsState()

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF888888)
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)
    val surfaceColor = if (isDarkMode) Color(0xFF1E1E1E) else Color.White

    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()

    var reorderTemporarilyDisabled by remember { mutableStateOf(false) }
    val reorderEnabled = !reorderTemporarilyDisabled && searchQuery.isBlank()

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

    val hiddenIds by HiddenPlaylists.ids(context).collectAsState()
    val visibleCustom = remember(customPlaylists, hiddenIds) {
        customPlaylists.filter { it.id !in hiddenIds }
    }
    var showHidden by remember { mutableStateOf(false) }

    // Filter: custom playlists by name; fixed rows always shown unless filtered out
    val filteredCustom = remember(visibleCustom, searchQuery) {
        if (searchQuery.isBlank()) visibleCustom
        else visibleCustom.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }
    val showLiked = searchQuery.isBlank() || "liked songs".contains(searchQuery, ignoreCase = true)
    val showAlbums = searchQuery.isBlank() || "saved albums".contains(searchQuery, ignoreCase = true)

    // Reordering only makes sense against the full, unfiltered list — while searching, the
    // custom-playlist rows use filteredCustom read-only below instead.

    var draggingIndex by remember { mutableStateOf<Int?>(null) }

    // Local, live-editable copy of the custom playlists, mirroring QueueScreen's pattern:
    // dragging an armed row reorders this list instantly, and it's committed to the
    // ViewModel/DB only once the finger lifts.
    val livePlaylists = remember { mutableStateListOf<PlaylistEntity>().apply { addAll(visibleCustom) } }
    LaunchedEffect(visibleCustom) {
        livePlaylists.clear()
        livePlaylists.addAll(visibleCustom)
    }

    val totalItems = remember(showLiked, showAlbums, filteredCustom) {
        (if (showLiked) 1 else 0) + (if (showAlbums) 1 else 0) + filteredCustom.size
    }
    val scrollProgress = remember(listState) {
        derivedStateOf {
            if (totalItems <= 1) return@derivedStateOf 0f
            val max = listState.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index } ?: 0
            ((max - 1).toFloat() / totalItems).coerceIn(0f, 1f) // -1: the icon hero item
        }
    }

    // Position of the first custom-playlist row within the LazyColumn: icon hero + 1 sticky header +
    // Liked Songs + Saved Albums (both always shown when reorder is enabled, since it's only
    // enabled while unfiltered). Playlists can never be dragged above this boundary.
    val playlistOffset = 2 + (if (showLiked) 1 else 0) + (if (showAlbums) 1 else 0)

    var pendingReorder by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val fromLocal = from.index - playlistOffset
        val toLocal = (to.index - playlistOffset).coerceIn(0, livePlaylists.size - 1)
        if (fromLocal < 0 || fromLocal >= livePlaylists.size) return@rememberReorderableLazyListState
        val current = pendingReorder
        pendingReorder = if (current == null) fromLocal to toLocal else current.first to toLocal
        livePlaylists.move(fromLocal, toLocal)
        draggingIndex = toLocal
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging) {
            pendingReorder?.let { (from, to) ->
                if (from != to) {
                    // Rows are numbered without the hidden playlists; the database counts them.
                    val fullFrom = customPlaylists.indexOfFirst { it.id == visibleCustom.getOrNull(from)?.id }
                    val fullTo = customPlaylists.indexOfFirst { it.id == visibleCustom.getOrNull(to)?.id }
                    vm.reorderPlaylists(fullFrom, fullTo)
                }
            }
            pendingReorder = null
            draggingIndex = null
        }
    }

    FloatingBarHost(
        lockVisible = isSearching,
        listState = listState,
        bar = {
            ContextNavPill(
                isDarkMode = isDarkMode,
                contextLabel = "(LIBRARY)",
                isSearching = isSearching,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                searchPlaceholder = "Search library...",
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
            modifier = Modifier.fillMaxSize().background(bodyColor)
        ) {
            // ── List ───────────────────────────────────────────────────────────
            RefreshBox(
                isRefreshing = libraryRefreshing,
                onRefresh = { LibraryRefresh.pull(vm, context) },
                isDarkMode = isDarkMode,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = if (isSearching) FloatingBarClearance else 0.dp)) {
                    item {
                        CollapseWhileSearching(isSearching) {
                            IconHero(Icons.Default.LibraryMusic, textColor, bgColor) {
                                val overlay = LocalMorphOverlay.current
                                val anchor = rememberMorphAnchor()
                                IconButton(
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        overlay.show(
                                            anchor = anchor.bounds(),
                                            placement = MorphPlacement.Anchored,
                                            onDismissRequest = {}
                                        ) { close ->
                                            MorphMenuColumn {
                                                MorphMenuItem(
                                                    text = "View hidden playlists",
                                                    leadingIcon = Icons.Default.Visibility,
                                                    iconTint = textColor,
                                                    onClick = {
                                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                        close()
                                                        showHidden = true
                                                    }
                                                )
                                            }
                                        }
                                    },
                                    modifier = Modifier.morphAnchor(anchor)
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Library options", tint = textColor)
                                }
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
                                    .padding(horizontal = 20.dp, vertical = 24.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when {
                                        draggingIndex != null -> "Drag and drop"
                                        cacheSize.isNotBlank() -> "Your Library ($cacheSize)"
                                        else -> "Your Library"
                                    },
                                    fontFamily = NothingFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = textColor,
                                    modifier = Modifier.weight(1f)
                                )
                                // + button in header
                                IconButton(onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    showCreateDialog = true
                                }, modifier = Modifier.morphSource()) {
                                    Text(
                                        text = "+",
                                        fontFamily = NothingFont,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 28.sp,
                                        color = textColor
                                    )
                                }
                            }

                            DashedDivider(
                                modifier = Modifier.fillMaxWidth(),
                                isDarkMode = isDarkMode,
                                scrollProgress = scrollProgress.value
                            )
                        }
                    }

                    if (showLiked) {
                        item {
                            LibraryRow(
                                emoji = "❤️",
                                icon = null,
                                label = "Liked songs",
                                reorderActive = draggingIndex != null,
                                isDarkMode = isDarkMode,
                                hapticsEnabled = hapticsEnabled,
                                context = context,
                                showMenu = false,
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    onNavigateLiked()
                                }
                            )
                        }
                    }

                    if (showAlbums) {
                        item {
                            LibraryRow(
                                emoji = null,
                                icon = {
                                    Icon(Icons.Default.Bookmark, contentDescription = null,
                                        tint = textColor, modifier = Modifier.size(40.dp))
                                },
                                label = "Saved albums",
                                reorderActive = draggingIndex != null,
                                isDarkMode = isDarkMode,
                                hapticsEnabled = hapticsEnabled,
                                context = context,
                                showMenu = false,
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    onNavigateAlbums()
                                }
                            )
                        }
                    }

                    val displayedPlaylists = if (reorderEnabled) livePlaylists else filteredCustom
                    itemsIndexed(
                        items = displayedPlaylists,
                        key = { _, playlist -> playlist.id }
                    ) { index, playlist ->
                        val armed = reorderEnabled && draggingIndex == index

                        if (reorderEnabled) {
                            ReorderableItem(
                                state = reorderableState,
                                key = playlist.id
                            ) { isActivelyDragging ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (reorderEnabled) Modifier.animateItem() else Modifier)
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
                                                else -> Color.Transparent
                                            }
                                        )
                                ) {
                                    LibraryRow(
                                        emoji = playlist.emoji,
                                        icon = null,
                                        label = playlist.name,
                                        hapticsEnabled = hapticsEnabled,
                                        context = context,
                                        isDarkMode = isDarkMode,
                                        showMenu = true,
                                        onClick = {
                                            // While any playlist is armed for reorder, taps must not
                                            // navigate — a press-and-release-without-moving can
                                            // otherwise race the drag gesture and fire as a normal click.
                                            if (draggingIndex == null) {
                                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                onNavigatePlaylist(playlist)
                                            }
                                        },
                                        onRename = if (access.isReadOnly(playlist.cloudId)) null else ({ renameTarget = playlist }),
                                        onHide = { draggingIndex = null; HiddenPlaylists.setHidden(context, playlist.id, true) },
                                        onDelete = if (access.isSpecial(playlist.cloudId)) null else ({ deleteTarget = playlist }),
                                        deleteLabel = if (access.isReadOnly(playlist.cloudId)) "Remove" else "Delete",
                                        isDragging = armed,
                                        reorderActive = draggingIndex != null,
                                        onReorder = {
                                            draggingIndex = if (armed) null else index
                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        }
                                    )
                                }
                            }
                        } else {
                            LibraryRow(
                                emoji = playlist.emoji,
                                icon = null,
                                label = playlist.name,
                                hapticsEnabled = hapticsEnabled,
                                context = context,
                                isDarkMode = isDarkMode,
                                showMenu = true,
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    onNavigatePlaylist(playlist)
                                },
                                onRename = if (access.isReadOnly(playlist.cloudId)) null else ({ renameTarget = playlist }),
                                onHide = { draggingIndex = null; HiddenPlaylists.setHidden(context, playlist.id, true) },
                                onDelete = if (access.isSpecial(playlist.cloudId)) null else ({ deleteTarget = playlist }),
                                deleteLabel = if (access.isReadOnly(playlist.cloudId)) "Remove" else "Delete"
                            )
                        }
                    }
                }
            }


        }
    }

    if (showHidden) {
        val hidden = customPlaylists.filter { it.id in hiddenIds }
        MorphAlertDialog(
            onDismissRequest = { showHidden = false },
            isDarkMode = isDarkMode,
            title = { Text("Hidden playlists", fontFamily = NothingFont, fontSize = 18.sp, color = textColor) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (hidden.isEmpty()) Text("Nothing hidden", color = subTextColor)
                    hidden.forEach { playlist ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${playlist.emoji}  ${playlist.name}",
                                color = textColor,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                HiddenPlaylists.setHidden(context, playlist.id, false)
                            }) { Text("Unhide", fontFamily = NothingFont, color = textColor) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHidden = false }) { Text("Close", fontFamily = NothingFont, color = textColor) }
            }
        )
    }

    if (showCreateDialog) {
        CreatePlaylistDialog(isDarkMode = isDarkMode, hapticsEnabled = hapticsEnabled,
            existingNames = customPlaylists.map { it.name },
            onDismiss = { showCreateDialog = false },
            onCreate = { name, emoji -> vm.createPlaylistAwait(name, emoji) })
    }
    renameTarget?.let { target ->
        CreatePlaylistDialog(isDarkMode = isDarkMode, hapticsEnabled = hapticsEnabled, initialName = target.name,
            initialEmoji = target.emoji, title = "Rename playlist", confirmLabel = "Save",
            existingNames = customPlaylists.filter { it.id != target.id }.map { it.name },
            onDismiss = { renameTarget = null },
            onCreate = { name, emoji -> vm.renamePlaylistAwait(target.id, name, emoji) })
    }
    deleteTarget?.let { target ->
        val savedOnly = access.isReadOnly(target.cloudId)
        // Same design as the other confirmations; the button spins until the account (and then
        // this device) has actually changed, and nothing can dismiss it meanwhile.
        MorphConfirmDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            title = if (savedOnly) "Remove \"${target.name}\"?" else "Delete \"${target.name}\"?",
            message = if (savedOnly) "This removes it from your YouTube Music library. The playlist itself stays on YouTube."
            else "Are you sure you want to remove the songs in the playlist?",
            cancelLabel = "Cancel",
            confirmLabel = if (savedOnly) "Remove" else "Delete",
            onDismiss = { deleteTarget = null },
            onConfirm = { vm.deletePlaylistAwait(target.id) }
        )
    }
}

@Composable
private fun LibraryRow(
    emoji: String?,
    icon: (@Composable () -> Unit)?,
    label: String,
    isDarkMode: Boolean,
    hapticsEnabled: Boolean,
    context: android.content.Context,
    showMenu: Boolean,
    onClick: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onHide: (() -> Unit)? = null,
    deleteLabel: String = "Delete",
    isDragging: Boolean = false,
    // True while any row in the list is picked up for reordering (this one or another).
    reorderActive: Boolean = false,
    onReorder: (() -> Unit)? = null
) {
    var contextMenuOpen by remember { mutableStateOf(false) }
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF888888)
    val window = rememberWeightWindow()
    val pulseId = "playlist:$label"
    val playPulse = LocalPlayPulse.current
    val pulsedHere = playPulse.active && playPulse.songId == pulseId
    val displayWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, reorderActive = reorderActive, armed = isDragging,
        pulseActive = playPulse.active, pulsed = pulsedHere
    )
    val pulseInteraction = rememberPlayPulseInteractionSource(pulseId, enabled = !reorderActive)
    // Bounds of the whole row — used only so the 3-dot menu can keep this row in color while
    // the rest of the list goes monochrome (see MorphOverlay's MonochromeExcept). The menu
    // itself still grows from the icon (menuAnchor below), this is a separate, wider rect.
    val rowAnchor = rememberMorphAnchor()

    Row(
        modifier = Modifier.fillMaxWidth().trackWeightWindow(window).morphAnchor(rowAnchor)
            .clickable(interactionSource = pulseInteraction, indication = LocalIndication.current,
                onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isDragging) {
            Box(
                modifier = Modifier.size(52.dp).clip(AppShapes.Medium)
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
            // No tile behind the emoji/icon: just the emoji, drawn larger, in the same 52dp slot
            // so the label stays where it was.
            Box(
                modifier = Modifier.size(52.dp),
                contentAlignment = Alignment.Center
            ) {
                if (emoji != null) Text(text = emoji, fontSize = 40.sp)
                else icon?.invoke()
            }
        }
        Spacer(Modifier.width(16.dp))
        Text(text = label, fontFamily = bodyFontAt(displayWeight), fontWeight = FontWeight(displayWeight),
            fontSize = 16.sp, color = textColor, modifier = Modifier.weight(1f))
        if (showMenu) {
            val overlay = LocalMorphOverlay.current
            val menuAnchor = rememberMorphAnchor()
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
                            if (onRename != null) {
                                MorphMenuItem(
                                    text = "Rename",
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close(); onRename.invoke()
                                    }
                                )
                            }
                            if (onReorder != null) {
                                MorphMenuItem(
                                    text = if (isDragging) "Cancel reorder" else "Reorder",
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close(); onReorder.invoke()
                                    }
                                )
                            }
                            if (onHide != null) {
                                MorphMenuItem(
                                    text = "Hide",
                                    leadingIcon = Icons.Default.VisibilityOff,
                                    iconTint = textColor,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close(); onHide.invoke()
                                    }
                                )
                            }
                            if (onDelete != null) {
                                MorphMenuItem(
                                    text = deleteLabel,
                                    textColor = Color.Red,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close(); onDelete.invoke()
                                    }
                                )
                            }
                        }
                    }
                },
                modifier = Modifier.morphAnchor(menuAnchor)
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = "Menu", tint = subTextColor)
            }
        }
    }
}
