package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.animatedRowWeight
import com.rkd.audiobasics.ui.theme.rememberWeightWindow
import com.rkd.audiobasics.ui.theme.trackWeightWindow
import com.rkd.audiobasics.ui.theme.AmoledBlack
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rkd.audiobasics.data.Song
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.ui.theme.animatedBodyWeight
import com.rkd.audiobasics.ui.theme.animatedPulseWeight
import com.rkd.audiobasics.ui.theme.animatedReorderWeight
import com.rkd.audiobasics.ui.theme.bodyFontAt
import com.rkd.audiobasics.utils.HapticUtils
import com.rkd.audiobasics.ui.theme.AppShapes

@Composable
fun SongItem(
    song: Song,
    isDarkMode: Boolean,
    isLiked: Boolean,
    isInQueue: Boolean = false,
    isPlaying: Boolean = false,
    showExplicit: Boolean = true,
    hapticsEnabled: Boolean,
    context: android.content.Context,
    onClick: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    onLike: () -> Unit,
    onShare: () -> Unit,
    onRemoveFromQueue: (() -> Unit)? = null,
    onReorder: (() -> Unit)? = null,
    onRetryCache: (() -> Unit)? = null,
    onRemoveLike: (() -> Unit)? = null,
    onAddTo: (() -> Unit)? = null,     // new: opens Add to playlist sheet
    showMenu: Boolean = !song.isAlbum || isInQueue,
    isDragging: Boolean = false,
    // True while any row in the list is picked up for reordering (this one or another).
    reorderActive: Boolean = false,
    showCacheIndicator: Boolean = isLiked,
    removeLabel: String = "Remove from liked",
    // False on screens (the queue) where the broken-heart popup must never offer a remove action.
    showRemoveInHeartDialog: Boolean = true,
    isCaching: Boolean = false,
    // Queue only: this row is before the current song, so it is shown dimmed and in grayscale.
    isPast: Boolean = false
) {
    var showBrokenHeartDialog by remember { mutableStateOf(false) }
    var showShareChoice by remember { mutableStateOf(false) }
    var contextMenuOpen by remember { mutableStateOf(false) }

    // One weight animation per text line. Priority: menu open, reorder (picked-up row heavy, the
    // rest thin), play pulse (pressed song thin, the rest heavy), then normal. Rows far outside
    // the viewport jump instead of gliding.
    val window = rememberWeightWindow()
    val playPulse = LocalPlayPulse.current
    val pulsedHere = playPulse.active && playPulse.songId == "song:${song.id}"
    val titleWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, reorderActive = reorderActive, armed = isDragging,
        pulseActive = playPulse.active, pulsed = pulsedHere,
        base = 700, menuWeight = 900, armedWeight = 900, thinWeight = 300, pulsedWeight = 300, othersWeight = 900
    )
    val subWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, reorderActive = reorderActive, armed = isDragging,
        pulseActive = playPulse.active, pulsed = pulsedHere,
        base = 400, menuWeight = 700, armedWeight = 650, thinWeight = 200, pulsedWeight = 200, othersWeight = 650
    )
    val pulseInteraction = rememberPlayPulseInteractionSource("song:${song.id}", enabled = !reorderActive)

    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
    val bgColor = if (isDarkMode) AmoledBlack else Color.White
    val explicitBgColor = if (isDarkMode) Color(0xFF444444) else Color(0xFFDDDDDD)
    val explicitTextColor = if (isDarkMode) Color(0xFFCCCCCC) else Color(0xFF555555)

    val titleColor = if (isPlaying) Color.Red else textColor

    // Queue only: the current song grows (cover and all) and says "Now playing"; the songs already
    // played fade to grayscale. Both ease over a short time, so a song change glides instead of snapping.
    val isQueueCurrent = isInQueue && isPlaying
    val coverSize by animateDpAsState(
        targetValue = if (isQueueCurrent) 80.dp else 52.dp,
        animationSpec = tween(250),
        label = "queueCoverSize"
    )
    val pastFade by animateFloatAsState(
        targetValue = if (isPast) 1f else 0f,
        animationSpec = tween(250),
        label = "queuePastFade"
    )
    // Bounds of the whole row — used only so the 3-dot menu can keep this row in color while
    // the rest of the list goes monochrome (see MorphOverlay's MonochromeExcept). The menu
    // itself still grows from the icon (menuAnchor below), this is a separate, wider rect.
    val rowAnchor = rememberMorphAnchor()

    if (showShareChoice) {
        ShareChoiceDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onAudiobasicsLink = {
                com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                    context, com.rkd.audiobasics.utils.AudiobasicsLinks.songLink(song.id), "Share song"
                )
            },
            onYoutubeLink = {
                com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                    context, "https://www.youtube.com/watch?v=${song.id}", "Share song"
                )
            },
            onDismiss = { showShareChoice = false }
        )
    }

    if (showBrokenHeartDialog) {
        BrokenHeartDialog(
            song = song,
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            removeLabel = removeLabel,
            onDismiss = { showBrokenHeartDialog = false },
            onPlayOnline = {
                showBrokenHeartDialog = false
                onClick()
            },
            onRetryCache = {
                showBrokenHeartDialog = false
                onRetryCache?.invoke()
            },
            // No remove action for this row (e.g. a community playlist) means no option at all.
            onRemoveLike = onRemoveLike?.takeIf { showRemoveInHeartDialog }?.let { action ->
                {
                    showBrokenHeartDialog = false
                    action()
                }
            }
        )
    }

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
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val cachedThumbPath = remember(song.id) {
            com.rkd.audiobasics.cache.CacheManager.getCachedThumbPath(context, song.id)
        }
        if (isDragging) {
            Box(
                modifier = Modifier
                    .size(coverSize)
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
                model = cachedThumbPath ?: song.thumbnail,
                contentDescription = null,
                modifier = Modifier
                    .size(coverSize)
                    .clip(AppShapes.Small)
                    .graphicsLayer { alpha = 1f - 0.45f * pastFade },
                contentScale = ContentScale.Crop,
                colorFilter = if (pastFade > 0f) {
                    ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1f - pastFade) })
                } else null
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { alpha = 1f - 0.5f * pastFade }
        ) {
            FadeText(
                text = song.title,
                fontFamily = bodyFontAt(titleWeight),
                fontWeight = FontWeight(titleWeight),
                fontSize = 14.sp,
                color = titleColor,
            )

            Spacer(Modifier.height(3.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showExplicit && song.isExplicit) {
                    Box(
                        modifier = Modifier
                            .clip(AppShapes.Tiny)
                            .background(explicitBgColor)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "E",
                            fontFamily = BodyFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                            color = explicitTextColor
                        )
                    }
                    Spacer(Modifier.width(5.dp))
                }
                FadeText(
                    text = songArtistLine(song),
                    fontFamily = bodyFontAt(subWeight),
                    fontWeight = FontWeight(subWeight),
                    fontSize = 12.sp,
                    color = if (isPlaying) Color(0xFFFF8A80) else subTextColor,
                )
            }

            // Queue only: marks the current song. Grows in and out with the cover.
            AnimatedVisibility(
                visible = isQueueCurrent,
                enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(250))
            ) {
                Text(
                    text = "Now playing",
                    fontFamily = BodyFont,
                    fontSize = 11.sp,
                    color = Color(0xFFFF8A80),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }

        // 💔 not-downloaded / ❤️‍🩹 downloading indicator
        if (showCacheIndicator && song.cacheFailed && !LocalStreamOnly.current) {
            Text(
                text = if (isCaching) "❤️‍🩹" else "💔",
                fontSize = 20.sp,
                modifier = Modifier
                    .clickable {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        if (!isCaching) showBrokenHeartDialog = true
                    }
                    .padding(8.dp)
            )
        }

        if (showMenu) {
            val overlay = LocalMorphOverlay.current
            val showSongInfo = LocalSongInfo.current
            val menuAnchor = rememberMorphAnchor()

            fun openMenu() {
                contextMenuOpen = true
                overlay.show(
                    anchor = menuAnchor.bounds(),
                    placement = MorphPlacement.Anchored,
                    highlightBounds = rowAnchor.bounds(),
                    onDismissRequest = { contextMenuOpen = false }
                ) { close ->
                    MorphMenuColumn {
                        if (isInQueue) {
                            MorphMenuItem(
                                text = "Share",
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    if (com.rkd.audiobasics.utils.AudiobasicsLinks.isYoutubeShareOptionEnabled(context)) {
                                        showShareChoice = true
                                    } else {
                                        com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                                            context, com.rkd.audiobasics.utils.AudiobasicsLinks.songLink(song.id), "Share song"
                                        )
                                    }
                                }
                            )
                            // Add to playlist or Like
                            if (onAddTo != null) {
                                MorphMenuItem(
                                    text = "Add to playlist...",
                                    leadingIcon = Icons.Default.Add,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        onAddTo()
                                    }
                                )
                            } else {
                                MorphMenuItem(
                                    text = if (isLiked) "Unlike" else "Like",
                                    leadingIcon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    iconTint = if (isLiked) Color.Red else if (isDarkMode) Color.White else Color.Black,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        onLike()
                                    }
                                )
                            }
                            MorphMenuItem(
                                text = if (isDragging) "Cancel reorder" else "Reorder",
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    onReorder?.invoke()
                                }
                            )
                            MorphMenuItem(
                                text = "Song info",
                                leadingIcon = Icons.Default.Info,
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    showSongInfo(song)
                                }
                            )
                            MorphMenuItem(
                                text = "Remove from queue",
                                textColor = Color.Red,
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    onRemoveFromQueue?.invoke()
                                }
                            )
                        } else {
                            MorphMenuItem(
                                text = "Share",
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    if (com.rkd.audiobasics.utils.AudiobasicsLinks.isYoutubeShareOptionEnabled(context)) {
                                        showShareChoice = true
                                    } else {
                                        com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                                            context, com.rkd.audiobasics.utils.AudiobasicsLinks.songLink(song.id), "Share song"
                                        )
                                    }
                                }
                            )
                            // Add to playlist or Like
                            if (onAddTo != null) {
                                MorphMenuItem(
                                    text = "Add to playlist...",
                                    leadingIcon = Icons.Default.Add,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        onAddTo()
                                    }
                                )
                            } else {
                                MorphMenuItem(
                                    text = if (isLiked) "Unlike" else "Like",
                                    leadingIcon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    iconTint = if (isLiked) Color.Red else if (isDarkMode) Color.White else Color.Black,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        onLike()
                                    }
                                )
                            }
                            onPlayNext?.let { action ->
                                MorphMenuItem(
                                    text = "Play next",
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        action()
                                    }
                                )
                            }
                            onAddToQueue?.let { action ->
                                MorphMenuItem(
                                    text = "Add to queue",
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        action()
                                    }
                                )
                            }
                            onReorder?.let { action ->
                                MorphMenuItem(
                                    text = if (isDragging) "Cancel reorder" else "Reorder",
                                    leadingIcon = Icons.Default.SwapVert,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        action()
                                    }
                                )
                            }
                            MorphMenuItem(
                                text = "Song info",
                                leadingIcon = Icons.Default.Info,
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    showSongInfo(song)
                                }
                            )
                            onRemoveLike?.let { action ->
                                MorphMenuItem(
                                    text = removeLabel,
                                    textColor = Color.Red,
                                    onClick = {
                                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                        close()
                                        action()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            IconButton(
                onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    openMenu()
                },
                modifier = Modifier.morphAnchor(menuAnchor)
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = subTextColor)
            }
        }
    }
}

