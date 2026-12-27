package com.rkd.audiobasics.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rkd.audiobasics.data.Album
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.utils.AudiobasicsLinks
import com.rkd.audiobasics.utils.EasterEggUtils
import com.rkd.audiobasics.utils.HapticUtils
import kotlinx.coroutines.launch
import com.rkd.audiobasics.ui.theme.AppShapes

/**
 * The three faces of the player's flip card. Player is "home": Lyrics and Info each flip back
 * to Player only — there's no direct flip between Lyrics and Info themselves. See the rotation
 * math where `currentFace`/the drag handler are defined for how that's enforced.
 */
private enum class PlayerFace { PLAYER, LYRICS, INFO }

private fun faceFor(rotationDegrees: Float): PlayerFace = when {
    rotationDegrees <= -90f -> PlayerFace.LYRICS
    rotationDegrees >= 90f -> PlayerFace.INFO
    else -> PlayerFace.PLAYER
}

private const val FLIP_DURATION_MS = 420
private const val FLIP_FLING_VELOCITY = 300f // degrees/sec — a flick past this always commits
// Which physical swipe direction returns Lyrics/Info back to Player. I couldn't verify this by
// eye and got it wrong twice; if it's still backwards, just flip this one value — 1f and -1f are
// the only two possibilities, so one of them is definitely right.
private const val RETURN_SWIPE_SIGN = -1f

