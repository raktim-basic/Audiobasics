package com.rkd.audiobasics

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.rkd.audiobasics.ui.DebugLogOverlay
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.navigation3.runtime.NavKey
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.runtime.CompositionLocalProvider
import com.rkd.audiobasics.ui.rememberEdgeHapticsOverscrollFactory
import com.rkd.audiobasics.ui.LocalHapticsEnabled
import com.rkd.audiobasics.ui.LocalNavigateGlobalSearch
import com.rkd.audiobasics.ui.LocalNavigateHome
import com.rkd.audiobasics.ui.LocalMorphOverlay
import com.rkd.audiobasics.ui.LocalSongInfo
import com.rkd.audiobasics.ui.LocalPlayPulse
import com.rkd.audiobasics.ui.LocalStreamOnly
import com.rkd.audiobasics.ui.theme.LocalImmersiveText
import com.rkd.audiobasics.ui.PlayPulseState
import com.rkd.audiobasics.ui.SongInfoPopup
import com.rkd.audiobasics.ui.FullscreenPlayerSheet
import com.rkd.audiobasics.ui.MonochromeExcept
import com.rkd.audiobasics.ui.PlayerBarHeight
import com.rkd.audiobasics.ui.MorphAlertDialog
import com.rkd.audiobasics.ui.MorphOverlayHost
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.rkd.audiobasics.ui.MorphOverlayState
import com.rkd.audiobasics.ui.MorphPlacement
import com.rkd.audiobasics.ui.MorphPopup
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.media3.common.util.UnstableApi
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.rkd.audiobasics.data.Album
import com.rkd.audiobasics.data.Artist
import com.rkd.audiobasics.data.db.PlaylistEntity
import com.rkd.audiobasics.navigation.AlbumDetailKey
import com.rkd.audiobasics.navigation.AlbumsKey
import com.rkd.audiobasics.navigation.ArtistDetailKey
import com.rkd.audiobasics.navigation.CustomPlaylistKey
import com.rkd.audiobasics.navigation.EngineInfoKey
import com.rkd.audiobasics.navigation.HomeKey
import com.rkd.audiobasics.navigation.LibraryKey
import com.rkd.audiobasics.navigation.LikedKey
import com.rkd.audiobasics.navigation.QueueKey
import com.rkd.audiobasics.navigation.SearchAlbumsKey
import com.rkd.audiobasics.navigation.SearchArtistsKey
import com.rkd.audiobasics.navigation.SearchKey
import com.rkd.audiobasics.navigation.SettingsKey
import com.rkd.audiobasics.navigation.UpdaterKey
import com.rkd.audiobasics.ui.AddToPlaylistSheet
import com.rkd.audiobasics.ui.AlbumScreen
import com.rkd.audiobasics.ui.APP_CURRENT_VERSION
import com.rkd.audiobasics.ui.ArtistScreen
import com.rkd.audiobasics.ui.CreatePlaylistDialog
import com.rkd.audiobasics.ui.CustomPlaylistScreen
import com.rkd.audiobasics.ui.NAV_ANIMATION_DURATION_MS
import com.rkd.audiobasics.ui.defaultPopTransform
import com.rkd.audiobasics.ui.defaultPushTransform
import com.rkd.audiobasics.ui.EngineInfoScreen
import com.rkd.audiobasics.ui.HomeScreen
import com.rkd.audiobasics.ui.LibraryScreen
import com.rkd.audiobasics.ui.LikedScreen
import com.rkd.audiobasics.api.account.LibraryUpload
import com.rkd.audiobasics.ui.LibraryRefresh
import com.rkd.audiobasics.ui.LibraryRefreshOverlay
import com.rkd.audiobasics.ui.MusicViewModel
import com.rkd.audiobasics.ui.PlayerBar
import com.rkd.audiobasics.ui.PlayerDialog
import com.rkd.audiobasics.ui.QueueScreen
import com.rkd.audiobasics.ui.SavedAlbumsScreen
import com.rkd.audiobasics.ui.SearchAlbumsScreen
import com.rkd.audiobasics.ui.SearchArtistsScreen
import com.rkd.audiobasics.ui.SearchScreen
import com.rkd.audiobasics.ui.StreamErrorDialog
import com.rkd.audiobasics.ui.SettingsScreen
import com.rkd.audiobasics.ui.AppLinksNudgeDialog
import com.rkd.audiobasics.ui.UpdateAvailableDialog
import com.rkd.audiobasics.ui.WallpaperResetPrompt
import com.rkd.audiobasics.ui.PlayerOnboardingDialog
import com.rkd.audiobasics.ui.SmartInputsDialog
import com.rkd.audiobasics.utils.AudiobasicsLinks
import com.rkd.audiobasics.utils.EasterEggUtils
import com.rkd.audiobasics.ui.UpdaterScreen
import com.rkd.audiobasics.ui.fetchLatestAppVersion
import com.rkd.audiobasics.ui.resetAllCustomPlaylistScroll
import com.rkd.audiobasics.ui.resetCustomPlaylistScroll
import com.rkd.audiobasics.ui.resetLikedScreenScroll
import com.rkd.audiobasics.ui.theme.AmoledBlack
import com.rkd.audiobasics.ui.theme.AppTheme
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import dagger.hilt.android.AndroidEntryPoint

private const val NOTIF_CHANNEL_ID = "audiobasics_updates"
private const val NOTIF_ID = 1001