/** "2:39" (or "1:02:39" for an hour or more); null when the length isn't known. */
fun formatSongDuration(ms: Long): String? {
    if (ms <= 0) return null
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** The artist line of a song row: "2:39 • Drake", or just "Drake" when the length is unknown. */
fun songArtistLine(song: Song): String {
    val t = formatSongDuration(song.duration) ?: return song.artist
    return "$t • ${song.artist}"
}

private fun shareYouTube(context: android.content.Context, songId: String) {
    // Superseded by AudiobasicsLinks.shareText() + the "Audiobasics Link"/"YouTube Link"
    // choice in SongItem's dropdown — kept only in case another call site still references it.
    val i = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/watch?v=$songId")
    }
    context.startActivity(Intent.createChooser(i, "Share song"))
}

/**
 * Opened from the "not downloaded" 💔 indicator, which is itself dynamic text rather than a
 * stable button — so this morphs from the screen center too (MorphPlacement.Center, no anchor),
 * same as ShareChoiceDialog.
 */
@Composable
fun BrokenHeartDialog(
    song: Song,
    isDarkMode: Boolean,
    hapticsEnabled: Boolean,
    context: android.content.Context,
    removeLabel: String = "Remove from liked",
    onDismiss: () -> Unit,
    onPlayOnline: () -> Unit,
    onRetryCache: () -> Unit,
    onRemoveLike: (() -> Unit)? = null
) {
    val bgColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFF0F0F0)
    val textColor = if (isDarkMode) Color.White else Color.Black

    MorphPopup(
        onDismissRequest = onDismiss,
        placement = MorphPlacement.Center,
        containerColor = bgColor
    ) { close ->
            fun dismiss(action: () -> Unit) {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                close()
                action()
            }
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("💔", fontSize = 22.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Not downloaded",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = textColor
                    )
                }
                Spacer(Modifier.height(6.dp))
                FadeText(
                    text = song.title,
                    fontFamily = BodyFont,
                    fontSize = 13.sp,
                    color = textColor.copy(alpha = 0.7f),
                )
                Spacer(Modifier.height(16.dp))
                buildList {
                    add(Triple("Play online", Color.Red, onPlayOnline))
                    add(Triple("Retry download", if (isDarkMode) Color(0xFF333333) else Color(0xFFE0E0E0), onRetryCache))
                    if (onRemoveLike != null) {
                        add(Triple(removeLabel, if (isDarkMode) Color(0xFF333333) else Color(0xFFE0E0E0), onRemoveLike))
                    }
                }.forEach { (label, bg, action) ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AppShapes.Medium)
                            .background(bg)
                            .clickable { dismiss(action) }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            fontFamily = BodyFont,
                            fontWeight = FontWeight.Bold,
                            color = if (bg == Color.Red) Color.White else
                                if (label == removeLabel) Color.Red else textColor
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
    }
}