@Composable
fun PlayerDialog(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onDismiss: () -> Unit,
    onNavigateQueue: () -> Unit,
    onNavigateArtist: (String, String?) -> Unit,
    onNavigateAlbum: (query: String, expectedTitle: String, expectedArtist: String) -> Unit
) {
    val context = LocalContext.current
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val song by vm.currentSong.collectAsState()
    val isPlaying by vm.isPlaying.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val position by vm.currentPosition.collectAsState()
    val duration by vm.duration.collectAsState()
    val savedAlbums by vm.savedAlbums.collectAsState()
    val customPlaylists by vm.customPlaylists.collectAsState()
    val resolvedAlbumCache by vm.resolvedAlbumCache.collectAsState()
    val sleepTimerMode by vm.sleepTimerMode.collectAsState()
    val sleepTimerRemaining by vm.sleepTimerRemaining.collectAsState()
    val repeatMode by vm.repeatMode.collectAsState()
    val tempoPitchSpeed by vm.currentSpeed.collectAsState()
    val tempoPitchPitch by vm.currentPitch.collectAsState()
    val newPlayerDesignPref by vm.newPlayerDesign.collectAsState()
    val autoImmerseEnabled by vm.autoImmerseEnabled.collectAsState()

    // Feb 22 anniversary easter egg: forces the classic player face for the day, regardless
    // of the persisted Settings > Appearance > Player design choice — which is left untouched
    // here and takes effect again the next day. See MusicViewModel.isAnniversaryDay.
    val newPlayerDesign = newPlayerDesignPref && !vm.isAnniversaryDay

    // Immersive mode (new player design only): tapping the open artwork surface hides every
    // control except a small corner pause button and brings the art up to full brightness;
    // tapping again brings controls back. Lives here (not inside PlayerFrontContentV2) so it
    // resets to false whenever the dialog is recomposed fresh, and so a face-flip away from
    // Player doesn't need to know about it.
    var isImmersive by remember { mutableStateOf(false) }

    var showAddToSheet by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showTempoPitchDialog by remember { mutableStateOf(false) }
    var showShareChoice by remember { mutableStateOf(false) }
    var dragPosition by remember { mutableStateOf<Long?>(null) }
    var isScrubbing by remember { mutableStateOf(false) }

    val bgColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFF0F0F0)
    val textColor = if (isDarkMode) Color.White else Color.Black
    val surfaceColor = if (isDarkMode) Color(0xFF2A2A2A) else Color.White
    val subTextColor = if (isDarkMode) Color(0xFF888888) else Color(0xFF666666)

    // ── Flip-card state ──────────────────────────────────────────────────────
    // rotationValue (degrees) is the single source of truth for the card's Y-axis rotation:
    // 0 = Player face-on, -180 = Lyrics face-on, +180 = Info face-on. While actively dragging,
    // it comes from `liveRotation`, a plain Float updated synchronously (no coroutine) so it
    // can never lag behind the finger. Once released, it comes from `settleRotation`, an
    // Animatable driving the settle-into-place animation. Mixing "many scope.launch{snapTo}
    // calls, one per drag event" into the SAME Animatable used for the settle animation was
    // the earlier bug here — Animatable serializes those calls through an internal mutex, so
    // under fast/long drags (lots of events) the calls can back up, leaving rotation.value
    // reading stale at release time and making the settle decision (and therefore the flip
    // direction) inconsistent. Tracking the live drag synchronously sidesteps that entirely.
    val settleRotation = remember { Animatable(0f) }
    var liveRotation by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val rotationValue = if (isDragging) liveRotation else settleRotation.value
    val scope = rememberCoroutineScope()
    var cardWidthPx by remember { mutableIntStateOf(1) }
    val currentFace = faceFor(rotationValue)

    // Leaving the Player face (flip to Lyrics/Info) always drops immersive mode, so flipping
    // back always lands on the full-controls view rather than resuming hidden mid-flip.
    LaunchedEffect(currentFace) {
        if (currentFace != PlayerFace.PLAYER) isImmersive = false
    }

    // Auto-immerse (new player design + setting on): 3s after playback is running (and we're
    // sat on the Player face, not already immersive), hide controls automatically. Keyed on
    // everything that should restart or cancel the wait — pausing, leaving Player, or the
    // setting being off all cancel it via a key change (LaunchedEffect cancels+restarts its
    // block whenever any key differs), so there's no separate cancel logic needed here.
    LaunchedEffect(newPlayerDesign, autoImmerseEnabled, isPlaying, currentFace, isImmersive, isScrubbing) {
        if (newPlayerDesign && autoImmerseEnabled && isPlaying &&
            currentFace == PlayerFace.PLAYER && !isImmersive && !isScrubbing
        ) {
            kotlinx.coroutines.delay(3000)
            // Scrubbing cancels this effect, so controls cannot disappear while the finger is
            // on the progress bar. Ending the scrub starts a fresh 3-second countdown.
            if (!isScrubbing) isImmersive = true
        }
    }

    suspend fun flipTo(target: Float) {
        settleRotation.animateTo(target, tween(FLIP_DURATION_MS, easing = FastOutSlowInEasing))
    }

    // The player now opens as a MorphPopup (see MainActivity: MorphPlacement.Center, wide =
    // true, anchored to the player bar) instead of a standalone Android Dialog window — it
    // morphs open/closed like every other floating popup, and MorphContainer already supplies
    // the backdrop scrim, outside-tap-to-dismiss, and back-press-to-close for free. Nested
    // popups below (Add to playlist, Create playlist, Sleep timer, Tempo/Pitch, Share choice,
    // this card's own 3-dot menu) now resolve LocalMorphOverlay to that same root overlay, so
    // they stack correctly above the player instead of needing a window of their own.
    //
    // Back press/gesture flips back to Player instead of closing, while on another face.
    // Registered here so it's the most-recently-registered BackHandler while this content is
    // composed — MorphContainer's own BackHandler (which requests close) registered earlier,
    // when this entry was created, so it only runs once this one is disabled (i.e. already on
    // the Player face).
    BackHandler(enabled = currentFace != PlayerFace.PLAYER) {
        scope.launch { flipTo(0f) }
    }

        // Each face keeps its own original size — a real card's size doesn't visibly jump
            // mid-flip, but since `currentFace` only changes exactly at the ±90° edge-on point
            // (see faceFor below), switching the size modifier here happens at that same instant.
            //
            // Sized off settleRotation, NOT the live rotationValue: settleRotation only moves
            // during the post-release settle animation, never while a finger is actually on the
            // card, so the box's own bounds stay fixed for the whole gesture. That matters
            // beyond the visual — this box's bounds are also the coordinate frame the drag
            // gesture measures the finger against. Resizing it mid-drag (as this used to do,
            // keyed off the live face) shifted that frame right in the middle of the gesture,
            // which mostly rode through unnoticed in the rotation itself (frame-to-frame deltas)
            // but could corrupt the release velocity calculation (which looks at a short window
            // of recent absolute positions) if the resize happened to land inside that window —
            // sign and all, which is exactly the "random" wrong-direction flips this was causing.
            val sizingFace = faceFor(settleRotation.value)

            // The player is intentionally locked to the reference composition used on the
            // 378-dpi reference device. Android's Display size setting changes the effective
            // density, so using the normal LocalDensity here would make the player (and every
            // dp-sized child inside it) grow/shrink with the system setting. Only the PLAYER
            // face gets this fixed density; Lyrics/Info and the rest of the app remain normal.
            //
            // On screens too small for the reference card (e.g. 720px-wide HD+ phones), the
            // same locked composition is scaled DOWN uniformly so it still fits, instead of
            // the card being squeezed while its contents keep their fixed size (which clipped
            // the bottom + / LYRICS / menu row). The scale is derived from the screen's
            // PHYSICAL pixel size (screenWidthDp * density is invariant under the Display
            // size setting, since that setting changes dp and density together), so extreme
            // zoom in/out cannot change the result. Density only ever scales down, never up:
            // on 1080px-wide screens this resolves to exactly the reference 378-dpi value.
            val systemDensity = LocalDensity.current
            val configuration = LocalConfiguration.current
            val playerReferenceSize = 402.dp
            val playerDensity = remember(
                systemDensity.density,
                systemDensity.fontScale,
                configuration.screenWidthDp,
                configuration.screenHeightDp
            ) {
                val referenceDensity = 378f / 160f
                val referenceSidePx = playerReferenceSize.value * referenceDensity
                val screenWidthPx = configuration.screenWidthDp * systemDensity.density
                val screenHeightPx = configuration.screenHeightDp * systemDensity.density
                val sidePx = minOf(
                    referenceSidePx,
                    screenWidthPx * 0.88f,
                    screenHeightPx * 0.80f
                )
                Density(sidePx / playerReferenceSize.value, systemDensity.fontScale)
            }

            CompositionLocalProvider(
                LocalDensity provides if (sizingFace == PlayerFace.PLAYER) {
                    playerDensity
                } else {
                    systemDensity
                }
            ) {
                Box(
                    modifier = Modifier
                        .then(
                            when (sizingFace) {
                                // 402dp at the 378-dpi reference density is ~950px, matching
                                // the current 0.88f player on the 1080px-wide reference device.
                                PlayerFace.PLAYER -> Modifier
                                    .width(playerReferenceSize)
                                    .aspectRatio(1f)
                                PlayerFace.LYRICS -> Modifier
                                    .fillMaxWidth(0.92f)
                                    .fillMaxHeight(0.75f)
                                PlayerFace.INFO -> Modifier
                                    .fillMaxWidth(0.88f)
                                    .wrapContentHeight()
                            }
                        )
                    .onSizeChanged { cardWidthPx = it.width.coerceAtLeast(1) }
                    .graphicsLayer {
                        rotationY = rotationValue
                        cameraDistance = 12f * density
                    }
                    .clip(AppShapes.XLarge)
                    .background(bgColor)
                    // The card itself must not pass taps through to the scrim behind it (which
                    // closes the whole dialog) — without this, tapping anywhere on the card that
                    // isn't its own button would also dismiss.
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { }
                    .pointerInput(Unit) {
                        // A drag starting from Player can go either way (session bounds -180..180);
                        // one starting from Lyrics or Info can only return to Player (never overshoot
                        // into the far side in one continuous gesture) — see the enum doc above. The
                        // finger-to-rotation mapping itself (drag right → rotation increases toward
                        // Info; drag left → decreases toward Lyrics) stays the same sign in both
                        // directions — it's the same physical rotation either way, just clamped to a
                        // different half of the range depending on where the gesture starts.
                        var sessionMin = -180f
                        var sessionMax = 180f
                        var dragSign = 1f
                        var startSettled = 0f
                        var boundaryHapticFired = false
                        val velocityTracker = VelocityTracker()

                        fun settledTargetFor(r: Float) = when (faceFor(r)) {
                            PlayerFace.LYRICS -> -180f
                            PlayerFace.INFO -> 180f
                            PlayerFace.PLAYER -> 0f
                        }

                        // Elastic "give" past a boundary that's not allowed to actually open
                        // anything — e.g. dragging further into Lyrics while already on Lyrics,
                        // or past Player into the far side in one continuous gesture. Damped and
                        // capped, like iOS's over-scroll bounce. Since the max overshoot (12°) is
                        // always well short of the travel needed to commit anywhere (20-90°, see
                        // onDragEnd), this "give" can never itself cause a flip — it's purely
                        // tactile feedback that you've hit the edge.
                        fun withResistance(raw: Float, min: Float, max: Float): Float {
                            val maxOvershoot = 12f
                            val resistance = 0.35f
                            return when {
                                raw < min -> {
                                    val over = min - raw
                                    min - maxOvershoot * (1f - 1f / (1f + over * resistance / maxOvershoot))
                                }
                                raw > max -> {
                                    val over = raw - max
                                    max + maxOvershoot * (1f - 1f / (1f + over * resistance / maxOvershoot))
                                }
                                else -> raw
                            }
                        }

                        detectHorizontalDragGestures(
                            onDragStart = {
                                val startRotation = settleRotation.value
                                startSettled = settledTargetFor(startRotation)
                                liveRotation = startRotation
                                isDragging = true
                                boundaryHapticFired = false
                                when (faceFor(startRotation)) {
                                    // Return sessions get the finger-to-rotation sign flipped —
                                    // confirmed by testing that a Lyrics/Info return swipe should
                                    // go the opposite way from the "open" sessions below, not the
                                    // same way a pure continuous rotation would suggest.
                                    PlayerFace.LYRICS -> { sessionMin = -180f; sessionMax = 0f; dragSign = RETURN_SWIPE_SIGN }
                                    PlayerFace.INFO -> { sessionMin = 0f; sessionMax = 180f; dragSign = RETURN_SWIPE_SIGN }
                                    PlayerFace.PLAYER -> { sessionMin = -180f; sessionMax = 180f; dragSign = 1f }
                                }
                                velocityTracker.resetTracking()
                            },
                            onDragEnd = {
                                // Velocity only ever lowers how far you need to have dragged to
                                // commit — it never picks the direction on its own. Direction
                                // always comes from which way liveRotation actually moved (which
                                // tracks the finger correctly), never from the velocity's sign —
                                // that sign was the source of the "hard swipe opens the wrong
                                // side" bug: a very fast/short gesture can leave VelocityTracker's
                                // estimate noisy enough to occasionally get the sign wrong, even
                                // though the position it settled at is fine.
                                val velocityDegPerSec = velocityTracker.calculateVelocity().x * (180f / cardWidthPx)
                                val fast = kotlin.math.abs(velocityDegPerSec) > FLIP_FLING_VELOCITY
                                val requiredTravel = if (fast) 20f else 90f
                                val traveled = kotlin.math.abs(liveRotation - startSettled)
                                val target = if (traveled < requiredTravel) {
                                    startSettled
                                } else if (startSettled == 0f) {
                                    if (liveRotation < 0f) -180f else 180f
                                } else {
                                    0f
                                }
                                if (target != startSettled && hapticsEnabled) {
                                    HapticUtils.performSubtleHaptic(context)
                                }
                                val fromValue = liveRotation.coerceIn(sessionMin, sessionMax)
                                isDragging = false
                                scope.launch {
                                    settleRotation.snapTo(fromValue)
                                    flipTo(target)
                                }
                            },
                            onDragCancel = {
                                val fromValue = liveRotation.coerceIn(sessionMin, sessionMax)
                                isDragging = false
                                scope.launch {
                                    settleRotation.snapTo(fromValue)
                                    flipTo(startSettled)
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val degreesPerPx = 180f / cardWidthPx
                                val raw = liveRotation + dragAmount * degreesPerPx * dragSign
                                val wasAtBoundary = liveRotation <= sessionMin || liveRotation >= sessionMax
                                liveRotation = withResistance(raw, sessionMin, sessionMax)
                                val atBoundaryNow = raw < sessionMin || raw > sessionMax
                                if (atBoundaryNow && !wasAtBoundary && !boundaryHapticFired && hapticsEnabled) {
                                    boundaryHapticFired = true
                                    HapticUtils.performSubtleHaptic(context)
                                }
                            }
                        )
                    }
            ) {
                when (currentFace) {
                    PlayerFace.PLAYER -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (newPlayerDesign) {
                            PlayerFrontContentV2(
                                vm = vm,
                                context = context,
                                hapticsEnabled = hapticsEnabled,
                                song = song,
                                isPlaying = isPlaying,
                                isLoading = isLoading,
                                position = position,
                                duration = duration,
                                isDarkMode = isDarkMode,
                                dragPosition = dragPosition,
                                onDragPositionChange = { dragPosition = it },
                                onScrubStart = { isScrubbing = true },
                                onScrubEnd = { isScrubbing = false },
                                isImmersive = isImmersive,
                                onToggleImmersive = { isImmersive = !isImmersive },
                                onDismiss = onDismiss,
                                onNavigateQueue = onNavigateQueue,
                                onShowInfo = { scope.launch { flipTo(180f) } },
                                onShowLyrics = { scope.launch { flipTo(-180f) } },
                                onShowAddToSheet = { showAddToSheet = true },
                                onShowShareChoice = { showShareChoice = true },
                                onShowSleepDialog = { showSleepDialog = true },
                                onShowTempoPitchDialog = { showTempoPitchDialog = true },
                                sleepTimerMode = sleepTimerMode,
                                sleepTimerRemaining = sleepTimerRemaining,
                                repeatMode = repeatMode,
                                tempoPitchSpeed = tempoPitchSpeed,
                                tempoPitchPitch = tempoPitchPitch
                            )
                        } else {
                            PlayerFrontContent(
                                vm = vm,
                                context = context,
                                hapticsEnabled = hapticsEnabled,
                                song = song,
                                isPlaying = isPlaying,
                                isLoading = isLoading,
                                position = position,
                                duration = duration,
                                isDarkMode = isDarkMode,
                                textColor = textColor,
                                surfaceColor = surfaceColor,
                                subTextColor = subTextColor,
                                dragPosition = dragPosition,
                                onDragPositionChange = { dragPosition = it },
                                sleepTimerMode = sleepTimerMode,
                                sleepTimerRemaining = sleepTimerRemaining,
                                repeatMode = repeatMode,
                                tempoPitchSpeed = tempoPitchSpeed,
                                tempoPitchPitch = tempoPitchPitch,
                                onDismiss = onDismiss,
                                onNavigateQueue = onNavigateQueue,
                                onShowInfo = { scope.launch { flipTo(180f) } },
                                onShowLyrics = { scope.launch { flipTo(-180f) } },
                                onShowAddToSheet = { showAddToSheet = true },
                                onShowShareChoice = { showShareChoice = true },
                                onShowSleepDialog = { showSleepDialog = true },
                                onShowTempoPitchDialog = { showTempoPitchDialog = true }
                            )
                        }
                    }
                    PlayerFace.LYRICS -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { rotationY = 180f }
                    ) {
                        LyricsCardContent(
                            vm = vm,
                            isDarkMode = isDarkMode,
                            onBack = { scope.launch { flipTo(0f) } }
                        )
                    }
                    PlayerFace.INFO -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer { rotationY = 180f }
                    ) {
                        if (song != null) {
                            SongInfoCardContent(
                                song = song!!,
                                isDarkMode = isDarkMode,
                                context = context,
                                savedAlbums = savedAlbums,
                                resolvedAlbumCache = resolvedAlbumCache,
                                onCacheResolvedAlbum = { vm.cacheResolvedAlbum(it) },
                                livePlaybackDurationMs = duration,
                                onDurationResolved = { id, durationMs -> vm.persistResolvedSongDuration(id, durationMs) },
                                hapticsEnabled = hapticsEnabled,
                                onDismiss = { scope.launch { flipTo(0f) } },
                                onArtistClick = { artistName, artistId ->
                                    onDismiss()
                                    onNavigateArtist(artistName, artistId)
                                },
                                onAlbumClick = { query, expectedTitle, expectedArtist ->
                                    onDismiss()
                                    onNavigateAlbum(query, expectedTitle, expectedArtist)
                                }
                            )
                        }
                    }
                }
            }
        }

        // ── Add to playlist sheet ──────────────────────────────────────────────
        if (showAddToSheet && song != null) {
            AddToPlaylistSheet(
                song = song!!,
                vm = vm,
                isDarkMode = isDarkMode,
                hapticsEnabled = hapticsEnabled,
                context = context,
                onDismiss = { showAddToSheet = false },
                onCreateNew = { showCreatePlaylist = true }
            )
        }

        // ── Create playlist dialog ─────────────────────────────────────────────
        if (showCreatePlaylist) {
            CreatePlaylistDialog(
                isDarkMode = isDarkMode,
                hapticsEnabled = hapticsEnabled,
                existingNames = customPlaylists.map { it.name },
                onDismiss = { showCreatePlaylist = false },
                onCreate = { name, emoji -> vm.createPlaylistAwait(name, emoji) }
            )
        }

        // ── Share choice dialog ──────────────────────────────────────────────────
        if (showShareChoice && song != null) {
            ShareChoiceDialog(
                isDarkMode = isDarkMode,
                hapticsEnabled = hapticsEnabled,
                context = context,
                onAudiobasicsLink = {
                    AudiobasicsLinks.shareText(context, AudiobasicsLinks.songLink(song!!.id), "Share song")
                },
                onYoutubeLink = {
                    AudiobasicsLinks.shareText(context, "https://www.youtube.com/watch?v=${song!!.id}", "Share song")
                },
                onDismiss = { showShareChoice = false }
            )
        }

        // ── Sleep timer dialog ─────────────────────────────────────────────────
        // Controlled directly from here — no need to navigate to the queue screen.
        if (showSleepDialog) {
            SleepTimerFlow(
                vm = vm,
                isDarkMode = isDarkMode,
                hapticsEnabled = hapticsEnabled,
                context = context,
                onDismiss = { showSleepDialog = false }
            )
        }

        // ── Tempo/Pitch dialog ───────────────────────────────────────────────────
        if (showTempoPitchDialog) {
            TempoPitchDialog(
                isDarkMode = isDarkMode,
                hapticsEnabled = hapticsEnabled,
                context = context,
                speed = tempoPitchSpeed,
                pitchSemitones = tempoPitchPitch,
                onSpeedChange = { vm.setTempoSpeed(it) },
                onPitchChange = { vm.setTempoPitch(it) },
                onReset = { vm.resetTempoPitch() },
                onDismiss = { showTempoPitchDialog = false }
            )
        }
    }