// Settings, Updater, and EngineInfo together form the "settings flow" — Updater and
// EngineInfo are only ever reached by pushing deeper from Settings. Used below to tell
// "opening/closing the settings flow" (gets the special slide) apart from "navigating
// within it" (Settings -> Updater -> EngineInfo, or back, which keeps the scale+fade
// default) even though a second SettingsKey can itself be pushed from within the flow
// (Updater's onNavigateLibrary) — that push/pop still counts as "within."
private fun isSettingsSubtree(key: NavKey): Boolean =
    key is SettingsKey || key is UpdaterKey || key is EngineInfoKey

private enum class SlideKind { LEFT, RIGHT, NONE }

// Push: Queue always slides in right-to-left; Settings always slides in left-to-right
// when entered from outside the settings flow. Everything else (NONE) keeps the
// scale+fade default, including pushes deeper within the settings flow itself.
private fun pushSlideKind(initial: NavKey?, target: NavKey?): SlideKind = when {
    target is QueueKey -> SlideKind.LEFT
    target is SettingsKey && initial != null && !isSettingsSubtree(initial) -> SlideKind.RIGHT
    else -> SlideKind.NONE
}

// Pop: the exact reverse of pushSlideKind() above — Queue closing slides left-to-right,
// Settings closing (back out of the whole settings flow) slides right-to-left. Shared by
// popTransitionSpec and predictivePopTransitionSpec so the gesture-driven preview matches
// the regular back animation.
private fun popSlideKind(initial: NavKey?, target: NavKey?): SlideKind = when {
    initial is QueueKey -> SlideKind.RIGHT
    initial is SettingsKey && target != null && !isSettingsSubtree(target) -> SlideKind.LEFT
    else -> SlideKind.NONE
}

// Builds the actual ContentTransform for a given SlideKind. Receiver is star-projected
// (AnimatedContentTransitionScope<*>) rather than naming NavDisplay's exact type parameter
// (which has changed shape across Nav3 releases) — slideIntoContainer/slideOutOfContainer
// don't need to know the specific type argument, so this compiles regardless of what
// NavDisplay wraps entries in internally.
private fun AnimatedContentTransitionScope<*>.slideTransform(
    kind: SlideKind,
    isPush: Boolean
): ContentTransform = when (kind) {
    SlideKind.LEFT -> slideIntoContainer(
        AnimatedContentTransitionScope.SlideDirection.Left,
        animationSpec = tween(NAV_ANIMATION_DURATION_MS)
    ) togetherWith slideOutOfContainer(
        AnimatedContentTransitionScope.SlideDirection.Left,
        animationSpec = tween(NAV_ANIMATION_DURATION_MS)
    )
    SlideKind.RIGHT -> slideIntoContainer(
        AnimatedContentTransitionScope.SlideDirection.Right,
        animationSpec = tween(NAV_ANIMATION_DURATION_MS)
    ) togetherWith slideOutOfContainer(
        AnimatedContentTransitionScope.SlideDirection.Right,
        animationSpec = tween(NAV_ANIMATION_DURATION_MS)
    )
    SlideKind.NONE -> if (isPush) defaultPushTransform() else defaultPopTransform()
}