/**
 * The player face's content — extracted from PlayerDialog's card so the flip `when` above
 * stays readable. [onShowInfo]/[onShowLyrics] flip the card rather than opening anything new.
 */
@Composable
private fun PlayerFrontContent(
    vm: MusicViewModel,
    context: android.content.Context,
    hapticsEnabled: Boolean,
    song: com.rkd.audiobasics.data.Song?,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: Long,
    duration: Long,
    isDarkMode: Boolean,
    textColor: Color,
    surfaceColor: Color,
    subTextColor: Color,
    dragPosition: Long?,
    onDragPositionChange: (Long?) -> Unit,
    sleepTimerMode: Int,
    sleepTimerRemaining: Long,
    repeatMode: Int,
    tempoPitchSpeed: Float,
    tempoPitchPitch: Int,
    onDismiss: () -> Unit,
    onNavigateQueue: () -> Unit,
    onShowInfo: () -> Unit,
    onShowLyrics: () -> Unit,
    onShowAddToSheet: () -> Unit,
    onShowShareChoice: () -> Unit,
    onShowSleepDialog: () -> Unit,
    onShowTempoPitchDialog: () -> Unit
) {
    Column {
        // ── Top bar ─────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Active-feature indicators — shown only while sleep timer and/or tempo & pitch
            // are active, so there's a glanceable way to see (and get back to) either one
            // without opening the ⋮ menu first. Tapping one opens its own dialog directly,
            // growing out of the icon.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sleepTimerMode != MusicViewModel.SLEEP_TIMER_OFF) {
                    val sleepAnchor = rememberMorphAnchor()
                    IconButton(
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onShowSleepDialog()
                        },
                        modifier = Modifier.morphAnchor(sleepAnchor)
                    ) {
                        Icon(Icons.Default.Bedtime, contentDescription = "Sleep timer active", tint = Color.Red, modifier = Modifier.size(24.dp))
                    }
                }
                if (tempoPitchSpeed != 1.0f || tempoPitchPitch != 0) {
                    val tempoAnchor = rememberMorphAnchor()
                    IconButton(
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onShowTempoPitchDialog()
                        },
                        modifier = Modifier.morphAnchor(tempoAnchor)
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = "Tempo and pitch active", tint = Color.Red, modifier = Modifier.size(24.dp))
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                // Speaker/cast (placeholder)
                IconButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    Toast.makeText(context, "Coming soon", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(Icons.Default.SpeakerGroup, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
                }

                // Song info — flips the card
                IconButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    onShowInfo()
                }) {
                    Icon(Icons.Default.Info, contentDescription = "Song info", tint = textColor, modifier = Modifier.size(24.dp))
                }

                // Close
                IconButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    onDismiss()
                }) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = textColor, modifier = Modifier.size(24.dp))
                }
            }
        }

        // ── Artwork + title ──────────────────────────────────
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            val cachedThumbPath = remember(song?.id) {
                song?.id?.let { com.rkd.audiobasics.cache.CacheManager.getCachedThumbPath(context, it) }
            }
            AsyncImage(
                model = cachedThumbPath ?: song?.thumbnail,
                contentDescription = null,
                modifier = Modifier
                    .size(110.dp)
                    .clip(AppShapes.Medium),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song?.title ?: "Song Name",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    color = textColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (song?.isExplicit == true) {
                        val explicitBgColor = if (isDarkMode) Color(0xFF444444) else Color(0xFFDDDDDD)
                        val explicitTextColor = if (isDarkMode) Color(0xFFCCCCCC) else Color(0xFF555555)
                        Box(
                            modifier = Modifier
                                .clip(AppShapes.Tiny)
                                .background(explicitBgColor)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "E",
                                fontFamily = NothingFont,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                                color = explicitTextColor
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                    }
                    FadeText(
                        text = song?.artist ?: "Artist",
                        fontFamily = NothingFont,
                        fontWeight = FontWeight.Normal,
                        fontSize = 16.sp,
                        color = subTextColor,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // ── Progress bar ─────────────────────────────────────
        val displayPosition = dragPosition ?: position

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                // Only forced monospace on April Fools': ComicFont (which NothingFont
                // resolves to that day) isn't monospace, so proportional-width digits here
                // shifted the scrub bar's width — and its dashes — slightly on every tick.
                // Other days keep NothingFont as normal.
                text = formatTime(displayPosition),
                fontFamily = if (EasterEggUtils.isAprilFoolsDay()) FontFamily.Monospace else NothingFont,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = textColor,
                // Blinks while paused, like a cassette / CD player (not while scrubbing or loading).
                modifier = Modifier.pausedBlink(!isPlaying && !isLoading && dragPosition == null)
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(20.dp),
                contentAlignment = Alignment.Center
            ) {
                DashedProgressBar(
                    progress = if (duration > 0) position.toFloat() / duration.toFloat() else 0f,
                    onSeek = { seekProgress ->
                        val newPos = (seekProgress * duration).toLong()
                        vm.seekTo(newPos)
                        onDragPositionChange(null)
                    },
                    onDragging = { dragProgress ->
                        onDragPositionChange((dragProgress * duration).toLong())
                    },
                    modifier = Modifier.fillMaxWidth(),
                    hapticsEnabled = hapticsEnabled,
                    context = context,
                    isDarkMode = isDarkMode
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatTime(duration),
                fontFamily = if (EasterEggUtils.isAprilFoolsDay()) FontFamily.Monospace else NothingFont,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = textColor
            )
        }

        Spacer(Modifier.height(20.dp))

        // ── Playback controls ────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Hit area runs from the screen edge to the Play button (the icon itself is unchanged
            // and sits where it always did: 48dp button minus 43dp icon = 2.5dp inset).
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(58.dp)
                    .clip(AppShapes.Medium)
                    .clickable {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.skipToPrevious()
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Previous",
                    tint = textColor,
                    modifier = Modifier.padding(start = 2.5.dp).size(43.dp)
                )
            }

            Box(
                modifier = Modifier
                    .width(168.dp)
                    .height(58.dp)
                    .clip(AppShapes.Medium)
                    .background(surfaceColor)
                    .clickable {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.togglePlayPause()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = textColor)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = textColor,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = if (isPlaying) "Pause" else "Play",
                            fontFamily = NothingFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp,
                            color = textColor
                        )
                    }
                }
            }

            // Hit area runs from the screen edge to the Play button (the icon itself is unchanged
            // and sits where it always did: 48dp button minus 43dp icon = 2.5dp inset).
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(58.dp)
                    .clip(AppShapes.Medium)
                    .clickable {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.skipToNext()
                    },
                contentAlignment = Alignment.CenterEnd
            ) {
                Icon(
                    Icons.Default.ArrowForward,
                    contentDescription = "Next",
                    tint = textColor,
                    modifier = Modifier.padding(end = 2.5.dp).size(43.dp)
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // ── Bottom bar ───────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(surfaceColor)
                .padding(horizontal = 32.dp, vertical = 17.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // + Add to playlist
            IconButton(onClick = {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                onShowAddToSheet()
            }) {
                Icon(Icons.Default.Add, contentDescription = "Add to playlist", tint = textColor, modifier = Modifier.size(31.dp))
            }

            // Lyrics — flips the card
            Text(
                text = "LYRICS",
                fontFamily = NothingFont,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                color = textColor,
                modifier = Modifier.clickable {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    onShowLyrics()
                }
            )

            // 3-dot dropdown
            PlayerOverflowMenuButton(
                vm = vm,
                context = context,
                hapticsEnabled = hapticsEnabled,
                song = song,
                iconTint = textColor,
                onDismiss = onDismiss,
                onNavigateQueue = onNavigateQueue,
                onShowShareChoice = onShowShareChoice,
                onShowSleepDialog = onShowSleepDialog,
                onShowTempoPitchDialog = onShowTempoPitchDialog
            )
        }
    }
}

/**
 * Builds the opener for the player's overflow (⋮) menu — Share/Queue/Sleep timer/Tempo &
 * Pitch/Repeat — as a function you can call from any anchor's bounds. Shared by the 3-dot
 * button and by the top-bar active-feature icons (sleep timer / tempo & pitch), so tapping
 * either one opens the exact same menu.
 */
@Composable
internal fun rememberOverflowMenuOpener(
    vm: MusicViewModel,
    context: android.content.Context,
    hapticsEnabled: Boolean,
    song: com.rkd.audiobasics.data.Song?,
    onDismiss: () -> Unit,
    onNavigateQueue: () -> Unit,
    onShowShareChoice: () -> Unit,
    onShowSleepDialog: () -> Unit,
    onShowTempoPitchDialog: () -> Unit
): (androidx.compose.ui.geometry.Rect?) -> Unit {
    val overlay = LocalMorphOverlay.current
    return { anchorBounds ->
        overlay.show(anchor = anchorBounds, placement = MorphPlacement.Anchored) { close ->
            // Collected live here (not passed in as params) since this menu can stay open
            // while these change — e.g. the sleep timer ticking down, or repeat mode being
            // cycled by repeated taps below — so it must never freeze on whatever value was
            // current the moment the menu was opened.
            val repeatMode by vm.repeatMode.collectAsState()
            val sleepTimerMode by vm.sleepTimerMode.collectAsState()
            val sleepTimerRemaining by vm.sleepTimerRemaining.collectAsState()
            val tempoPitchSpeed by vm.currentSpeed.collectAsState()
            val tempoPitchPitch by vm.currentPitch.collectAsState()
            MorphMenuColumn {
                MorphMenuItem(
                    text = "Share",
                    leadingIcon = Icons.Default.Share,
                    onClick = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        close()
                        song?.let { s ->
                            if (AudiobasicsLinks.isYoutubeShareOptionEnabled(context)) {
                                onShowShareChoice()
                            } else {
                                AudiobasicsLinks.shareText(
                                    context, AudiobasicsLinks.songLink(s.id), "Share song"
                                )
                            }
                        }
                    }
                )
                MorphMenuItem(
                    text = "Refresh playback",
                    leadingIcon = Icons.Default.Refresh,
                    onClick = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        close()
                        song?.let { vm.refreshPlayback(it) }
                    }
                )
                MorphMenuItem(
                    text = "Queue",
                    leadingIcon = Icons.Default.QueueMusic,
                    onClick = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        close()
                        onDismiss()
                        onNavigateQueue()
                    }
                )
                MorphMenuItem(
                    text = when (sleepTimerMode) {
                        MusicViewModel.SLEEP_TIMER_END_OF_SONG -> "End of the song"
                        MusicViewModel.SLEEP_TIMER_CUSTOM -> formatCountdown(sleepTimerRemaining)
                        else -> "Sleep timer"
                    },
                    leadingIcon = Icons.Default.Bedtime,
                    iconTint = if (sleepTimerMode != MusicViewModel.SLEEP_TIMER_OFF) Color.Red else Color.Unspecified,
                    textColor = if (sleepTimerMode != MusicViewModel.SLEEP_TIMER_OFF) Color.Red else Color.Unspecified,
                    onClick = {
                        close()
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        if (song == null) {
                            Toast.makeText(context, "Nothing is playing", Toast.LENGTH_SHORT).show()
                        } else {
                            // Running or not, the sleep dialog decides what to show
                            // (countdown with Stop/Edit, or the picker).
                            onShowSleepDialog()
                        }
                    }
                )
                MorphMenuItem(
                    text = "Tempo and Pitch",
                    leadingIcon = Icons.Default.Speed,
                    iconTint = if (tempoPitchSpeed != 1.0f || tempoPitchPitch != 0) Color.Red else Color.Unspecified,
                    textColor = if (tempoPitchSpeed != 1.0f || tempoPitchPitch != 0) Color.Red else Color.Unspecified,
                    onClick = {
                        close()
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        onShowTempoPitchDialog()
                    }
                )
                MorphMenuItem(
                    text = when (repeatMode) {
                        1 -> "Repeat list"
                        2 -> "Repeat one"
                        else -> "Repeat off"
                    },
                    leadingIcon = if (repeatMode == 2) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    iconTint = if (repeatMode == 0) Color.Unspecified else Color.Red,
                    textColor = if (repeatMode == 0) Color.Unspecified else Color.Red,
                    onClick = {
                        // Matches the old menu: toggling repeat does NOT close the
                        // menu, so tapping repeatedly cycles through its modes.
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.toggleRepeatMode()
                    }
                )
            }
        }
    }
}