@UnstableApi
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    // Which date easter eggs were on when this activity was created (see EasterEggUtils.stateKey).
    private var eggStateAtCreate = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        eggStateAtCreate = EasterEggUtils.stateKey()

        // The saved list positions live in memory, which survives the app being cleared from
        // recents while the player service keeps the process alive. A fresh start (not a
        // rotation) must open Liked and playlists at the top.
        val freshOpen = savedInstanceState == null
        if (savedInstanceState == null) {
            resetLikedScreenScroll()
            resetAllCustomPlaylistScroll()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        createNotificationChannel()
        // The popup is for a fresh open only (not a rotation, not returning to a running app) and not
        // when the user got here by tapping the update notification, which opens the updater itself.
        checkForUpdateAndNotify(
            showPopup = freshOpen && !intent.getBooleanExtra("OPEN_UPDATER", false)
        )

        setContent {
            val vm: MusicViewModel = viewModel(
                factory = ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            )
            val isDarkMode by vm.isDarkMode.collectAsState()

            val openUpdater = intent.getBooleanExtra("OPEN_UPDATER", false)
            if (openUpdater) vm.triggerUpdater()

            // Smart Inputs — cold start via the share sheet. Warm-start re-shares while the
            // app is already running are handled in onNewIntent() instead (see below), since
            // this LaunchedEffect(Unit) only ever runs once per Activity creation.
            LaunchedEffect(Unit) {
                if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.handleSharedYoutubeLink(it) }
                }
                // Audiobasics Links — cold start via a tapped song/album link. Warm-start is
                // handled in onNewIntent() below, same split as Smart Inputs above.
                if (intent.action == Intent.ACTION_VIEW) {
                    handleAudiobasicsLinkUri(intent.data, vm)
                }
                // One-time nudge toward manually enabling Audiobasics Link handling in
                // Settings, in case automatic verification didn't take effect.
                vm.checkAppLinksNudge(this@MainActivity)
                // Pull the account library on a fresh open only (only if an account is linked);
                // shows the same indicator as pull-to-refresh. Not when returning to an app that
                // is still running, and not after a rotation or other recreation.
                if (freshOpen) LibraryRefresh.refreshOnLaunch(vm, this@MainActivity)
                LibraryUpload.launchNotice(this@MainActivity)
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        vm.syncState()
                        vm.checkForUpdate()
                        // Re-check every resume, not just cold start — the user can revoke
                        // Audiobasics Link handling from system Settings at any time (or back
                        // out of the Enable flow without finishing it), so a one-time check
                        // wouldn't catch that. This is mandatory — there's no way to opt out
                        // of it short of actually enabling the link in Settings.
                        vm.checkAppLinksNudge(this@MainActivity)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            var blackStatusBar by remember { mutableStateOf(false) }
            AppTheme(darkTheme = isDarkMode, blackStatusBar = blackStatusBar) {
                val logsEnabled by vm.logsEnabled.collectAsState()
                Box(modifier = Modifier.fillMaxSize()) {
                    AudiobasicsApp(
                        vm = vm,
                        isDarkMode = isDarkMode,
                        onBlackStatusBarChange = { blackStatusBar = it }
                    )
                    DebugLogOverlay(logsEnabled = logsEnabled)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The process can live for weeks (the live wallpaper keeps it alive), so the date easter eggs
        // are checked here on every open instead of once at process start.
        EasterEggUtils.applyAnniversaryIcon(this)
        // If the activity stayed alive across midnight into or out of an egg day, recreate it so the
        // fonts and player style are applied. Saved state restores the screen.
        if (EasterEggUtils.stateKey() != eggStateAtCreate) recreate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("OPEN_UPDATER", false)) {
            val vm = ViewModelProvider(
                this,
                ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            )[MusicViewModel::class.java]
            vm.triggerUpdater()
        }
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                val vm = ViewModelProvider(
                    this,
                    ViewModelProvider.AndroidViewModelFactory.getInstance(application)
                )[MusicViewModel::class.java]
                vm.handleSharedYoutubeLink(text)
            }
        }
        if (intent.action == Intent.ACTION_VIEW) {
            val vm = ViewModelProvider(
                this,
                ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            )[MusicViewModel::class.java]
            handleAudiobasicsLinkUri(intent.data, vm)
        }
    }

    /** Shared by both the cold-start LaunchedEffect and onNewIntent — parses an incoming
     *  Audiobasics Link (see AudiobasicsLinks.parse) and dispatches to the ViewModel. */
    private fun handleAudiobasicsLinkUri(uri: Uri?, vm: MusicViewModel) {
        when (val parsed = AudiobasicsLinks.parse(uri)) {
            is AudiobasicsLinks.ParsedLink.SongLink -> vm.handleAudiobasicsSongLink(parsed.videoId)
            is AudiobasicsLinks.ParsedLink.AlbumLink -> vm.handleAudiobasicsAlbumLink(parsed.albumId, parsed.title, parsed.thumbnail, parsed.year)
            is AudiobasicsLinks.ParsedLink.ArtistLink -> vm.handleAudiobasicsArtistLink(parsed.artistId, parsed.name)
            null -> {}
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIF_CHANNEL_ID,
                "App Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Notifications for new Audiobasics updates" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun checkForUpdateAndNotify(showPopup: Boolean) {
        CoroutineScope(Dispatchers.IO).launch {
            val latest = fetchLatestAppVersion() ?: return@launch
            if (latest == APP_CURRENT_VERSION) return@launch
            if (showPopup) {
                // Same activity-scoped ViewModel the UI uses; fetched on the main thread.
                runOnUiThread {
                    ViewModelProvider(
                        this@MainActivity,
                        ViewModelProvider.AndroidViewModelFactory.getInstance(application)
                    )[MusicViewModel::class.java].showUpdatePopup(latest)
                }
            }
            val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                putExtra("OPEN_UPDATER", true)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                this@MainActivity, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(this@MainActivity, NOTIF_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_cassette)
                .setContentTitle("Audiobasics update available")
                .setContentText("Version $latest is now available. Tap to update.")
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notif)
        }
    }
}