/**
 * The player's overflow (⋮) button. Shared by both the classic and the new (V2) player face
 * so the menu itself only exists once.
 */
@Composable
internal fun PlayerOverflowMenuButton(
    vm: MusicViewModel,
    context: android.content.Context,
    hapticsEnabled: Boolean,
    song: com.rkd.audiobasics.data.Song?,
    iconTint: Color,
    onDismiss: () -> Unit,
    onNavigateQueue: () -> Unit,
    onShowShareChoice: () -> Unit,
    onShowSleepDialog: () -> Unit,
    onShowTempoPitchDialog: () -> Unit
) {
    val threeDotAnchor = rememberMorphAnchor()
    val openMenu = rememberOverflowMenuOpener(
        vm, context, hapticsEnabled, song,
        onDismiss, onNavigateQueue, onShowShareChoice, onShowSleepDialog, onShowTempoPitchDialog
    )
    IconButton(
        onClick = {
            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
            openMenu(threeDotAnchor.bounds())
        },
        modifier = Modifier.morphAnchor(threeDotAnchor)
    ) {
        Icon(Icons.Default.MoreVert, contentDescription = "More", tint = iconTint, modifier = Modifier.size(31.dp))
    }
}

// ── New (V2) player face ───────────────────────────────────────────────────────
// Art-first design: full-bleed album art is the card's background at all times: a dark
// scrim sits over it so controls stay legible (normal state), or drops away for a fully-
// bright, uncluttered view of the art (immersive state). Tapping the open art surface
// (anywhere that isn't a button) toggles between the two; the only control kept on-screen
// while immersive is a small pause button in the card's bottom-right corner, per the
// agreed design. All colors here are fixed for legibility over art rather than following
// isDarkMode — this face always renders as if "dark", regardless of the app theme.

private const val IMMERSIVE_FADE_MS = 260

@Composable
private fun PlayerFrontContentV2(
    vm: MusicViewModel,
    context: android.content.Context,
    hapticsEnabled: Boolean,
    song: com.rkd.audiobasics.data.Song?,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: Long,
    duration: Long,
    isDarkMode: Boolean,
    dragPosition: Long?,
    onDragPositionChange: (Long?) -> Unit,
    onScrubStart: () -> Unit,
    onScrubEnd: () -> Unit,
    isImmersive: Boolean,
    onToggleImmersive: () -> Unit,
    sleepTimerMode: Int,
    sleepTimerRemaining: Long,
    repeatMode: Int,
    tempoPitchSpeed: Float,
    tempoPitchPitch: Int,
    onDismiss: () -> Unit,
    onNavigateQueue: () -> Unit,
    onShowInfo: () -> Unit,
    onShowLyrics: () -> Unit,
    onShowAddToSheet: () -> Unit,
    onShowShareChoice: () -> Unit,
    onShowSleepDialog: () -> Unit,
    onShowTempoPitchDialog: () -> Unit
) {
    val scrimAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isImmersive) 0f else 1f,
        animationSpec = tween(IMMERSIVE_FADE_MS),
        label = "playerV2ScrimAlpha"
    )


    // Play/pause buttons (both the normal-mode pill and the immersive corner button) follow
    // the app theme rather than being hardcoded white — same colors the classic player's own
    // button uses, so switching System/Light/Dark still looks intentional here.
    val buttonBg = if (isDarkMode) Color(0xFF2A2A2A) else Color.White
    val buttonFg = if (isDarkMode) Color.White else Color.Black

    Box(modifier = Modifier.fillMaxSize()) {
        // Art — always full brightness itself; the scrim on top is what dims it. Crossfades
        // between songs (keyed on song id, since the model itself — a cache path or a remote
        // URL — can differ for the same song across recompositions) instead of the image
        // snapping straight to the next cover.
        val cachedThumbPath = remember(song?.id) {
            song?.id?.let { com.rkd.audiobasics.cache.CacheManager.getCachedThumbPath(context, it) }
        }
        androidx.compose.animation.Crossfade(
            targetState = song?.id to (cachedThumbPath ?: song?.thumbnail),
            animationSpec = tween(IMMERSIVE_FADE_MS),
            label = "playerV2ArtCrossfade"
        ) { (_, model) ->
            AsyncImage(
                model = model,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }

        // Scrim: near-black at top/bottom for the icon row and text/controls, lighter in the
        // middle so the art still reads through even in normal (non-immersive) state. Fades
        // out entirely (alpha 0) in immersive state.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = scrimAlpha }
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.75f),
                            Color.Black.copy(alpha = 0.40f),
                            Color.Black.copy(alpha = 0.40f),
                            Color.Black.copy(alpha = 0.80f)
                        )
                    )
                )
        )

        // Tap-to-toggle-immersive on the open surface. Sits below the controls (composed
        // first, so buttons/text drawn after it get first claim on a tap at their bounds)
        // and above the art/scrim. A plain no-op-look clickable — same "block/allow through"
        // pattern already used on the outer card to swallow taps without fighting the
        // flip-card's own horizontal-drag detector on the parent Box.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    onToggleImmersive()
                }
        )

        // ── Full controls (normal state) ─────────────────────────────
        androidx.compose.animation.AnimatedVisibility(
            visible = !isImmersive,
            enter = androidx.compose.animation.fadeIn(tween(IMMERSIVE_FADE_MS)),
            exit = androidx.compose.animation.fadeOut(tween(IMMERSIVE_FADE_MS)),
            modifier = Modifier.fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // ── Top bar ─────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Active-feature indicators — see PlayerFrontContent (classic face) for
                    // the full rationale; same behavior here.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (sleepTimerMode != MusicViewModel.SLEEP_TIMER_OFF) {
                            val sleepAnchor = rememberMorphAnchor()
                            IconButton(
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    onShowSleepDialog()
                                },
                                modifier = Modifier.morphAnchor(sleepAnchor)
                            ) {
                                Icon(Icons.Default.Bedtime, contentDescription = "Sleep timer active", tint = Color.Red, modifier = Modifier.size(24.dp))
                            }
                        }
                        if (tempoPitchSpeed != 1.0f || tempoPitchPitch != 0) {
                            val tempoAnchor = rememberMorphAnchor()
                            IconButton(
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    onShowTempoPitchDialog()
                                },
                                modifier = Modifier.morphAnchor(tempoAnchor)
                            ) {
                                Icon(Icons.Default.Speed, contentDescription = "Tempo and pitch active", tint = Color.Red, modifier = Modifier.size(24.dp))
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            Toast.makeText(context, "Coming soon", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Default.SpeakerGroup, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                        IconButton(onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onShowInfo()
                        }) {
                            Icon(Icons.Default.Info, contentDescription = "Song info", tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                        IconButton(onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onDismiss()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                    }
                }

                Spacer(Modifier.weight(1f))

                // ── Title / artist ────────────────────────
                // The title area is always exactly two lines tall (measured, not a hard-coded
                // dp — the old fixed 66dp was too short for two lines of this text, so long
                // titles were cut to one line), so switching between shorter and longer titles
                // never nudges the progress bar / controls / bottom bar below it.
                // The title sits at the BOTTOM of that area: a one-line title hugs the artist
                // underneath instead of floating above an empty gap, and a two-line title fills
                // the whole area, so it still starts at the same place.
                Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        // Invisible two-line probe: gives the box its two-line height.
                        Text(
                            text = "A\nA",
                            fontFamily = NothingFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 29.sp,
                            maxLines = 2,
                            modifier = Modifier.alpha(0f).clearAndSetSemantics { }
                        )
                        Text(
                            text = song?.title ?: "Song Name",
                            fontFamily = NothingFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 29.sp,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().align(Alignment.BottomStart)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (song?.isExplicit == true) {
                            Box(
                                modifier = Modifier
                                    .clip(AppShapes.Tiny)
                                    .background(Color.White.copy(alpha = 0.25f))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "E",
                                    fontFamily = NothingFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp,
                                    color = Color.White
                                )
                            }
                            Spacer(Modifier.width(5.dp))
                        }
                        FadeText(
                            text = song?.artist ?: "Artist",
                            fontFamily = NothingFont,
                            fontWeight = FontWeight.Normal,
                            fontSize = 18.sp,
                            color = Color.White.copy(alpha = 0.75f),
                        )
                    }
                }

                Spacer(Modifier.height(24.dp))

                // ── Progress bar ──────────────────────────
                val displayPosition = dragPosition ?: position
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatTime(displayPosition),
                        fontFamily = if (EasterEggUtils.isAprilFoolsDay()) FontFamily.Monospace else NothingFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = Color.White,
                        modifier = Modifier.pausedBlink(!isPlaying && !isLoading && dragPosition == null)
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier = Modifier.weight(1f).height(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        DashedProgressBar(
                            progress = if (duration > 0) position.toFloat() / duration.toFloat() else 0f,
                            onSeek = { seekProgress ->
                                val newPos = (seekProgress * duration).toLong()
                                vm.seekTo(newPos)
                                onDragPositionChange(null)
                            },
                            onDragging = { dragProgress ->
                                onDragPositionChange((dragProgress * duration).toLong())
                            },
                            onScrubStart = onScrubStart,
                            onScrubEnd = onScrubEnd,
                            modifier = Modifier.fillMaxWidth(),
                            hapticsEnabled = hapticsEnabled,
                            context = context,
                            unfilledColorOverride = Color.White.copy(alpha = 0.35f)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = formatTime(duration),
                        fontFamily = if (EasterEggUtils.isAprilFoolsDay()) FontFamily.Monospace else NothingFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = Color.White
                    )
                }

                Spacer(Modifier.height(24.dp))

                // ── Playback controls ─────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Hit area runs from the screen edge to the Play button (the icon itself is unchanged
                    // and sits where it always did: 48dp button minus 43dp icon = 2.5dp inset).
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(58.dp)
                            .clip(AppShapes.Medium)
                            .clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                vm.skipToPrevious()
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Icon(
                            Icons.Default.ArrowBack,
                            contentDescription = "Previous",
                            tint = Color.White,
                            modifier = Modifier.padding(start = 2.5.dp).size(43.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .width(168.dp)
                            .height(58.dp)
                            .clip(AppShapes.Medium)
                            .background(buttonBg)
                            .clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                vm.togglePlayPause()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = buttonFg)
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play",
                                    tint = buttonFg,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = if (isPlaying) "Pause" else "Play",
                                    fontFamily = NothingFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 19.sp,
                                    color = buttonFg
                                )
                            }
                        }
                    }

                    // Hit area runs from the screen edge to the Play button (the icon itself is unchanged
                    // and sits where it always did: 48dp button minus 43dp icon = 2.5dp inset).
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(58.dp)
                            .clip(AppShapes.Medium)
                            .clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                vm.skipToNext()
                            },
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Icon(
                            Icons.Default.ArrowForward,
                            contentDescription = "Next",
                            tint = Color.White,
                            modifier = Modifier.padding(end = 2.5.dp).size(43.dp)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // ── Bottom bar ─────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        onShowAddToSheet()
                    }) {
                        Icon(Icons.Default.Add, contentDescription = "Add to playlist", tint = Color.White, modifier = Modifier.size(31.dp))
                    }

                    Text(
                        text = "LYRICS",
                        fontFamily = NothingFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = Color.White,
                        modifier = Modifier.clickable {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onShowLyrics()
                        }
                    )

                    PlayerOverflowMenuButton(
                        vm = vm,
                        context = context,
                        hapticsEnabled = hapticsEnabled,
                        song = song,
                        iconTint = Color.White,
                        onDismiss = onDismiss,
                        onNavigateQueue = onNavigateQueue,
                        onShowShareChoice = onShowShareChoice,
                        onShowSleepDialog = onShowSleepDialog,
                        onShowTempoPitchDialog = onShowTempoPitchDialog
                    )
                }
            }
        }

        // ── Immersive-state pause button (bottom-right corner of the card) ─────
        // Tapping it toggles play/pause AND returns to normal (full-controls) mode — it
        // doesn't just play/pause in place. Opaque, theme-colored (not the old translucent
        // black/white), but stays this same small size rather than growing to match the
        // normal-mode pill.
        androidx.compose.animation.AnimatedVisibility(
            visible = isImmersive,
            enter = androidx.compose.animation.fadeIn(tween(IMMERSIVE_FADE_MS)),
            exit = androidx.compose.animation.fadeOut(tween(IMMERSIVE_FADE_MS)),
            modifier = Modifier.align(Alignment.BottomEnd)
        ) {
            Box(
                modifier = Modifier
                    .padding(14.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(buttonBg)
                    .clickable {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.togglePlayPause()
                        onToggleImmersive()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = buttonFg)
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = buttonFg,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun DashedProgressBar(
    progress: Float,
    onSeek: (Float) -> Unit,
    onDragging: (Float) -> Unit,
    onScrubStart: () -> Unit = {},
    onScrubEnd: () -> Unit = {},
    modifier: Modifier = Modifier,
    hapticsEnabled: Boolean,
    context: android.content.Context,
    isDarkMode: Boolean = true,
    // Lets a face that sits on top of album art (V2's Player face) pass a legible unfilled-dash
    // color instead of the normal dark/light-theme one, which is invisible over a photo.
    unfilledColorOverride: Color? = null
) {
    val totalDashes = 30
    var barWidthPx by remember { mutableStateOf(0f) }
    var dragProgress by remember { mutableStateOf<Float?>(null) }

    // Keep the pointer-input coroutine stable, but always give it the latest callbacks. Without
    // this, opening the player on one song and then changing songs while it stays open leaves the
    // gesture handler holding the previous song's duration.
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnDragging by rememberUpdatedState(onDragging)
    val latestProgress by rememberUpdatedState(progress)
    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)

    val displayProgress = dragProgress ?: progress
    val displayFilled = (displayProgress * totalDashes).toInt()
    var lastFilled by remember { mutableStateOf(displayFilled) }

    LaunchedEffect(displayFilled) {
        if (dragProgress != null && displayFilled != lastFilled && hapticsEnabled) {
            HapticUtils.performSubtleHaptic(context)
            lastFilled = displayFilled
        }
    }

    val unfilledColor = unfilledColorOverride ?: if (isDarkMode) Color(0xFF333333) else Color(0xFFBDBDBD)

    Row(
        modifier = modifier
            .height(24.dp)
            .onSizeChanged { barWidthPx = it.width.toFloat() }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (barWidthPx > 0) {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            latestOnScrubStart()
                            dragProgress = (offset.x / barWidthPx).coerceIn(0f, 1f)
                            lastFilled = (dragProgress!! * totalDashes).toInt()
                            latestOnDragging(dragProgress!!)
                        }
                    },
                    onDragEnd = {
                        dragProgress?.let { latestOnSeek(it) }
                        dragProgress = null
                        latestOnScrubEnd()
                    },
                    onDragCancel = {
                        dragProgress = null
                        latestOnScrubEnd()
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        if (barWidthPx > 0) {
                            val current = dragProgress ?: latestProgress
                            dragProgress = (current + dragAmount / barWidthPx).coerceIn(0f, 1f)
                            latestOnDragging(dragProgress!!)
                        }
                    }
                )
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        repeat(totalDashes) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(AppShapes.Tiny)
                    .background(
                        if (index < displayFilled) Color(0xFFFF0000) else unfilledColor
                    )
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        latestOnSeek((index + 1).toFloat() / totalDashes.toFloat())
                    }
            )
        }
    }
}

fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}