@UnstableApi
@Composable
fun AudiobasicsApp(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBlackStatusBarChange: (Boolean) -> Unit = {}
) {
    val currentSong by vm.currentSong.collectAsState()
    val isPlaying by vm.isPlaying.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val showStorageLow by vm.showStorageLow.collectAsState()
    val streamOnly by vm.streamOnly.collectAsState()
    val immersiveText by vm.immersiveText.collectAsState()
    val navigateToUpdater by vm.navigateToUpdater.collectAsState()
    val smartInputsVisible by vm.smartInputsVisible.collectAsState()
    val smartInputsLoading by vm.smartInputsLoading.collectAsState()
    val smartInputsLinkSong by vm.smartInputsLinkSong.collectAsState()
    val smartInputsMatches by vm.smartInputsMatches.collectAsState()
    val pendingAlbumLinkNavigation by vm.pendingAlbumLinkNavigation.collectAsState()
    val pendingArtistLinkNavigation by vm.pendingArtistLinkNavigation.collectAsState()
    val showAppLinksNudge by vm.showAppLinksNudge.collectAsState()
    val updatePopupVersion by vm.updatePopupVersion.collectAsState()
    val showPlayerOnboarding by vm.showPlayerOnboarding.collectAsState()
    val streamErrors by vm.streamErrors.collectAsState()

    val backStack = rememberNavBackStack(HomeKey)
    var showPlayerDialog by remember { mutableStateOf(false) }
    // Settings > Appearance > Player design > Fullscreen: the player is a slide-up sheet that
    // grows out of the player bar (FullscreenPlayerSheet) instead of the card popup. The
    // Feb 22 anniversary egg forces the classic card for the day, so it also overrides this.
    val fullscreenPlayerPref by vm.fullscreenPlayer.collectAsState()
    val useFullscreenPlayer = fullscreenPlayerPref && !vm.isAnniversaryDay
    var addToSheetSong by remember { mutableStateOf<com.rkd.audiobasics.data.Song?>(null) }
    var songInfoSong by remember { mutableStateOf<com.rkd.audiobasics.data.Song?>(null) }
    // Press-driven typography emphasis; each clickable releases it on finger-up/cancel.
    val playPulse = remember { PlayPulseState() }
    val openSongInfo = remember { { song: com.rkd.audiobasics.data.Song -> songInfoSong = song } }
    var showCreatePlaylistFromSheet by remember { mutableStateOf(false) }

    // Which special slide (if any) the transition currently in flight should use. Set
    // explicitly at each push()/navigateBack() call site, immediately before the backStack
    // mutation that triggers it — read back inside transitionSpec/popTransitionSpec below.
    // This sidesteps needing to know the exact type NavDisplay wraps entries in internally
    // (it's changed shape across Nav3 releases); we already fully control every navigation
    // call site ourselves, so there's no need to reverse-engineer it from the transition
    // scope's targetState/initialState.
    var pendingSlideKind by remember { mutableStateOf(SlideKind.NONE) }

    LaunchedEffect(navigateToUpdater) {
        if (navigateToUpdater) {
            pendingSlideKind = SlideKind.NONE
            backStack.clear()
            backStack.addAll(listOf(HomeKey, SettingsKey(), UpdaterKey))
            vm.onUpdaterNavigated()
        }
    }

    // push()/navigateBack() are the only places the back stack is ever mutated. Each one
    // decides pendingSlideKind BEFORE mutating, from the stack state as it stood just prior
    // to the change — see the comment on pendingSlideKind above for why.
    fun push(key: NavKey) {
        pendingSlideKind = pushSlideKind(backStack.lastOrNull(), key)
        backStack.add(key)
    }

    // Swaps the top of the stack for a new key instead of pushing on top of it — used when a
    // screen turns out to have been just a waypoint (e.g. SearchAlbumsScreen auto-matching a
    // single confident result), so back from the new screen skips it entirely.
    fun replaceTop(key: NavKey) {
        val revealed = backStack.getOrNull(backStack.size - 2)
        pendingSlideKind = pushSlideKind(revealed, key)
        backStack.removeLastOrNull()
        backStack.add(key)
    }

    fun navigateBack() {
        if (backStack.size > 1) {
            val leaving = backStack.last()
            when (leaving) {
                is SearchKey -> vm.clearSearch()
                is LikedKey -> resetLikedScreenScroll()
                is CustomPlaylistKey -> resetCustomPlaylistScroll(leaving.playlist.id)
                else -> {}
            }
            val revealed = backStack.getOrNull(backStack.size - 2)
            pendingSlideKind = popSlideKind(leaving, revealed)
            backStack.removeLastOrNull()
        }
    }

    // Per-screen cleanup that navigateBack() does for the one screen it closes; here it runs for every
    // screen a multi-step jump closes.
    fun cleanupLeaving(key: NavKey) {
        when (key) {
            is SearchKey -> vm.clearSearch()
            is LikedKey -> resetLikedScreenScroll()
            is CustomPlaylistKey -> resetCustomPlaylistScroll(key.playlist.id)
            else -> {}
        }
    }

    // Long-press on a pill's back button: straight back to Home, closing everything in between.
    fun navigateHome() {
        if (backStack.size > 1) {
            val leaving = backStack.last()
            backStack.drop(1).forEach { cleanupLeaving(it) }
            pendingSlideKind = popSlideKind(leaving, backStack.first())
            while (backStack.size > 1) backStack.removeLastOrNull()
        }
    }

    // Long-press on a pill's search: open the global search on top of the current screen, so back
    // returns here. If a global search is already open lower in the stack, return to it instead of
    // stacking a second copy.
    fun openGlobalSearch() {
        val existing = backStack.indexOfLast { it is SearchKey }
        when {
            existing < 0 -> push(SearchKey)
            existing < backStack.size - 1 -> {
                val leaving = backStack.last()
                backStack.drop(existing + 1).forEach { cleanupLeaving(it) }
                pendingSlideKind = popSlideKind(leaving, backStack[existing])
                while (backStack.size - 1 > existing) backStack.removeLastOrNull()
            }
        }
    }
    val goHome = remember { { navigateHome() } }
    val goGlobalSearch = remember { { openGlobalSearch() } }

    LaunchedEffect(pendingAlbumLinkNavigation) {
        pendingAlbumLinkNavigation?.let { album ->
            push(AlbumDetailKey(album))
            vm.onAudiobasicsAlbumLinkNavigated()
        }
    }

    LaunchedEffect(pendingArtistLinkNavigation) {
        pendingArtistLinkNavigation?.let { (name, artistId) ->
            push(ArtistDetailKey(name, artistId))
            vm.onAudiobasicsArtistLinkNavigated()
        }
    }

    // Single overlay host for morph (container-transform) popups — see MorphOverlay.kt.
    // Keep the state here so the system-bar appearance can follow any dimmed Center popup too.
    val morphOverlay = remember { MorphOverlayState() }

    // In light mode the normal status bar uses dark icons. Center morph popups dim the app
    // underneath them, though, so the status bar needs light icons for the same duration as the
    // dimmed overlay. Keep this tied to the actual overlay stack rather than individual dialog
    // booleans so newly-added floating dialogs get the same behavior automatically.
    val hasDimmedFloatingWindow = showStorageLow || morphOverlay.entries.any {
        it.placement == MorphPlacement.Center
    }
    // Must stay identical to PlayerBar's background (bgColor) so the nav bar reads as part of it.
    val miniPlayerBarColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE0E0E0)
    val view = LocalView.current
    SideEffect {
        val window = (view.context as android.app.Activity).window
        val controller = WindowCompat.getInsetsController(window, view)
        // Android 15+ uses edge-to-edge, so when a Center popup dims the app in
        // light mode, switch to light status-bar icons so they remain visible.
        // On Android 14 and below, keep the normal dark icons in light mode;
        // changing them while a popup is open also changes the legacy bar appearance.
        controller.isAppearanceLightStatusBars = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            !isDarkMode && !hasDimmedFloatingWindow
        } else {
            !isDarkMode
        }

        // Navigation bar: same logic as the status bar above. The icon appearance used to be set
        // only on Android 14 and below, so on 15+ the bar kept its default (light icons) and the
        // system drew a dark contrast scrim over the app in light mode. Turn the scrim off so the
        // strip we draw behind the bar (the mini player's colour) is what shows, and pick icons
        // the same way as the status bar.
        controller.isAppearanceLightNavigationBars = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            !isDarkMode && !hasDimmedFloatingWindow
        } else {
            !isDarkMode
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        // Android 14 and below: the window isn't edge-to-edge, so the bar is a plain opaque colour.
        // Match the mini player, and pre-blend the popup scrim (50% black, see MorphOverlay) so the
        // bar dims together with the rest of the screen.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val base = miniPlayerBarColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = (
                if (hasDimmedFloatingWindow) Color.Black.copy(alpha = 0.5f).compositeOver(base) else base
            ).toArgb()
        }
    }

    // Use one app-wide Compose long-press threshold so clickable, draggable, and custom
    // gesture handlers all resolve long presses consistently.
    val defaultViewConfiguration = LocalViewConfiguration.current
    val appViewConfiguration = remember(defaultViewConfiguration) {
        object : androidx.compose.ui.platform.ViewConfiguration by defaultViewConfiguration {
            override val longPressTimeoutMillis: Long = 200L
        }
    }
    // A tick when any vertical scroll reaches the top or bottom (see EdgeHaptics.kt). Provided here so
    // it covers every screen and popup below.
    val edgeHapticsOn by vm.hapticsEnabled.collectAsState()
    val edgeOverscroll = rememberEdgeHapticsOverscrollFactory(edgeHapticsOn)
    CompositionLocalProvider(
        LocalMorphOverlay provides morphOverlay,
        LocalSongInfo provides openSongInfo,
        LocalPlayPulse provides playPulse,
        LocalStreamOnly provides streamOnly,
        LocalImmersiveText provides immersiveText,
        LocalViewConfiguration provides appViewConfiguration,
        LocalOverscrollFactory provides edgeOverscroll
    ) {

    if (showStorageLow) {
        val lowTextColor = if (isDarkMode) Color.White else Color.Black
        MorphAlertDialog(
            onDismissRequest = { vm.dismissStorageLow() },
            isDarkMode = isDarkMode,
            title = {
                Text("Storage Low", fontFamily = NothingFont, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = lowTextColor)
            },
            text = { Text("Cannot download song — less than 1GB storage available.", fontFamily = BodyFont, color = lowTextColor) },
            confirmButton = {
                TextButton(onClick = { vm.dismissStorageLow() }) {
                    Text("OK", fontFamily = BodyFont, fontWeight = FontWeight.Bold, color = Color.Red)
                }
            }
        )
    }

    if (showPlayerDialog && currentSong != null) {
        MorphPopup(
            onDismissRequest = { showPlayerDialog = false },
            placement = MorphPlacement.Center,
            wide = true,
            bare = true
        ) { _ ->
            PlayerDialog(
                vm = vm,
                isDarkMode = isDarkMode,
                onDismiss = { showPlayerDialog = false },
                onNavigateQueue = { showPlayerDialog = false; push(QueueKey) },
                onNavigateArtist = { name, artistId ->
                    showPlayerDialog = false
                    push(ArtistDetailKey(name, artistId ?: ""))
                },
                onNavigateAlbum = { query, expectedTitle, expectedArtist ->
                    showPlayerDialog = false
                    // Search for the album by name rather than browsing this specific id —
                    // YTM itself sometimes has more than one catalog entry for what's really
                    // the same album, so search reliably lands on a real, complete result
                    // instead of risking opening a different, possibly-incomplete duplicate.
                    // expectedTitle/expectedArtist let SearchAlbumsScreen skip straight to the
                    // album when the first result is a confident match.
                    push(SearchAlbumsKey(query, expectedTitle, expectedArtist))
                }
            )
        }
    }

    // Global Add-to-playlist sheet
    addToSheetSong?.let { song ->
        val context = LocalContext.current
        val hapticsEnabled by vm.hapticsEnabled.collectAsState()
        AddToPlaylistSheet(
            song = song,
            vm = vm,
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onDismiss = { addToSheetSong = null },
            onCreateNew = { showCreatePlaylistFromSheet = true }
        )
    }

    // Global Song info popup — opened from any song's 3-dot menu via LocalSongInfo
    songInfoSong?.let { song ->
        val context = LocalContext.current
        SongInfoPopup(
            song = song,
            vm = vm,
            isDarkMode = isDarkMode,
            context = context,
            onDismiss = { songInfoSong = null },
            onNavigateArtist = { name, artistId ->
                // Smart Inputs can be the screen underneath; don't leave it hovering over the new one.
                vm.dismissSmartInputs()
                push(ArtistDetailKey(name, artistId ?: ""))
            },
            onNavigateAlbum = { query, expectedTitle, expectedArtist ->
                vm.dismissSmartInputs()
                push(SearchAlbumsKey(query, expectedTitle, expectedArtist))
            }
        )
    }

    // Smart Inputs — shown after sharing a YouTube link into Audiobasics (see MainActivity)
    if (smartInputsVisible) {
        val context = LocalContext.current
        val hapticsEnabled by vm.hapticsEnabled.collectAsState()
        SmartInputsDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            loading = smartInputsLoading,
            linkSong = smartInputsLinkSong,
            matches = smartInputsMatches,
            vm = vm,
            onDismiss = { vm.dismissSmartInputs() },
            onPlayLinkSong = { vm.playSmartInputsLinkSong() },
            onAddToSheet = { song -> addToSheetSong = song }
        )
    }

    // One-time nudge toward enabling Audiobasics Link handling in Settings (see MainActivity's
    // vm.checkAppLinksNudge call and AudiobasicsLinks.isDomainLinkHandlingEnabled)
    // First launch: pick a player design before anything else asks for attention.
    if (showPlayerOnboarding) {
        val context = LocalContext.current
        val hapticsEnabled by vm.hapticsEnabled.collectAsState()
        PlayerOnboardingDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            initialDesign = vm.currentPlayerDesign(),
            onConfirm = { vm.completePlayerOnboarding(it) }
        )
    }
    if (showAppLinksNudge && !showPlayerOnboarding) {
        val context = LocalContext.current
        val hapticsEnabled by vm.hapticsEnabled.collectAsState()
        AppLinksNudgeDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onEnable = {
                com.rkd.audiobasics.utils.AudiobasicsLinks.openLinkHandlingSettings(context)
                vm.dismissAppLinksNudge()
            }
        )
    }
    // A newer version exists (see UpdateAvailableDialog in UpdateDialogs.kt). Waits behind the mandatory prompts.
    updatePopupVersion?.let { version ->
        if (!showPlayerOnboarding && !showAppLinksNudge) {
            val updateContext = LocalContext.current
            val updateHaptics by vm.hapticsEnabled.collectAsState()
            UpdateAvailableDialog(
                version = version,
                isDarkMode = isDarkMode,
                hapticsEnabled = updateHaptics,
                context = updateContext,
                onCancel = { vm.dismissUpdatePopup() },
                onUpdate = {
                    vm.dismissUpdatePopup()
                    vm.triggerUpdater()
                }
            )
        }
    }
    // Lock screen wallpaper was reset by the system (force stop / crash): announce it (see WallpaperResetDialog.kt)
    if (!showPlayerOnboarding && !showAppLinksNudge) {
        val wallpaperContext = LocalContext.current
        val wallpaperHaptics by vm.hapticsEnabled.collectAsState()
        WallpaperResetPrompt(isDarkMode, wallpaperHaptics, wallpaperContext)
    }
    // Playback / download failures (see StreamErrorDialog.kt)
    streamErrors?.let { errors ->
        val context = LocalContext.current
        val hapticsEnabled by vm.hapticsEnabled.collectAsState()
        StreamErrorDialog(
            state = errors,
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onDismiss = { vm.dismissStreamErrors() }
        )
    }
    if (showCreatePlaylistFromSheet) {
        val hapticsEnabled by vm.hapticsEnabled.collectAsState()
        CreatePlaylistDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            onDismiss = { showCreatePlaylistFromSheet = false },
            onCreate = { name, emoji -> vm.createPlaylistAwait(name, emoji) }
        )
    }

    // NavDisplay keeps each NavEntry's content lambda from the moment the entry was created, so
    // a plain `isDarkMode` captured in the entryProvider below stays frozen at its old value
    // until the entry is rebuilt (e.g. after leaving Settings). Changing the theme from inside
    // Settings therefore updated the status/nav bars and the root background but not the page
    // itself. Reading through a State makes those entries recompose when the theme changes.
    val isDarkModeNow by rememberUpdatedState(isDarkMode)

    // The status bar strip follows the header below it. Screens WITH a header (Library, Liked,
    // Settings, ...) keep it gray to match the header. Screens whose top is plain body (Home,
    // Search, Updater, Engine info) have no header, so the strip goes pure black to blend into
    // the black body instead of looking like a stray gray band. (On Android < 15 the window's
    // status-bar color is set from this in AppTheme; on 15+ the root background shows through.)
    val topKey = backStack.lastOrNull()
    val headerlessScreen = topKey is HomeKey || topKey is SearchKey ||
        topKey is UpdaterKey || topKey is EngineInfoKey
    val blackStatus = isDarkMode && headerlessScreen
    SideEffect { onBlackStatusBarChange(blackStatus) }

    // Colour of the status-bar / navigation-bar strips only (see the Column below).
    val rootBgColor = when {
        !isDarkMode -> Color(0xFFF5F5F5)
        blackStatus -> Color.Black
        else -> Color(0xFF121212)
    }

    // The page colour behind the whole nav stack. Every screen's body is pure black in dark mode,
    // so this must be black too. It used to be rootBgColor, which flips to the lighter gray the
    // instant you navigate from a headerless screen to a header screen: while the two pages
    // cross-fade, neither fully covers the other, so the gray root showed through as a flicker.
    // (Navigating TO Home never flickered because the root turns black there.)
    val pageBgColor = if (isDarkMode) AmoledBlack else Color(0xFFF5F5F5)

    // The system-bar strips keep following the header colour, but ease over with the page
    // transition instead of snapping.
    val stripColor by animateColorAsState(
        targetValue = rootBgColor,
        animationSpec = tween(NAV_ANIMATION_DURATION_MS),
        label = "systemBarStripColor"
    )
    val density = LocalDensity.current
    val statusBarPx = WindowInsets.statusBars.getTop(density).toFloat()
    val navBarPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    // Classic and New player styles: the bar sits above the navigation bar, so the played shade
    // continues across the strip drawn behind the navigation bar. (The Fullscreen style draws its
    // own, inside the sheet.) The states are only read while drawing, so nothing recomposes.
    val barPositionState = vm.currentPosition.collectAsState()
    val barDurationState = vm.duration.collectAsState()
    val barPlayedShade = com.rkd.audiobasics.ui.playerBarPlayedShade(isDarkMode)
    val showBarShade = !useFullscreenPlayer && currentSong != null

    // Root box for the nav stack + player bar. MorphOverlayHost (below) draws above both;
    // LocalMorphOverlay is provided further up, around this whole function body, so every
    // dialog and menu declared earlier (storage-low alert, PlayerDialog, AddToPlaylistSheet,
    // CreatePlaylistDialog, Smart Inputs, App Links nudge) can also call overlay.show(...).
    Box(modifier = Modifier.fillMaxSize()) {
    MonochromeExcept(overlay = morphOverlay, modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(pageBgColor)
            .drawBehind {
                // Drawn before systemBarsPadding, so these land in the inset areas.
                drawRect(stripColor, topLeft = Offset.Zero, size = Size(size.width, statusBarPx))
                // Navigation-bar strip = the mini player's colour, in both themes. It is drawn
                // under the popup scrim (MorphOverlayHost), so it dims with the rest of the app.
                drawRect(
                    miniPlayerBarColor,
                    topLeft = Offset(0f, size.height - navBarPx),
                    size = Size(size.width, navBarPx)
                )
                if (showBarShade) {
                    val d = barDurationState.value
                    if (d > 0L) {
                        val played = (barPositionState.value.toFloat() / d.toFloat()).coerceIn(0f, 1f)
                        drawRect(
                            barPlayedShade,
                            topLeft = Offset(0f, size.height - navBarPx),
                            size = Size(size.width * played, navBarPx)
                        )
                    }
                }
            }
            .systemBarsPadding()
            .imePadding()
    ) {
        Box(modifier = Modifier.weight(1f)) {
            CompositionLocalProvider(
                LocalHapticsEnabled provides vm.hapticsEnabled.collectAsState().value,
                LocalNavigateHome provides goHome,
                LocalNavigateGlobalSearch provides goGlobalSearch
            ) {
            NavDisplay(
                backStack = backStack,
                modifier = Modifier.fillMaxSize(),
                onBack = { navigateBack() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                transitionSpec = { slideTransform(pendingSlideKind, isPush = true) },
                popTransitionSpec = { slideTransform(pendingSlideKind, isPush = false) },
                predictivePopTransitionSpec = {
                    // Unlike transitionSpec/popTransitionSpec above, this renders a live
                    // preview WHILE the user is still dragging — before navigateBack() has
                    // run and set pendingSlideKind, and before backStack has actually
                    // shrunk. So this one case does need to peek at backStack directly
                    // (still fully intact at this point) rather than reading
                    // pendingSlideKind.
                    val leaving = backStack.lastOrNull()
                    val revealed = if (backStack.size >= 2) backStack[backStack.size - 2] else null
                    slideTransform(popSlideKind(leaving, revealed), isPush = false)
                },
                entryProvider = { key ->
                    when (key) {
                        is HomeKey -> NavEntry(key) {
                            HomeScreen(
                                vm = vm,
                                onNavigateSearch = { push(SearchKey) },
                                onNavigateQueue = { push(QueueKey) },
                                onNavigateSettings = { push(SettingsKey()) },
                                onNavigateLogin = { push(SettingsKey(openAccount = true)) },
                                onNavigateLiked = { push(LikedKey) },
                                onNavigateAlbums = { push(AlbumsKey) },
                                onNavigateLibrary = { push(LibraryKey) }
                            )
                        }
                        is SearchKey -> NavEntry(key) {
                            SearchScreen(
                                vm = vm,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onNavigateQueue = { push(QueueKey) },
                                onAlbumClick = { album -> push(AlbumDetailKey(album)) },
                                onArtistClick = { artist -> push(ArtistDetailKey(artist.name, artist.id)) },
                                onAddTo = { song -> addToSheetSong = song }
                            )
                        }
                        is QueueKey -> NavEntry(key) {
                            QueueScreen(
                                vm = vm,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onAddTo = { song -> addToSheetSong = song }
                            )
                        }
                        is SettingsKey -> NavEntry(key) {
                            SettingsScreen(
                                vm = vm,
                                isDarkMode = isDarkModeNow,
                                openCache = key.openCache,
                                openLibrary = key.openLibrary,
                                openLogin = key.openLogin,
                                openAccount = key.openAccount,
                                onBack = { navigateBack() },
                                onNavigateUpdater = { push(UpdaterKey) }
                            )
                        }
                        is LikedKey -> NavEntry(key) {
                            LikedScreen(
                                vm = vm,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onNavigateQueue = { push(QueueKey) },
                                onNavigateCacheSettings = { push(SettingsKey(openCache = true)) },
                                onAddTo = { song -> addToSheetSong = song }
                            )
                        }
                        is AlbumsKey -> NavEntry(key) {
                            SavedAlbumsScreen(
                                vm = vm,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onNavigateQueue = { push(QueueKey) },
                                onAlbumClick = { album -> push(AlbumDetailKey(album)) }
                            )
                        }
                        is LibraryKey -> NavEntry(key) {
                            LibraryScreen(
                                vm = vm,
                                onBack = { navigateBack() },
                                onNavigateLiked = { push(LikedKey) },
                                onNavigateAlbums = { push(AlbumsKey) },
                                onNavigatePlaylist = { playlist -> push(CustomPlaylistKey(playlist)) },
                                onNavigateQueue = { push(QueueKey) }
                            )
                        }
                        is UpdaterKey -> NavEntry(key) {
                            UpdaterScreen(
                                vm = vm,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onEngineInfo = { push(EngineInfoKey) },
                                onNavigateLibrary = { push(SettingsKey(openLibrary = true)) }
                            )
                        }
                        is EngineInfoKey -> NavEntry(key) {
                            EngineInfoScreen(
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() }
                            )
                        }
                        is AlbumDetailKey -> NavEntry(key) {
                            AlbumScreen(
                                vm = vm,
                                album = key.album,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onNavigateQueue = { push(QueueKey) },
                                onNavigateArtist = { name, artistId ->
                                    push(ArtistDetailKey(name, artistId ?: ""))
                                },
                                onAddTo = { song -> addToSheetSong = song },
                                onNavigateCacheSettings = { push(SettingsKey(openCache = true)) },
                                onNavigateAlbum = { other -> push(AlbumDetailKey(other)) }
                            )
                        }
                        is ArtistDetailKey -> NavEntry(key) {
                            ArtistScreen(
                                vm = vm,
                                artistName = key.artistName,
                                artistBrowseId = key.artistBrowseId,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onAlbumClick = { album -> push(AlbumDetailKey(album)) },
                                onAddTo = { song -> addToSheetSong = song },
                                onNavigateQueue = { push(QueueKey) }
                            )
                        }
                        is SearchAlbumsKey -> NavEntry(key) {
                            SearchAlbumsScreen(
                                vm = vm,
                                query = key.query,
                                expectedTitle = key.expectedTitle,
                                expectedArtist = key.expectedArtist,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onAlbumClick = { album -> push(AlbumDetailKey(album)) },
                                onAutoMatchedAlbum = { album -> replaceTop(AlbumDetailKey(album)) },
                                onNavigateQueue = { push(QueueKey) }
                            )
                        }
                        is SearchArtistsKey -> NavEntry(key) {
                            SearchArtistsScreen(
                                vm = vm,
                                query = key.query,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onArtistClick = { artist -> push(ArtistDetailKey(artist.name, artist.id)) },
                                onNavigateQueue = { push(QueueKey) }
                            )
                        }
                        is CustomPlaylistKey -> NavEntry(key) {
                            CustomPlaylistScreen(
                                vm = vm,
                                playlist = key.playlist,
                                isDarkMode = isDarkModeNow,
                                onBack = { navigateBack() },
                                onAddTo = { song -> addToSheetSong = song },
                                onNavigateQueue = { push(QueueKey) },
                                onNavigateCacheSettings = { push(SettingsKey(openCache = true)) }
                            )
                        }
                        else -> error("Unknown nav key: $key")
                    }
                }
            )
            }
            // Launch refresh on a screen that has no pull gesture of its own (Home, Queue, ...).
            val libraryRefreshing by LibraryRefresh.refreshing.collectAsState()
            val screenHasLibraryPull = topKey is LikedKey || topKey is AlbumsKey ||
                topKey is LibraryKey || topKey is CustomPlaylistKey
            LibraryRefreshOverlay(
                visible = libraryRefreshing && !screenHasLibraryPull,
                isDarkMode = isDarkMode,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        // The player bar's top corners are rounded, so whatever sits behind them shows through the
        // cut-outs. That has to be the pages' own body colour (pure black in dark mode) — NOT the
        // root background above, which is a lighter gray on header screens so the status-bar strip
        // matches the header, and would show up as a gray wedge in each corner.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (isDarkMode) AmoledBlack else Color(0xFFF5F5F5))
        ) {
            if (useFullscreenPlayer) {
                // The real bar lives inside FullscreenPlayerSheet below (it is the sheet's
                // collapsed content); this just keeps the layout space it sits in.
                Spacer(Modifier.height(PlayerBarHeight))
            } else {
                PlayerBar(
                    vm = vm,
                    song = currentSong,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    isDarkMode = isDarkMode,
                    onToggle = vm::togglePlayPause,
                    onAddTo = { currentSong?.let { addToSheetSong = it } },
                    onTap = { showPlayerDialog = true }
                )
            }
        }
    }
    if (useFullscreenPlayer) {
        // Inside MonochromeExcept so popups opened from the player desaturate it like the rest.
        FullscreenPlayerSheet(
            vm = vm,
            isDarkMode = isDarkMode,
            collapseSignal = topKey,
            onAddTo = { song -> addToSheetSong = song },
            onNavigateQueue = { push(QueueKey) }
        )
    }
    }
    MorphOverlayHost(state = morphOverlay)
    }
    }
}
