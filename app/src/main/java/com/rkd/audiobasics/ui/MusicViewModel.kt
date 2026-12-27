package com.rkd.audiobasics.ui

import com.rkd.audiobasics.player.DownloadService
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.rkd.audiobasics.api.cipher.CipherDeobfuscator
import androidx.core.app.NotificationCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import android.os.Bundle
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.rkd.audiobasics.api.Innertube
import com.rkd.audiobasics.api.account.AccountManager
import com.rkd.audiobasics.api.account.AccountResult
import com.rkd.audiobasics.api.account.AccountSession
import com.rkd.audiobasics.api.account.AccountState
import com.rkd.audiobasics.api.account.CloudSnapshot
import com.rkd.audiobasics.api.account.CloudWriter
import com.rkd.audiobasics.api.account.LibraryCounts
import com.rkd.audiobasics.api.account.LibraryUpload
import com.rkd.audiobasics.api.account.PlaylistAccess
import com.rkd.audiobasics.api.account.PlaylistNameCodec
import com.rkd.audiobasics.cache.CacheManager
import com.rkd.audiobasics.cache.LoudnessStore
import com.rkd.audiobasics.lyrics.LyricsCache
import com.rkd.audiobasics.lyrics.LyricsRepository
import com.rkd.audiobasics.cache.CacheResult
import com.rkd.audiobasics.data.Album
import com.rkd.audiobasics.data.Song
import com.rkd.audiobasics.data.db.AppDatabase
import com.rkd.audiobasics.data.db.PlaylistEntity
import com.rkd.audiobasics.data.db.PlaylistSongEntity
import com.rkd.audiobasics.player.MusicService
import com.rkd.audiobasics.utils.AudiobasicsLinks
import com.rkd.audiobasics.utils.EasterEggUtils
import com.rkd.audiobasics.utils.MigrationMessageProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import org.json.JSONArray
import timber.log.Timber
import org.json.JSONObject
import java.util.UUID

@UnstableApi
class MusicViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("ytlite", Context.MODE_PRIVATE)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var progressJob: Job? = null
    private var syncJob: Job? = null
    private var cacheAllJob: Job? = null
    private var loudnessBackfillJob: Job? = null

    private val cacheSemaphore = Semaphore(3)
    private val autoCacheMutex = Mutex()
    private val _cachingSongIds = MutableStateFlow<Set<String>>(emptySet())
    /** Song IDs currently being actively downloaded, across every download source (like, retry, download-all, etc). */
    val cachingSongIds: StateFlow<Set<String>> = _cachingSongIds

    // ── Room DB ───────────────────────────────────────────────────────────────
    private val db = AppDatabase.getInstance(app)
    private val playlistDao = db.playlistDao()

    // ── Player state ──────────────────────────────────────────────────────────
    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition

    private val _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue

    private val _repeatMode = MutableStateFlow(prefs.getInt("repeat_mode", 0))
    val repeatMode: StateFlow<Int> = _repeatMode

    // ── Sleep timer ──────────────────────────────────────────────────────────
    // SLEEP_TIMER_OFF: no timer running.
    // SLEEP_TIMER_CUSTOM: counting down to a fixed wall-clock deadline (sleepTimerEndsAt).
    // SLEEP_TIMER_END_OF_SONG: pauses when the current song finishes; tracked by watching
    // currentPosition vs duration rather than a deadline, so scrubbing doesn't desync it.
    private val _sleepTimerMode = MutableStateFlow(SLEEP_TIMER_OFF)
    val sleepTimerMode: StateFlow<Int> = _sleepTimerMode

    private val _sleepTimerRemaining = MutableStateFlow(0L)
    val sleepTimerRemaining: StateFlow<Long> = _sleepTimerRemaining

    private var sleepTimerEndsAt: Long? = null
    private var sleepTimerPausedRemaining: Long? = null
    private var sleepTimerJob: Job? = null
    private var sleepTimerSongWatcherJob: Job? = null

    // Set by the player listener's onMediaItemTransition; lets the end-of-song sleep
    // timer watcher tell a natural auto-advance apart from a user-initiated skip/seek.
    private var lastTransitionReason: Int = -1

    // ── Search ────────────────────────────────────────────────────────────────
    private val _searchResults = MutableStateFlow<List<Song>>(emptyList())
    val searchResults: StateFlow<List<Song>> = _searchResults

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    // Recent searches: most-recent-first, capped at 5, persisted as a single delimited
    // string (record-separator char, extremely unlikely to appear in a real search query)
    // rather than pulling in a JSON dependency for such a small list.
    private val _searchHistory = MutableStateFlow(loadSearchHistory())
    val searchHistory: StateFlow<List<String>> = _searchHistory

    private fun loadSearchHistory(): List<String> {
        val raw = prefs.getString("search_history", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split(SEARCH_HISTORY_DELIMITER).filter { it.isNotBlank() }
    }

    private fun saveSearchHistory() {
        prefs.edit().putString("search_history", _searchHistory.value.joinToString(SEARCH_HISTORY_DELIMITER)).apply()
    }

    private fun addToSearchHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        val updated = listOf(trimmed) + _searchHistory.value.filterNot { it.equals(trimmed, ignoreCase = true) }
        _searchHistory.value = updated.take(5)
        saveSearchHistory()
    }

    fun removeFromSearchHistory(query: String) {
        _searchHistory.value = _searchHistory.value.filterNot { it == query }
        saveSearchHistory()
    }

    // ── Liked songs (SharedPrefs) ─────────────────────────────────────────────
    private val _likedSongs = MutableStateFlow<List<Song>>(loadLikedSongs())
    val likedSongs: StateFlow<List<Song>> = _likedSongs

    // ── Custom playlists (Room) ───────────────────────────────────────────────
    val customPlaylists: StateFlow<List<PlaylistEntity>> = playlistDao
        .observePlaylists()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // songs loaded for a specific custom playlist (set when user opens it)
    private val _openPlaylistSongs = MutableStateFlow<List<PlaylistSongEntity>>(emptyList())
    val openPlaylistSongs: StateFlow<List<PlaylistSongEntity>> = _openPlaylistSongs

    private val _openPlaylistId = MutableStateFlow<String?>(null)
    val openPlaylistId: StateFlow<String?> = _openPlaylistId

    // ── Cache / Storage ───────────────────────────────────────────────────────
    private val _cacheSize = MutableStateFlow("")
    val cacheSize: StateFlow<String> = _cacheSize

    // Error dialog for failed playback / downloads (see StreamErrorDialog.kt)
    private val _streamErrors = MutableStateFlow<StreamErrorState?>(null)
    val streamErrors: StateFlow<StreamErrorState?> = _streamErrors
    fun dismissStreamErrors() { _streamErrors.value = null }

    // Download failures are collected and shown together once the batch is done, so
    // "Download all" / saving an album produces one dialog, not one per song.
    private val pendingDownloadFailures = mutableListOf<StreamErrorEntry>()
    private var downloadFailureFlushJob: Job? = null

    private fun queueDownloadFailure(song: Song, result: CacheResult.Failed) {
        synchronized(pendingDownloadFailures) {
            pendingDownloadFailures.removeAll { it.songId == song.id }
            pendingDownloadFailures.add(
                StreamErrorEntry(song.id, song.title, song.artist, result.loginRequired, result.log)
            )
        }
        downloadFailureFlushJob?.cancel()
        downloadFailureFlushJob = viewModelScope.launch {
            // Wait until nothing is downloading any more (batch finished). The 1.5 s poll is far
            // longer than the gap between two queued songs, so it won't fire mid-batch.
            do { delay(1500) } while (_cachingSongIds.value.isNotEmpty() || _cacheProgress.value != null)
            val batch = synchronized(pendingDownloadFailures) {
                pendingDownloadFailures.toList().also { pendingDownloadFailures.clear() }
            }
            if (batch.isEmpty()) return@launch
            val existing = _streamErrors.value?.takeIf { it.isDownload }?.entries.orEmpty()
            _streamErrors.value = StreamErrorState(
                isDownload = true,
                entries = existing.filter { e -> batch.none { it.songId == e.songId } } + batch
            )
        }
    }

    private fun showPlaybackError(song: Song, error: PlaybackException) {
        val failure = Innertube.getLastFailure(song.id)
            ?.takeIf { System.currentTimeMillis() - it.at < 120_000L }
        val log = buildString {
            append(failure?.log ?: "videoId=${song.id} · Android ${android.os.Build.VERSION.SDK_INT}")
            append("\nPlayer: ").append(error.errorCodeName).append(": ").append(error.message ?: "no message")
            error.cause?.message?.let { append("\nCause: ").append(it.take(160)) }
        }
        _streamErrors.value = StreamErrorState(
            isDownload = false,
            entries = listOf(
                StreamErrorEntry(song.id, song.title, song.artist, failure?.loginRequired == true, log)
            )
        )
    }

    private val _showStorageLow = MutableStateFlow(false)
    val showStorageLow: StateFlow<Boolean> = _showStorageLow

    private val _cacheProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val cacheProgress: StateFlow<Pair<Int, Int>?> = _cacheProgress

    // Any download, single or batch, keeps DownloadService running.
    init {
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(_cachingSongIds, _cacheProgress) { ids, batch ->
                if (ids.isEmpty() && batch == null) null else DownloadService.Status(batch)
            }.collect { DownloadService.update(getApplication<Application>(), it) }
        }
        // The file is the truth: a liked song that is on disk is marked downloaded.
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(_likedSongs, _cachingSongIds) { songs, busy ->
                songs.filter { (!it.isCached || it.cacheFailed) && it.id !in busy }
            }.collect { stale ->
                val found = withContext(Dispatchers.IO) {
                    stale.filter { CacheManager.isCached(getApplication(), it.id) }.map { it.id }.toSet()
                }
                if (found.isNotEmpty()) {
                    _likedSongs.value = _likedSongs.value.map {
                        if (it.id in found) it.copy(isCached = true, cacheFailed = false) else it
                    }
                    saveLikedSongs()
                }
            }
        }
    }

    // ── Saved albums ──────────────────────────────────────────────────────────
    private val _savedAlbums = MutableStateFlow<List<Album>>(loadSavedAlbums())
    val savedAlbums: StateFlow<List<Album>> = _savedAlbums

    // Persisted tracklists for saved albums (songId list + metadata per album), so a saved
    // album can be opened and browsed fully offline without needing a live Innertube call.
    // Keyed by albumId.
    private val _savedAlbumSongs = MutableStateFlow<Map<String, List<Song>>>(loadSavedAlbumSongs())
    val savedAlbumSongs: StateFlow<Map<String, List<Song>>> = _savedAlbumSongs

    // Persistent (SharedPrefs-backed) cache of album metadata resolved via a live lookup —
    // populated automatically as songs are played or cached for offline use, so Song Info
    // (and offline playback) can show the album without a network call. Keyed by albumId.
    private val _resolvedAlbumCache = MutableStateFlow<Map<String, Album>>(loadResolvedAlbumCache())
    val resolvedAlbumCache: StateFlow<Map<String, Album>> = _resolvedAlbumCache

    fun cacheResolvedAlbum(album: Album) {
        if (album.id.isBlank() || album.title.isBlank()) return
        if (_resolvedAlbumCache.value[album.id]?.title == album.title) return // no-op, avoid redundant writes
        _resolvedAlbumCache.value = _resolvedAlbumCache.value + (album.id to album)
        saveResolvedAlbumCache()
    }

    // Resolves an album's metadata in the background if not already known, and persists it.
    // Safe to call repeatedly — no-ops instantly if already resolved or already in flight.
    private val resolvingAlbumIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private fun resolveAlbumInBackground(albumId: String, fallbackArtist: String = "") {
        if (albumId.isBlank()) return
        if (_resolvedAlbumCache.value.containsKey(albumId)) return
        if (_savedAlbums.value.any { it.id == albumId }) return
        if (!resolvingAlbumIds.add(albumId)) return // already resolving
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (meta, _) = Innertube.getAlbumSongs(albumId, fallbackArtist, caller = "autoResolve")
                if (meta != null && meta.title.isNotBlank()) {
                    cacheResolvedAlbum(meta.copy(id = albumId))
                }
            } catch (e: Exception) {
                Log.e("YTLite", "Background album resolve failed for $albumId: ${e.message}")
            } finally {
                resolvingAlbumIds.remove(albumId)
            }
        }
    }

    fun normalizeAlbumTitle(title: String): String =
        title.lowercase().replace(Regex("[^a-z0-9]"), "")

    // ── Settings ──────────────────────────────────────────────────────────────
    // Theme: stored preference is one of THEME_SYSTEM / THEME_LIGHT / THEME_DARK.
    // isDarkMode stays the resolved boolean every screen already reads — screens never
    // need to know about "system" mode, they just get the effective light/dark value.
    private fun systemIsDarkMode(): Boolean {
        val uiMode = getApplication<Application>().resources.configuration.uiMode
        return (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private val _themeMode = MutableStateFlow(prefs.getString("theme_mode", THEME_SYSTEM) ?: THEME_SYSTEM)
    val themeMode: StateFlow<String> = _themeMode

    private val _isDarkMode = MutableStateFlow(resolveDarkMode(_themeMode.value))
    val isDarkMode: StateFlow<Boolean> = _isDarkMode

    private fun resolveDarkMode(mode: String): Boolean = when (mode) {
        THEME_LIGHT -> false
        THEME_DARK -> true
        else -> systemIsDarkMode() // THEME_SYSTEM or any unrecognized value
    }

    fun setThemeMode(mode: String) {
        if (mode != THEME_SYSTEM && mode != THEME_LIGHT && mode != THEME_DARK) return
        _themeMode.value = mode
        prefs.edit().putString("theme_mode", mode).apply()
        _isDarkMode.value = resolveDarkMode(mode)
    }

    // Only relevant while themeMode == THEME_SYSTEM: re-resolves isDarkMode whenever the
    // system's night-mode setting changes (e.g. scheduled dark mode, quick-settings toggle,
    // battery saver auto dark mode) without requiring the app/ViewModel to restart.
    private val systemThemeCallback = object : android.content.ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
            if (_themeMode.value == THEME_SYSTEM) {
                val nowDark = (newConfig.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                if (_isDarkMode.value != nowDark) {
                    _isDarkMode.value = nowDark
                }
            }
        }
        override fun onLowMemory() {}
        override fun onTrimMemory(level: Int) {}
    }

    init {
        getApplication<Application>().registerComponentCallbacks(systemThemeCallback)
    }

    private val _hapticsEnabled = MutableStateFlow(prefs.getBoolean("haptics_enabled", true))
    val hapticsEnabled: StateFlow<Boolean> = _hapticsEnabled

    private val _logsEnabled = MutableStateFlow(prefs.getBoolean("logs_enabled", false))
    val logsEnabled: StateFlow<Boolean> = _logsEnabled

    // Feb 22 anniversary easter egg (v1.0's launch date). Reads the date every time it is used, so it
    // stays correct however long the process lives (see EasterEggUtils). Consumers force the classic
    // player face for the day on top of this, without touching the persisted newPlayerDesign
    // preference below.
    val isAnniversaryDay: Boolean
        get() = EasterEggUtils.isAnniversaryDay()

    // Fresh install vs. update, decided once on the first launch of a build that has this key and
    // then remembered. A first install has lastUpdateTime == firstInstallTime; anyone updating
    // from an earlier version does not. Only fresh installs default to the Full player; people
    // updating keep the design they already had (the onboarding popup preselects it).
    private val isFreshInstall: Boolean = run {
        if (!prefs.contains("fresh_install")) {
            val fresh = try {
                val pi = app.packageManager.getPackageInfo(app.packageName, 0)
                pi.lastUpdateTime - pi.firstInstallTime < 60_000L
            } catch (e: Exception) {
                false
            }
            prefs.edit().putBoolean("fresh_install", fresh).apply()
        }
        prefs.getBoolean("fresh_install", false)
    }

    // Player design: false = classic (existing) player face, true = the new art-first,
    // immersive-mode player face. Settings > Appearance > Player design.
    private val _newPlayerDesign = MutableStateFlow(prefs.getBoolean("new_player_design", true))
    val newPlayerDesign: StateFlow<Boolean> = _newPlayerDesign

    fun setNewPlayerDesign(enabled: Boolean) {
        _newPlayerDesign.value = enabled
        prefs.edit().putBoolean("new_player_design", enabled).apply()
    }

    // One-time popup asking which player design to use (PlayerOnboardingDialog). Shown to new
    // users and to everyone who updates to the build that introduced it; answering it stores
    // player_onboarding_done, so no later update ever shows it again.
    private val _showPlayerOnboarding = MutableStateFlow(
        !prefs.getBoolean("player_onboarding_done", false)
    )
    val showPlayerOnboarding: StateFlow<Boolean> = _showPlayerOnboarding

    /** 0 = OG, 1 = basics, 2 = Full — the same numbering as Settings > Appearance. */
    fun currentPlayerDesign(): Int =
        if (_fullscreenPlayer.value) 2 else if (_newPlayerDesign.value) 1 else 0

    fun completePlayerOnboarding(design: Int) {
        when (design) {
            0 -> { setFullscreenPlayer(false); setNewPlayerDesign(false) }
            1 -> { setFullscreenPlayer(false); setNewPlayerDesign(true) }
            else -> setFullscreenPlayer(true)
        }
        prefs.edit().putBoolean("player_onboarding_done", true).apply()
        _showPlayerOnboarding.value = false
    }

    // Immersive text (Settings > Appearance): text changes weight on taps and long presses (play
    // pulse, menu open, reorder). Off = rows keep a fixed weight, which avoids per-frame text
    // re-layout on low-end devices. See LocalImmersiveText.
    private val _immersiveText = MutableStateFlow(prefs.getBoolean("immersive_text", true))
    val immersiveText: StateFlow<Boolean> = _immersiveText

    fun setImmersiveText(enabled: Boolean) {
        _immersiveText.value = enabled
        prefs.edit().putBoolean("immersive_text", enabled).apply()
    }

    // Fullscreen player: the third option of Settings > Appearance > Player design. When on, the
    // player is a full-screen sheet that slides up from the player bar (FullscreenPlayer.kt)
    // instead of the card popup; newPlayerDesign above is left untouched so it still applies to
    // the card whenever this is off.
    // Default is Full for fresh installs; people updating from an earlier version keep their
    // old default (not Full) until they choose it themselves.
    private val _fullscreenPlayer = MutableStateFlow(
        prefs.getBoolean("fullscreen_player", isFreshInstall)
    )
    val fullscreenPlayer: StateFlow<Boolean> = _fullscreenPlayer

    fun setFullscreenPlayer(enabled: Boolean) {
        _fullscreenPlayer.value = enabled
        prefs.edit().putBoolean("fullscreen_player", enabled).apply()
    }

    // Auto-immerse (new player design only): while playback is running, the player face
    // automatically hides its controls 4s after entering/staying on the Player face; it does
    // not trigger while paused. See PlayerDialog's own LaunchedEffect for the timer itself —
    // this is just the persisted on/off switch, same pattern as newPlayerDesign above.
    private val _autoImmerseEnabled = MutableStateFlow(prefs.getBoolean("player_auto_immerse", true))
    val autoImmerseEnabled: StateFlow<Boolean> = _autoImmerseEnabled

    fun setAutoImmerseEnabled(enabled: Boolean) {
        _autoImmerseEnabled.value = enabled
        prefs.edit().putBoolean("player_auto_immerse", enabled).apply()
    }

    // ── Tempo / Pitch ────────────────────────────────────────────────────
    // Temporary dev-tools-only toggle (see MusicViewModel.toggleTempoPitchApplyToAll):
    // per-song is the default, global applies one speed/pitch to everything.
    private val _tempoPitchApplyToAll = MutableStateFlow(prefs.getBoolean("tempo_pitch_apply_all", false))
    val tempoPitchApplyToAll: StateFlow<Boolean> = _tempoPitchApplyToAll

    private val _globalSpeed = MutableStateFlow(prefs.getFloat("tempo_pitch_global_speed", 1.0f))
    private val _globalPitch = MutableStateFlow(prefs.getInt("tempo_pitch_global_pitch", 0))

    // songId -> (speed, pitchSemitones); only populated for songs the user has customized.
    private val _perSongTempoPitch = MutableStateFlow(loadPerSongTempoPitch())

    private val _currentSpeed = MutableStateFlow(1.0f)
    val currentSpeed: StateFlow<Float> = _currentSpeed

    private val _currentPitch = MutableStateFlow(0)
    val currentPitch: StateFlow<Int> = _currentPitch

    // ── Audiobasics Links ────────────────────────────────────────────────
    // Temporary dev-tools-only toggle: with this off (default), Share only ever offers the
    // Audiobasics Link. Turning it on adds a picker with a YouTube Link option too. Uses the
    // same pref key as AudiobasicsLinks.isYoutubeShareOptionEnabled(), which reads it directly
    // from SharedPreferences (rather than through this StateFlow) at each of the several share
    // call sites, to avoid threading this flow through all of them.
    private val _shareYoutubeLinkEnabled = MutableStateFlow(prefs.getBoolean("share_show_youtube_option", false))
    val shareYoutubeLinkEnabled: StateFlow<Boolean> = _shareYoutubeLinkEnabled

    fun toggleShareYoutubeLinkEnabled() {
        _shareYoutubeLinkEnabled.value = !_shareYoutubeLinkEnabled.value
        prefs.edit().putBoolean("share_show_youtube_option", _shareYoutubeLinkEnabled.value).apply()
    }

    // Loudness normalisation (General settings). MusicService watches this same preference and
    // re-applies the volume straight away, so the switch takes effect mid-song.
    private val _loudnessNormalization = MutableStateFlow(
        prefs.getBoolean(com.rkd.audiobasics.player.MusicService.LOUDNESS_PREF_KEY, true)
    )
    val loudnessNormalization: StateFlow<Boolean> = _loudnessNormalization

    fun toggleLoudnessNormalization() {
        _loudnessNormalization.value = !_loudnessNormalization.value
        prefs.edit()
            .putBoolean(com.rkd.audiobasics.player.MusicService.LOUDNESS_PREF_KEY, _loudnessNormalization.value)
            .apply()
    }

    // Stream-only mode (General settings): nothing is downloaded any more, songs just play
    // over the internet. Turning it on is a deliberate choice about the downloads already on
    // the device (see setStreamOnly); turning it off only affects songs added from then on.
    private val _streamOnly = MutableStateFlow(prefs.getBoolean("stream_only", false))
    val streamOnly: StateFlow<Boolean> = _streamOnly

    // A song whose files "Clear downloads" had to leave alone because it was playing; they go
    // as soon as something else is current.
    private var pendingClearSongId: String? = null

    /**
     * @param clearDownloads only meaningful when enabling: also delete the downloads that are
     * already on the device (the library itself — liked songs, playlists, albums — is untouched).
     * When false, existing downloads stay and keep working offline; only new ones stop.
     */
    fun setStreamOnly(enabled: Boolean, clearDownloads: Boolean = false) {
        _streamOnly.value = enabled
        prefs.edit().putBoolean("stream_only", enabled).apply()
        if (!enabled) return
        // Stop any "Download all" that is still running.
        cacheAllJob?.cancel()
        if (clearDownloads) clearAllDownloads()
    }

    private fun clearAllDownloads() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            delay(400) // let a cancelled "Download all" finish unwinding first
            val playingId = _currentSong.value?.id
            val keep = setOfNotNull(playingId)
            pendingClearSongId = playingId
            CacheManager.clearAllDownloads(app, keep)
            withContext(Dispatchers.Main) {
                _cacheProgress.value = null
                _likedSongs.value = _likedSongs.value.map {
                    if (it.id in keep) it else it.copy(isCached = false, cacheFailed = false)
                }
                saveLikedSongs()
                refreshCacheSize()
                _openPlaylistId.value?.let { pid ->
                    _openPlaylistSongs.value = withContext(Dispatchers.IO) { playlistDao.getPlaylistSongs(pid) }
                }
                Toast.makeText(app, "Downloads cleared", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Streaming audio quality: Auto (High on Wi-Fi, Basic on mobile data) / High / Basic (low).
    // Read directly from prefs by Innertube at stream-resolve time — no restart needed.
    private val _audioQuality = MutableStateFlow(
        prefs.getString(Innertube.AUDIO_QUALITY_PREF_KEY, Innertube.AUDIO_QUALITY_AUTO) ?: Innertube.AUDIO_QUALITY_AUTO
    )
    val audioQuality: StateFlow<String> = _audioQuality

    fun setAudioQuality(quality: String) {
        if (quality != Innertube.AUDIO_QUALITY_AUTO &&
            quality != Innertube.AUDIO_QUALITY_HIGH &&
            quality != Innertube.AUDIO_QUALITY_BASIC
        ) return
        _audioQuality.value = quality
        prefs.edit().putString(Innertube.AUDIO_QUALITY_PREF_KEY, quality).apply()
    }

    // Set when an incoming Audiobasics album link (see AudiobasicsLinks.parse) needs the UI to
    // navigate to that album; MainActivity observes this, pushes AlbumDetailKey, then calls
    // onAudiobasicsAlbumLinkNavigated() to clear it. AlbumScreen resolves the full tracklist
    // itself from just the id (see AlbumScreen's own getAlbumSongs call), so a minimally
    // populated Album (id only) is all that's needed here.
    private val _pendingAlbumLinkNavigation = MutableStateFlow<Album?>(null)
    val pendingAlbumLinkNavigation: StateFlow<Album?> = _pendingAlbumLinkNavigation

    fun onAudiobasicsAlbumLinkNavigated() {
        _pendingAlbumLinkNavigation.value = null
    }

    // Same idea for incoming artist links: (name, browseId), consumed by MainActivity.
    private val _pendingArtistLinkNavigation = MutableStateFlow<Pair<String, String>?>(null)
    val pendingArtistLinkNavigation: StateFlow<Pair<String, String>?> = _pendingArtistLinkNavigation

    fun handleAudiobasicsArtistLink(artistId: String, name: String) {
        _pendingArtistLinkNavigation.value = name to artistId
    }

    fun onAudiobasicsArtistLinkNavigated() {
        _pendingArtistLinkNavigation.value = null
    }

    // Enabling Audiobasics Link handling is mandatory — re-checked live (not gated behind a
    // one-time "dismissed" flag) so that if the user backs out of the Enable flow, or later
    // revokes it from system Settings, this comes back instead of staying silently disabled.
    private val _showAppLinksNudge = MutableStateFlow(false)
    val showAppLinksNudge: StateFlow<Boolean> = _showAppLinksNudge

    fun checkAppLinksNudge(context: android.content.Context) {
        _showAppLinksNudge.value = !AudiobasicsLinks.isDomainLinkHandlingEnabled(context)
    }

    // Only hides the dialog for the moment the user is sent off to system Settings to enable
    // it — not a permanent dismissal. The next checkAppLinksNudge() (every app resume) is
    // what actually determines whether it should be showing.
    fun dismissAppLinksNudge() {
        _showAppLinksNudge.value = false
    }

    /** Incoming Audiobasics song link — auto-plays immediately (unlike Smart Inputs' generic
     *  YouTube share flow, there's no disambiguation needed here: the id was already resolved
     *  by whoever shared it). Reuses the same raw-metadata + refreshSongMetadata approach as
     *  Smart Inputs so the played song gets proper catalog title/artist/thumbnail when
     *  available. */
    fun handleAudiobasicsSongLink(videoId: String) {
        // Same guarded "show something immediately" pattern as playByUrl() — pause whatever's
        // currently playing and flip to a loading placeholder synchronously, before any
        // suspending/network work starts, and guard the periodic controller sync from
        // stomping it back to the old (still technically "current") song in the meantime.
        isResolvingPlayByUrl = true
        controller?.pause()
        _isLoading.value = true
        _currentSong.value = Song(
            id = videoId, title = "Loading...", artist = "",
            thumbnail = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
        )

        viewModelScope.launch {
            try {
                val rawMetadata = Innertube.getVideoMetadata(videoId)
                val song = rawMetadata?.let { Innertube.refreshSongMetadata(it) } ?: rawMetadata ?: Song(
                    id = videoId, title = "YouTube video", artist = "",
                    thumbnail = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
                )
                play(song)
            } catch (e: Exception) {
                Log.e("YTLite", "Audiobasics song link resolve error: ${e.message}", e)
                Toast.makeText(getApplication(), "Couldn't open that link", Toast.LENGTH_SHORT).show()
                _isLoading.value = false
            } finally {
                isResolvingPlayByUrl = false
            }
        }
    }

    /** Incoming Audiobasics album link — just navigates to the album screen (no auto-play),
     *  which resolves the full tracklist itself from the id. */
    /** Incoming Audiobasics album link — just navigates to the album screen (no auto-play),
     *  which resolves the full tracklist itself from the id. [title]/[thumbnail] come from the
     *  link's own query params (see AudiobasicsLinks.albumLink) and are used as the initial
     *  placeholder so the header has something correct to show even for browse ids where
     *  Innertube's own title/thumbnail parsing comes back blank (see AlbumScreen's existing
     *  enrichedAlbum.title.ifBlank { album.title } fallback chain — this is exactly what it
     *  was already designed to fall back to). */
    fun handleAudiobasicsAlbumLink(albumId: String, title: String, thumbnail: String, year: String) {
        Timber.tag("AlbumLink").d("received albumId='$albumId' title='$title' year='$year'")
        _pendingAlbumLinkNavigation.value = Album(id = albumId, title = title, artist = "", thumbnail = thumbnail, year = year)
    }

    private val _isRefreshingCipherEngine = MutableStateFlow(false)
    val isRefreshingCipherEngine: StateFlow<Boolean> = _isRefreshingCipherEngine

    private val _navigateToUpdater = MutableStateFlow(false)
    val navigateToUpdater: StateFlow<Boolean> = _navigateToUpdater

    // The newer version to announce in the "Update available" popup, or null when no popup is wanted.
    // Set by MainActivity on a fresh open when the release check finds a different version.
    private val _updatePopupVersion = MutableStateFlow<String?>(null)
    val updatePopupVersion: StateFlow<String?> = _updatePopupVersion

    private val _updateAvailable = MutableStateFlow(false)
    val updateAvailable: StateFlow<Boolean> = _updateAvailable

    // True once the ab-configs fetch (MigrationMessageProvider.fetchRemoteMessages) has
    // resolved — success or failure — so HomeScreen knows it's safe to read
    // homeHeaderLine1()/homeHeaderLine2(), which fall back to their hardcoded defaults
    // automatically if the fetch failed. Fetched once per app open.
    private val _homeHeaderReady = MutableStateFlow(false)
    val homeHeaderReady: StateFlow<Boolean> = _homeHeaderReady

    // ── "Add to..." sheet ─────────────────────────────────────────────────────
    private val _addToSheetSong = MutableStateFlow<Song?>(null)
    val addToSheetSong: StateFlow<Song?> = _addToSheetSong

    private var fallbackRetryCount = 0

    // True from the moment "Play with Link" (or an incoming Audiobasics song link) is tapped
    // until the new MediaItem is actually handed to the controller. While true,
    // syncStateFromController() must not overwrite _currentSong/_isLoading from the
    // controller's still-stale (old song, paused) state — otherwise onEvents()'s periodic
    // sync stomps the placeholder/loading UI we just set, making the tap look like it did
    // nothing.
    private var isResolvingPlayByUrl = false

    // ─────────────────────────────────────────────────────────────────────────
    // Player listener
    // ─────────────────────────────────────────────────────────────────────────

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            _isPlaying.value = playing
            if (playing) {
                _isLoading.value = false
                startProgressTracking()
            } else {
                stopProgressTracking()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // The fallback retry swaps the current item (replaceMediaItem), which fires this with
            // PLAYLIST_CHANGED. Resetting the counter there made the retry count restart at 0
            // after every failure, so a song that can't play retried forever and the error
            // dialog was never reached. Real song changes reset it in the play paths and on
            // STATE_READY.
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) fallbackRetryCount = 0
            _isLoading.value = true
            _currentPosition.value = 0L
            _duration.value = 0L
            lastTransitionReason = reason
            val mediaId = mediaItem?.mediaId
            val songFromQueue = if (mediaId != null)
                _queue.value.firstOrNull { it.id == mediaId }
            else null
            _currentSong.value = songFromQueue ?: mediaItem?.toSong()
            syncTempoPitchForCurrentSong()
        }

        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_READY -> {
                    fallbackRetryCount = 0
                    _isLoading.value = false
                    _duration.value = controller?.duration?.takeIf { it > 0 } ?: 0L
                    _currentPosition.value =
                        controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
                }
                Player.STATE_ENDED -> {
                    _isPlaying.value = false
                    _isLoading.value = false
                    stopProgressTracking()
                }
                Player.STATE_BUFFERING -> _isLoading.value = true
                else -> {}
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Timber.e("Player error ❌ code=${error.errorCode} | ${error.message} | cause=${error.cause?.message} | rootCause=${error.cause?.cause?.message}")

            if (fallbackRetryCount < 1) {
                fallbackRetryCount++
                Timber.w("Fallback retry attempt #$fallbackRetryCount")
                _isLoading.value = true

                val currentSong = _currentSong.value
                val ctrl = controller
                if (currentSong != null && ctrl != null) {
                    val currentIndex = ctrl.currentMediaItemIndex
                    val currentPos = ctrl.currentPosition.coerceAtLeast(0L)
                    val fallbackUri = resolveUri(currentSong, forceFallback = true)
                    val newMediaItem = buildMediaItem(currentSong, fallbackUri)
                    ctrl.replaceMediaItem(currentIndex, newMediaItem)
                    ctrl.seekTo(currentIndex, currentPos)
                    ctrl.prepare()
                    ctrl.play()
                }
            } else {
                Timber.e("Fallback exhausted — giving up ❌")
                _isLoading.value = false
                _isPlaying.value = false
                _error.value = "Stream failed. Please try another song."
                _currentSong.value?.let { showPlaybackError(it, error) }
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val mapped = when (repeatMode) {
                Player.REPEAT_MODE_ALL -> 1
                Player.REPEAT_MODE_ONE -> 2
                else -> 0
            }
            if (_repeatMode.value != mapped) {
                _repeatMode.value = mapped
                prefs.edit().putInt("repeat_mode", mapped).apply()
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            syncStateFromController()
        }
    }

    init {
        val token = SessionToken(
            getApplication(),
            ComponentName(getApplication(), MusicService::class.java)
        )
        controllerFuture = MediaController.Builder(getApplication(), token).buildAsync()
        controllerFuture?.addListener(
            {
                try {
                    controller = controllerFuture?.get()
                    controller?.addListener(listener)
                    restoreStateFromController()
                    startPeriodicSync()
                } catch (e: Exception) {
                    Log.e("YTLite", "MediaController init failed", e)
                }
            },
            { it.run() }
        )
        refreshCacheSize()
        // Once per start: drop downloaded files nothing in the library points at any more.
        viewModelScope.launch(Dispatchers.IO) {
            delay(3_000)
            sweepOrphanedCacheNow()
        }
        // "Clear downloads" leaves the playing song's files; remove them once it's no longer current.
        viewModelScope.launch {
            _currentSong.collect { cur ->
                val pending = pendingClearSongId ?: return@collect
                if (cur?.id != pending) {
                    pendingClearSongId = null
                    withContext(Dispatchers.IO) { CacheManager.removeCachedSong(app, pending) }
                    updateLikedSongCacheStatus(pending, isCached = false, cacheFailed = false)
                    refreshCacheSize()
                }
            }
        }
        checkForUpdate()
        MigrationMessageProvider.loadCache(app)
        fetchHomeHeader()
        runLoudnessBackfillIfNeeded()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Player controls
    // ─────────────────────────────────────────────────────────────────────────

    fun syncState() { syncStateFromController() }

    private fun syncStateFromController() {
        if (isResolvingPlayByUrl) return
        val ctrl = controller ?: return
        val mediaId = ctrl.currentMediaItem?.mediaId
        if (mediaId != null) {
            val songFromQueue = _queue.value.firstOrNull { it.id == mediaId }
            if (songFromQueue != null && _currentSong.value?.id != mediaId) {
                _currentSong.value = songFromQueue
            } else if (songFromQueue == null) {
                val song = ctrl.currentMediaItem?.toSong()
                if (song != null && _currentSong.value?.id != song.id) {
                    _currentSong.value = song
                }
            }
        }
        val playing = ctrl.isPlaying
        val buffering = ctrl.playbackState == Player.STATE_BUFFERING
        if (_isPlaying.value != playing) _isPlaying.value = playing
        if (_isLoading.value != buffering) _isLoading.value = buffering
        // A restored (not yet prepared) player doesn't know its duration; use the song's own.
        val dur = ctrl.duration.takeIf { it > 0 }
            ?: _currentSong.value?.duration?.takeIf { it > 0 && ctrl.playbackState == Player.STATE_IDLE }
            ?: 0L
        if (_duration.value != dur) _duration.value = dur
        _currentPosition.value = ctrl.currentPosition.coerceAtLeast(0L)
        val mappedRepeat = when (ctrl.repeatMode) {
            Player.REPEAT_MODE_ALL -> 1
            Player.REPEAT_MODE_ONE -> 2
            else -> 0
        }
        if (_repeatMode.value != mappedRepeat) {
            _repeatMode.value = mappedRepeat
            prefs.edit().putInt("repeat_mode", mappedRepeat).apply()
        }
        if (playing) startProgressTracking() else stopProgressTracking()
    }

    private fun restoreStateFromController() {
        val ctrl = controller ?: return
        val savedRepeat = prefs.getInt("repeat_mode", 0)
        ctrl.repeatMode = when (savedRepeat) {
            1 -> Player.REPEAT_MODE_ALL
            2 -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _repeatMode.value = savedRepeat
        if (ctrl.mediaItemCount == 0) return
        val restoredQueue = (0 until ctrl.mediaItemCount).mapNotNull { i ->
            ctrl.getMediaItemAt(i).toSong()
        }
        if (restoredQueue.isNotEmpty()) _queue.value = restoredQueue
        syncStateFromController()
        syncTempoPitchForCurrentSong()
    }

    private fun startPeriodicSync() {
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            while (true) {
                delay(2000)
                syncStateFromController()
            }
        }
    }

    private fun MediaItem.toSong(): Song? {
        val meta = mediaMetadata
        val id = mediaId.takeIf { it.isNotBlank() } ?: return null
        val title = meta.title?.toString() ?: return null
        val artist = meta.artist?.toString() ?: ""
        val thumbnail = meta.artworkUri?.toString() ?: ""
        val duration = meta.durationMs?.takeIf { it > 0 } ?: 0L
        val extras = meta.extras
        val albumId = extras?.getString(SongExtraKeys.ALBUM_ID) ?: ""
        val albumTitle = extras?.getString(SongExtraKeys.ALBUM_TITLE) ?: ""
        val year = extras?.getString(SongExtraKeys.YEAR) ?: ""
        val isExplicit = extras?.getBoolean(SongExtraKeys.IS_EXPLICIT) ?: false
        val artistNames = extras?.getStringArrayList(SongExtraKeys.ARTIST_NAMES) ?: arrayListOf()
        val artistIds = extras?.getStringArrayList(SongExtraKeys.ARTIST_IDS)
            ?.map { it.ifEmpty { null } } ?: emptyList()
        return Song(
            id = id,
            title = title,
            artist = artist,
            thumbnail = thumbnail,
            duration = duration,
            albumId = albumId,
            albumTitle = albumTitle,
            year = year,
            isExplicit = isExplicit,
            artistNames = artistNames,
            artistIds = artistIds
        )
    }

    private fun startProgressTracking() {
        if (progressJob?.isActive == true) return
        progressJob = viewModelScope.launch {
            while (true) {
                controller?.let { ctrl ->
                    if (ctrl.isPlaying) {
                        _currentPosition.value = ctrl.currentPosition.coerceAtLeast(0L)
                        val dur = ctrl.duration.takeIf { it > 0 } ?: 0L
                        if (_duration.value != dur) _duration.value = dur
                    }
                }
                delay(500)
            }
        }
    }

    private fun stopProgressTracking() {
        progressJob?.cancel()
        progressJob = null
    }

    fun seekTo(position: Long) {
        controller?.seekTo(position)
        _currentPosition.value = position
    }

    fun search(query: String) {
        if (query.isBlank()) return
        addToSearchHistory(query)
        viewModelScope.launch {
            _isSearching.value = true
            try {
                _searchResults.value = Innertube.search(query)
            } catch (e: Exception) {
                Log.e("YTLite", "Search error: ${e.message}", e)
            } finally {
                _isSearching.value = false
            }
        }
    }

    fun clearSearch() {
        _searchResults.value = emptyList()
        _isSearching.value = false
        _searchQuery.value = ""
    }

    fun clearSearchResultsOnly() {
        _searchResults.value = emptyList()
        _isSearching.value = false
    }

    // ── Smart Inputs ─────────────────────────────────────────────────────
    // Triggered only via the Android share intent (see MainActivity) — not by pasting a
    // link inside the app. Resolves the shared link's raw video metadata for display, then
    // searches the in-app catalog by that video's title only (never oEmbed/description) to
    // surface up to 3 cleaner library matches alongside it.
    private val _smartInputsVisible = MutableStateFlow(false)
    val smartInputsVisible: StateFlow<Boolean> = _smartInputsVisible

    private val _smartInputsLoading = MutableStateFlow(false)
    val smartInputsLoading: StateFlow<Boolean> = _smartInputsLoading

    private val _smartInputsLinkSong = MutableStateFlow<Song?>(null)
    val smartInputsLinkSong: StateFlow<Song?> = _smartInputsLinkSong

    private val _smartInputsMatches = MutableStateFlow<List<Song>>(emptyList())
    val smartInputsMatches: StateFlow<List<Song>> = _smartInputsMatches

    private var smartInputsOriginalUrl: String? = null

    fun handleSharedYoutubeLink(sharedText: String) {
        val videoId = extractVideoId(sharedText)
        if (videoId == null) {
            // An album share (YouTube / YouTube Music → Share → Audiobasics) carries no video id
            // at all — just an album playlist id — so it opens the album directly instead.
            extractSharedAlbumRef(sharedText)?.let { openSharedAlbumLink(it); return }
            Toast.makeText(getApplication(), "Not a YouTube link", Toast.LENGTH_SHORT).show()
            return
        }
        smartInputsOriginalUrl = sharedText
        _smartInputsVisible.value = true
        _smartInputsLoading.value = true
        _smartInputsLinkSong.value = null
        _smartInputsMatches.value = emptyList()

        viewModelScope.launch {
            try {
                val rawMetadata = Innertube.getVideoMetadata(videoId)
                // Try to resolve this to a proper catalog song (better title/artist/thumbnail)
                // in case what was shared is actually a real song, not just a video — falls
                // back to the raw video metadata untouched (hqdefault thumbnail included) if
                // no confident catalog match is found, e.g. a fanmade upload or a remix that
                // isn't in the catalog.
                val displaySong = rawMetadata?.let { Innertube.refreshSongMetadata(it) }
                _smartInputsLinkSong.value = displaySong ?: Song(
                    id = videoId, title = "YouTube video", artist = "",
                    thumbnail = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
                )
                // Search seed is the video's own (raw) title only, by design — no oEmbed/
                // description parsing, and unaffected by whether refreshSongMetadata above
                // found a cleaner title. If we couldn't resolve a title at all, there's
                // nothing to seed a search with, so the match list is just left empty.
                val seedTitle = rawMetadata?.let { "${it.title} ${it.artist}".trim() }
                _smartInputsMatches.value = if (seedTitle.isNullOrBlank()) emptyList()
                    else Innertube.search(seedTitle).filter { it.id != videoId }.take(3)
            } catch (e: Exception) {
                Log.e("YTLite", "Smart Inputs resolve error: ${e.message}", e)
                _smartInputsLinkSong.value = Song(
                    id = videoId, title = "YouTube video", artist = "",
                    thumbnail = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
                )
            } finally {
                _smartInputsLoading.value = false
            }
        }
    }

    /** Plays the same video the link pointed to (not one of the cleaned-up matches below it) —
     *  but using the already-resolved [_smartInputsLinkSong] (which may carry refreshed catalog
     *  metadata/thumbnail) rather than re-resolving from scratch, which previously threw away
     *  that refinement and fell back to the raw video's own metadata/thumbnail on tap. */
    fun playSmartInputsLinkSong() {
        val song = _smartInputsLinkSong.value ?: return
        dismissSmartInputs()
        play(song)
    }

    fun dismissSmartInputs() {
        _smartInputsVisible.value = false
        _smartInputsLoading.value = false
        _smartInputsLinkSong.value = null
        _smartInputsMatches.value = emptyList()
        smartInputsOriginalUrl = null
    }

    /** Persist resolved playback metadata to any custom-playlist copies of this song.
     * A link can be added while its temporary "Loading..." Song is on screen; when metadata
     * resolves, repair those rows without changing playlist membership or ordering. */
    private suspend fun persistResolvedPlaylistMetadata(song: Song) {
        if (song.title.isBlank() || song.title.equals("Loading...", ignoreCase = true)) return
        try {
            withContext(Dispatchers.IO) {
                playlistDao.updateSongMetadata(
                    songId = song.id,
                    title = song.title,
                    artist = song.artist,
                    thumbnail = song.thumbnail,
                    isExplicit = song.isExplicit,
                    albumId = song.albumId,
                    duration = song.duration,
                    artistNames = Song.encodeArtistNames(song.artistNames),
                    artistIds = Song.encodeArtistIds(song.artistIds)
                )
            }
            _openPlaylistId.value?.let { playlistId ->
                _openPlaylistSongs.value = withContext(Dispatchers.IO) {
                    playlistDao.getPlaylistSongs(playlistId)
                }
            }
        } catch (e: Exception) {
            // Metadata repair must never prevent the resolved track from playing.
            Log.e("YTLite", "Failed to update playlist metadata for ${song.id}: ${e.message}", e)
        }
    }

    /** Persist a duration resolved from the canonical video metadata without touching other fields. */
    fun persistResolvedSongDuration(songId: String, durationMs: Long) {
        if (songId.isBlank() || durationMs <= 0L) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                playlistDao.updateSongDuration(songId, durationMs)
                val playlistId = _openPlaylistId.value
                if (playlistId != null) {
                    val refreshed = playlistDao.getPlaylistSongs(playlistId)
                    withContext(Dispatchers.Main) { _openPlaylistSongs.value = refreshed }
                }
            } catch (e: Exception) {
                Log.e("YTLite", "Failed to persist duration for $songId: ${e.message}", e)
            }
        }
    }

    fun play(song: Song) {
        viewModelScope.launch {
            fallbackRetryCount = 0
            // Keep metadata repair off the critical path so starting playback isn't delayed.
            viewModelScope.launch { persistResolvedPlaylistMetadata(song) }
            _currentSong.value = song
            _isLoading.value = true
            _error.value = null
            _queue.value = listOf(song)
            _currentPosition.value = 0L
            _duration.value = 0L
            if (song.albumId.isNotBlank()) resolveAlbumInBackground(song.albumId, song.artist)
            try {
                controller?.run {
                    setMediaItem(buildMediaItem(song, resolveUri(song)))
                    prepare()
                    play()
                } ?: Toast.makeText(getApplication(), "Player not ready", Toast.LENGTH_SHORT).show()
                fetchAndQueueSimilar(song)
            } catch (e: Exception) {
                handlePlaybackError(e)
            }
        }
    }

    // The playing song plus this many related ones: 1 + 29 = a 30-song queue.
    private val RELATED_QUEUE_SIZE = 29

    private suspend fun fetchAndQueueSimilar(song: Song) {
        try {
            val similar = Innertube.getRelatedSongs(getApplication(), song.id, RELATED_QUEUE_SIZE)
            if (similar.isNotEmpty()) {
                val newQueue = listOf(song) + similar
                _queue.value = newQueue
                val ctrl = controller ?: return
                similar.forEach { s -> ctrl.addMediaItem(buildMediaItem(s, resolveUri(s))) }
                Log.d("YTLite", "Queued ${similar.size} related songs")
            }
        } catch (e: Exception) {
            Log.e("YTLite", "Failed to fetch similar: ${e.message}")
        }
    }

    fun playWithQueue(song: Song, queue: List<Song>) {
        viewModelScope.launch {
            fallbackRetryCount = 0
            _currentSong.value = song
            _isLoading.value = true
            _error.value = null
            _queue.value = queue
            _currentPosition.value = 0L
            _duration.value = 0L
            if (song.albumId.isNotBlank()) resolveAlbumInBackground(song.albumId, song.artist)
            try {
                val songIndex = queue.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
                val mediaItems = queue.map { s -> buildMediaItem(s, resolveUri(s)) }
                controller?.run {
                    setMediaItems(mediaItems, songIndex, 0L)
                    prepare()
                    play()
                } ?: Toast.makeText(getApplication(), "Player not ready", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                handlePlaybackError(e)
            }
        }
    }

    fun playByUrl(url: String) {
        val videoId = extractVideoId(url)
        if (videoId == null) {
            Toast.makeText(getApplication(), "Invalid YouTube URL", Toast.LENGTH_SHORT).show()
            return
        }

        // Stop whatever's currently playing and flip to a loading state immediately,
        // synchronously, before any suspending/network work starts. Previously the old
        // song kept audibly playing while its title stayed on screen during resolution,
        // which looked like the tap silently did nothing.
        fallbackRetryCount = 0
        isResolvingPlayByUrl = true
        controller?.pause()
        _isLoading.value = true
        val placeholder = Song(
            id = videoId, title = "Loading...", artist = "",
            // hqdefault always exists; maxresdefault 404s for many videos, which was
            // causing cover art to intermittently stay blank on Play with Link.
            thumbnail = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
        )
        _currentSong.value = placeholder
        _queue.value = listOf(placeholder)

        viewModelScope.launch {
            try {
                val rawMetadata = Innertube.getVideoMetadata(videoId)
                val metadata = rawMetadata?.let { Innertube.refreshSongMetadata(it) }
                val streamUrl = Innertube.getStreamUrl(getApplication(), videoId)?.first
                if (streamUrl == null) {
                    Toast.makeText(getApplication(), "Could not load song", Toast.LENGTH_LONG).show()
                    _isLoading.value = false
                    return@launch
                }
                val song = metadata ?: placeholder.copy(title = "YouTube Song")
                viewModelScope.launch { persistResolvedPlaylistMetadata(song) }
                _currentSong.value = song
                _queue.value = listOf(song)
                controller?.run {
                    setMediaItem(buildMediaItem(song, streamUrl))
                    prepare()
                    play()
                }
            } catch (e: Exception) {
                handlePlaybackError(e)
            } finally {
                isResolvingPlayByUrl = false
            }
        }
    }

    private fun extractSharedAlbumRef(text: String): String? {
        Regex("list=(OLAK5uy_[A-Za-z0-9_-]+)").find(text)?.let { return it.groupValues[1] }
        Regex("browse/(MPREb_[A-Za-z0-9_-]+)").find(text)?.let { return it.groupValues[1] }
        return null
    }

    private fun openSharedAlbumLink(ref: String) {
        Toast.makeText(getApplication(), "Opening album…", Toast.LENGTH_SHORT).show()
        viewModelScope.launch {
            val id = Innertube.resolveAlbumBrowseId(ref)
            // Same hand-off as an Audiobasics album link: AlbumScreen fills in the blank
            // title / artist / cover itself once its own load finishes.
            _pendingAlbumLinkNavigation.value = Album(id = id, title = "", artist = "", thumbnail = "")
        }
    }

    private fun extractVideoId(url: String): String? {
        listOf(
            Regex("v=([a-zA-Z0-9_-]{11})"),
            Regex("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Regex("embed/([a-zA-Z0-9_-]{11})")
        ).forEach { it.find(url)?.let { m -> return m.groupValues[1] } }
        return null
    }

    private var refreshingId: String? = null

    /**
     * "Refresh playback": switches to a fresh stream at once and, for a downloaded song,
     * replaces the file. If that fails, playback returns to the old file.
     */
    fun refreshPlayback(song: Song) {
        val app = getApplication<Application>()
        fun toast(text: String) = Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
        if (refreshingId != null) return
        val online = try {
            app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null
        } catch (e: SecurityException) {
            true
        }
        // Offline: leave the old copy playing rather than cutting it off.
        if (!online) return toast("Couldn't refresh")

        fun reload(uri: String) {
            val ctrl = controller ?: return
            if (ctrl.currentMediaItem?.mediaId != song.id) return
            val index = ctrl.currentMediaItemIndex
            val position = ctrl.currentPosition.coerceAtLeast(0L)
            ctrl.replaceMediaItem(index, buildMediaItem(song, uri))
            ctrl.seekTo(index, position)
            ctrl.prepare()
        }

        refreshingId = song.id
        val replaceFile = !_streamOnly.value && CacheManager.isCached(app, song.id)
        reload("https://www.youtube.com/watch?v=${song.id}&fallback=true")
        viewModelScope.launch {
            var ok = false
            try {
                ok = if (replaceFile) {
                    _cachingSongIds.update { it + song.id }
                    try {
                        CacheManager.cacheSong(app, song, force = true) is CacheResult.Success
                    } finally {
                        _cachingSongIds.update { it - song.id }
                    }
                } else {
                    // Nothing to save: succeeded once the new stream is ready to play.
                    var waited = 0
                    while (waited < 15_000 && controller?.playbackState != Player.STATE_READY) {
                        delay(250)
                        waited += 250
                    }
                    controller?.playbackState == Player.STATE_READY
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Refresh playback failed")
            } finally {
                refreshingId = null
            }
            // New file on success, the untouched old one on failure.
            if (replaceFile) {
                reload(resolveUri(song))
                refreshCacheSize()
            }
            toast(if (ok) "Refresh successful" else "Couldn't refresh")
        }
    }

    private fun resolveUri(song: Song, forceFallback: Boolean = false): String {
        val cached = CacheManager.getCachedFilePath(getApplication(), song.id)
        return if (cached != null) "file://$cached"
        else "https://www.youtube.com/watch?v=${song.id}${if (forceFallback) "&fallback=true" else ""}"
    }

    private fun resolveArtworkUri(song: Song): Uri {
        val cached = CacheManager.getCachedThumbPath(getApplication(), song.id)
        return if (cached != null) Uri.parse("file://$cached") else Uri.parse(song.thumbnail)
    }

    // Bundle keys for round-tripping Song fields that MediaMetadata has no built-in slot
    // for. Without this, anything read back via MediaItem.toSong() (queue restore after
    // a service reconnect, the currentMediaItem fallback, etc.) silently loses albumId/
    // albumTitle/year/artistNames/artistIds — which is exactly what broke "open artist by
    // ID" in 2.4.1: artistIdFor() had nothing to look up once the round trip dropped it.
    private object SongExtraKeys {
        const val ALBUM_ID = "albumId"
        const val ALBUM_TITLE = "albumTitle"
        const val YEAR = "year"
        const val IS_EXPLICIT = "isExplicit"
        const val ARTIST_NAMES = "artistNames"
        // Bundle string-array-lists can't hold nulls; "" stands in for a null id at the
        // matching artistNames index and is mapped back to null on the way out.
        const val ARTIST_IDS = "artistIds"
    }

    private fun buildMediaItem(song: Song, uri: String): MediaItem {
        val extras = Bundle().apply {
            putString(SongExtraKeys.ALBUM_ID, song.albumId)
            putString(SongExtraKeys.ALBUM_TITLE, song.albumTitle)
            putString(SongExtraKeys.YEAR, song.year)
            putBoolean(SongExtraKeys.IS_EXPLICIT, song.isExplicit)
            // Android System UI reads this standard Media3 session extra to show the
            // explicit-content badge in media controls. The value is a long, not a boolean.
            if (song.isExplicit) putLong("android.media.IS_EXPLICIT", 1L)
            putStringArrayList(SongExtraKeys.ARTIST_NAMES, ArrayList(song.artistNames))
            putStringArrayList(
                SongExtraKeys.ARTIST_IDS,
                ArrayList(song.artistIds.map { it ?: "" })
            )
        }
        return MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setArtworkUri(resolveArtworkUri(song))
                    .apply { if (song.duration > 0) setDurationMs(song.duration) }
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    private fun handlePlaybackError(e: Exception) {
        val msg = e.message ?: "Unknown error"
        _error.value = msg
        _isLoading.value = false
        Log.e("YTLite", "Playback error: $msg", e)
        Toast.makeText(getApplication(), "Error: $msg", Toast.LENGTH_LONG).show()
    }

    fun addToQueue(song: Song) {
        val newQueue = _queue.value.toMutableList()
        if (newQueue.none { it.id == song.id }) {
            newQueue.add(song)
            _queue.value = newQueue
            controller?.addMediaItem(buildMediaItem(song, resolveUri(song)))
            Toast.makeText(getApplication(), "Added to queue", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(getApplication(), "Already in queue", Toast.LENGTH_SHORT).show()
        }
    }

    fun playNext(song: Song) {
        val currentIndex = controller?.currentMediaItemIndex ?: 0
        val insertIndex = currentIndex + 1
        val newQueue = _queue.value.toMutableList()
        newQueue.removeAll { it.id == song.id }
        newQueue.add(insertIndex.coerceAtMost(newQueue.size), song)
        _queue.value = newQueue
        controller?.addMediaItem(insertIndex, buildMediaItem(song, resolveUri(song)))
        Toast.makeText(getApplication(), "Playing next", Toast.LENGTH_SHORT).show()
    }

    fun removeFromQueue(song: Song) {
        val index = _queue.value.indexOfFirst { it.id == song.id }
        if (index >= 0) {
            val newQueue = _queue.value.toMutableList()
            newQueue.removeAt(index)
            _queue.value = newQueue
            controller?.removeMediaItem(index)
        }
    }

    fun reorderQueue(fromIndex: Int, toIndex: Int) {
        val newQueue = _queue.value.toMutableList()
        if (fromIndex < 0 || toIndex < 0 ||
            fromIndex >= newQueue.size || toIndex >= newQueue.size) return
        val song = newQueue.removeAt(fromIndex)
        newQueue.add(toIndex, song)
        _queue.value = newQueue
        controller?.moveMediaItem(fromIndex, toIndex)
    }

    /**
     * Shuffles the whole queue with the playing song moved to the top. The playing item is never
     * removed or replaced, so playback carries on without a restart. Returns the new order, or
     * null if there was nothing to shuffle.
     */
    fun shuffleQueue(): List<Song>? {
        if (isResolvingPlayByUrl) return null
        val ctrl = controller ?: return null
        val songs = _queue.value
        if (songs.size < 2) return null
        val currentId = ctrl.currentMediaItem?.mediaId ?: return null
        val current = songs.firstOrNull { it.id == currentId } ?: return null

        val rest = songs.filter { it.id != currentId }.shuffled()
        val restItems = rest.map { buildMediaItem(it, resolveUri(it)) }
        val currentIndex = ctrl.currentMediaItemIndex
        if (currentIndex > 0) ctrl.moveMediaItem(currentIndex, 0)
        ctrl.replaceMediaItems(1, ctrl.mediaItemCount, restItems)

        val shuffled = listOf(current) + rest
        _queue.value = shuffled
        return shuffled
    }

    // Only "repeat list" wraps around the queue. With repeat off or repeat one, the first and
    // last songs are real ends, so say so instead of silently doing nothing (or looping).
    fun skipToNext() {
        val ctrl = controller ?: return
        val atEnd = ctrl.mediaItemCount > 0 && ctrl.currentMediaItemIndex >= ctrl.mediaItemCount - 1
        if (atEnd && ctrl.repeatMode != Player.REPEAT_MODE_ALL) {
            Toast.makeText(getApplication(), "End of the queue", Toast.LENGTH_SHORT).show()
            return
        }
        _isLoading.value = true
        ctrl.seekToNextMediaItem()
    }

    fun skipToPrevious() {
        val ctrl = controller ?: return
        val atStart = ctrl.mediaItemCount > 0 && ctrl.currentMediaItemIndex <= 0
        if (atStart && ctrl.repeatMode != Player.REPEAT_MODE_ALL) {
            Toast.makeText(getApplication(), "First song of the queue", Toast.LENGTH_SHORT).show()
            return
        }
        _isLoading.value = true
        ctrl.seekToPreviousMediaItem()
    }
    fun togglePlayPause() { controller?.run { if (isPlaying) pause() else play() } }

    fun toggleRepeatMode() {
        val next = (_repeatMode.value + 1) % 3
        _repeatMode.value = next
        prefs.edit().putInt("repeat_mode", next).apply()
        controller?.repeatMode = when (next) {
            1 -> Player.REPEAT_MODE_ALL
            2 -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Sleep timer
    // ─────────────────────────────────────────────────────────────────────────

    fun startCustomSleepTimer(minutes: Long) {
        cancelSleepTimer()
        _sleepTimerMode.value = SLEEP_TIMER_CUSTOM
        sleepTimerEndsAt = System.currentTimeMillis() + minutes * 60_000L
        runCustomSleepTimerLoop()
    }

    fun startEndOfSongSleepTimer() {
        cancelSleepTimer()
        _sleepTimerMode.value = SLEEP_TIMER_END_OF_SONG
        _sleepTimerRemaining.value = (_duration.value - _currentPosition.value).coerceAtLeast(0L)
        runEndOfSongSleepTimerWatcher()
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerSongWatcherJob?.cancel()
        sleepTimerSongWatcherJob = null
        sleepTimerEndsAt = null
        sleepTimerPausedRemaining = null
        _sleepTimerMode.value = SLEEP_TIMER_OFF
        _sleepTimerRemaining.value = 0L
    }

    private fun runCustomSleepTimerLoop() {
        sleepTimerJob?.cancel()
        sleepTimerJob = viewModelScope.launch {
            while (true) {
                val endAt = sleepTimerEndsAt
                if (endAt == null || _sleepTimerMode.value != SLEEP_TIMER_CUSTOM) return@launch

                if (!_isPlaying.value) {
                    // Paused: freeze the remaining time instead of letting it drain.
                    if (sleepTimerPausedRemaining == null) {
                        sleepTimerPausedRemaining = (endAt - System.currentTimeMillis()).coerceAtLeast(0L)
                    }
                    delay(300)
                    continue
                }
                val paused = sleepTimerPausedRemaining
                if (paused != null) {
                    sleepTimerEndsAt = System.currentTimeMillis() + paused
                    sleepTimerPausedRemaining = null
                    continue
                }

                val remaining = endAt - System.currentTimeMillis()
                if (remaining <= 0) {
                    _sleepTimerRemaining.value = 0L
                    if (_isPlaying.value) togglePlayPause()
                    cancelSleepTimer()
                    return@launch
                }
                _sleepTimerRemaining.value = remaining
                delay(1000)
            }
        }
    }

    private fun runEndOfSongSleepTimerWatcher() {
        sleepTimerSongWatcherJob?.cancel()
        val watchedSongId = _currentSong.value?.id
        var lastSeenReason = lastTransitionReason
        sleepTimerSongWatcherJob = viewModelScope.launch {
            while (true) {
                if (_sleepTimerMode.value != SLEEP_TIMER_END_OF_SONG) return@launch

                // Sleep timer takes priority over repeat mode: with REPEAT_MODE_ONE the song
                // loops back to itself, so the media id never changes and STATE_ENDED never
                // fires — onMediaItemTransition still fires with reason REPEAT though, and
                // that loop-restart IS the song ending. Catch it here before it re-plays.
                if (lastTransitionReason != lastSeenReason) {
                    lastSeenReason = lastTransitionReason
                    if (lastTransitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                        controller?.pause()
                        cancelSleepTimer()
                        return@launch
                    }
                }

                // The watched track changed. If it auto-advanced (the song simply ended),
                // that IS the "end of song" the user asked for — pause here. Only a
                // user-initiated skip/seek/queue-jump should cancel without pausing.
                if (_currentSong.value?.id != watchedSongId) {
                    if (lastTransitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                        controller?.pause()
                    }
                    cancelSleepTimer()
                    return@launch
                }

                if (!_isPlaying.value) {
                    delay(300)
                    continue
                }

                val dur = _duration.value
                if (dur <= 0L) {
                    delay(300)
                    continue
                }

                val remaining = dur - _currentPosition.value
                _sleepTimerRemaining.value = remaining.coerceAtLeast(0L)

                if (remaining <= 300L) { // small threshold: position updates aren't frame-exact
                    if (_isPlaying.value) togglePlayPause()
                    cancelSleepTimer()
                    return@launch
                }
                delay(500)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Liked Songs (SharedPrefs — unchanged from v2.3.x)
    // ─────────────────────────────────────────────────────────────────────────

    fun isLiked(songId: String) = _likedSongs.value.any { it.id == songId }

    fun toggleLike(song: Song) {
        when (writeMode()) {
            WriteMode.LOCAL -> if (isLiked(song.id)) unlike(song) else like(song)
            WriteMode.REFUSED -> refuseExpired()
            WriteMode.CLOUD -> viewModelScope.launch { toggleLikeCloud(song) }
        }
    }

    /**
     * Removes [song] from Liked Songs and returns true once it is gone. With an account linked
     * it is removed there first; any failure returns false and nothing changes on this device
     * (the reason has already been shown).
     */
    suspend fun unlikeSongAwait(song: Song): Boolean = when (writeMode()) {
        WriteMode.LOCAL -> {
            if (isLiked(song.id)) unlike(song)
            true
        }
        WriteMode.REFUSED -> {
            refuseExpired()
            false
        }
        // Already gone (a refresh may have just removed it): nothing left to do.
        WriteMode.CLOUD -> if (!isLiked(song.id)) true else toggleLikeCloud(song) == false
    }

    private fun like(song: Song) {
        val updatedSong = song.copy(isCached = false, cacheFailed = false)
        _likedSongs.value = listOf(updatedSong) + _likedSongs.value.filter { it.id != song.id }
        saveLikedSongs()
        viewModelScope.launch {
            cacheSemaphore.withPermit { cacheSongSilently(updatedSong) }
        }
    }

    private fun unlike(song: Song) {
        _likedSongs.value = _likedSongs.value.filter { it.id != song.id }
        saveLikedSongs()
        // Its files go too, unless a playlist or a saved album still has the song.
        viewModelScope.launch(Dispatchers.IO) {
            sweepOrphanedCacheNow()
            refreshCacheSize()
        }
    }

    fun retryCache(song: Song) {
        if (_streamOnly.value) return
        updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = false)
        CacheManager.removeCachedSong(getApplication(), song.id)
        viewModelScope.launch {
            cacheSemaphore.withPermit {
                val success = cacheSongSilently(song)
                if (!success) updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = true)
            }
        }
    }

    /** Retry downloading a single song not tracked as liked or in a playlist (e.g. from an album view). */
    fun retryCacheStandalone(song: Song) {
        if (_streamOnly.value) return
        CacheManager.removeCachedSong(getApplication(), song.id)
        viewModelScope.launch {
            cacheSemaphore.withPermit { cacheSongSilently(song) }
            if (isLiked(song.id)) {
                updateLikedSongCacheStatus(song.id, isCached = CacheManager.isCached(getApplication(), song.id), cacheFailed = false)
            }
            refreshCacheSize()
        }
    }

    /** Automatically cache a small batch of songs newly discovered during an account refresh. */
    internal fun cacheNewLibrarySongs(
        songs: List<Song>,
        albums: List<Album>,
        existingSongIds: Set<String>
    ) {
        if (songs.isEmpty() && albums.isEmpty()) return
        if (_streamOnly.value) return

        viewModelScope.launch {
            autoCacheMutex.withLock {
                // Resolve newly saved albums before applying the 25-track threshold. Reuse any
                // tracklist already persisted for an album; fetch only when it is not available.
                val albumTracks = mutableListOf<Song>()
                for (album in albums.distinctBy { it.id }) {
                    val tracks = _savedAlbumSongs.value[album.id] ?: try {
                        Innertube.getAlbumSongs(album.id, album.artist, caller = "autoCacheNewLibraryAlbums").second
                    } catch (e: Exception) {
                        Log.e("YTLite", "Auto-cache: couldn't load ${album.title}: ${e.message}")
                        emptyList()
                    }
                    // An unresolved album makes the batch size unknowable; don't partially cache.
                    if (tracks.isEmpty()) return@withLock
                    _savedAlbumSongs.value = _savedAlbumSongs.value + (album.id to tracks)
                    albumTracks += tracks
                }
                if (albums.isNotEmpty()) saveSavedAlbumSongs()

                // The threshold applies to unique tracks across liked songs, playlists and newly
                // saved albums, excluding anything already represented in this device's library.
                val batch = (songs + albumTracks)
                    .distinctBy { it.id }
                    .filter { it.id !in existingSongIds }
                if (batch.size !in 1..25) return@withLock

                // Don't replace the progress state/notification of a download already in progress.
                while (_cacheProgress.value != null) delay(250)

                val uncached = withContext(Dispatchers.IO) {
                    batch.filter { !CacheManager.isCached(getApplication(), it.id) }
                }
                if (uncached.isEmpty()) return@withLock

                val total = uncached.size
                var done = 0
                _cacheProgress.value = Pair(0, total)
                try {
                    coroutineScope {
                        uncached.map { song ->
                            async {
                                cacheSemaphore.withPermit { cacheSongSilently(song) }
                                synchronized(this@MusicViewModel) { done++ }
                                _cacheProgress.value = Pair(done, total)
                            }
                        }.forEach { it.await() }
                    }
                } finally {
                    _cacheProgress.value = null
                    refreshCacheSize()
                    if (_openPlaylistId.value != null) {
                        _openPlaylistSongs.value = playlistDao.getPlaylistSongs(_openPlaylistId.value!!)
                    }
                }
            }
        }
    }

    fun cacheAllLiked() {
        if (_streamOnly.value) return
        if (_cacheProgress.value != null) {
            Toast.makeText(getApplication(), "Already downloading...", Toast.LENGTH_SHORT).show()
            return
        }
        val uncached = _likedSongs.value.filter { !it.isCached }
        if (uncached.isEmpty()) {
            Toast.makeText(getApplication(), "All songs downloaded!", Toast.LENGTH_SHORT).show()
            return
        }
        cacheAllJob = viewModelScope.launch {
            val total = uncached.size
            var done = 0
            _cacheProgress.value = Pair(0, total)
            try {
                coroutineScope {
                    uncached.map { song ->
                        async {
                            updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = false)
                            cacheSemaphore.withPermit { cacheSongSilently(song) }
                            synchronized(this@MusicViewModel) { done++ }
                            _cacheProgress.value = Pair(done, total)
                        }
                    }.forEach { it.await() }
                }
            } finally {
                _cacheProgress.value = null
                refreshCacheSize()
                Toast.makeText(getApplication(), "Download complete!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Download every song in the whole library: liked songs, every custom playlist, and every saved album, deduplicated. */
    fun cacheAllLibrary() {
        if (_streamOnly.value) return
        if (_cacheProgress.value != null) {
            Toast.makeText(getApplication(), "Already downloading...", Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val likedIds = _likedSongs.value.map { it.id }.toSet()
            val playlistSongs = playlistDao.getAllPlaylistSongs().map { it.toSong() }

            val combined = LinkedHashMap<String, Song>()
            _likedSongs.value.forEach { combined[it.id] = it }
            playlistSongs.forEach { if (it.id !in combined) combined[it.id] = it }

            // One-time cleanup for libraries imported from an older app version: those
            // exports predate the multi-artist comma-splitting and album-title fixes, so
            // their metadata may be stale or wrong. Saved-album songs already come from a
            // fresh Innertube.getAlbumSongs() call below and don't need this — only liked
            // songs and custom-playlist songs, which may carry whatever was in the import.
            if (prefs.getBoolean("needs_metadata_refresh", false)) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(getApplication(), "Cleaning up your library's metadata…", Toast.LENGTH_SHORT).show()
                }

                val refreshed = coroutineScope {
                    combined.values.map { song ->
                        async { song.id to Innertube.refreshSongMetadata(song) }
                    }.map { it.await() }
                }.toMap()

                _likedSongs.value = _likedSongs.value.map { refreshed[it.id] ?: it }
                saveLikedSongs()

                val allPlaylists = playlistDao.getPlaylists()
                allPlaylists.forEach { playlist ->
                    val existing = playlistDao.getPlaylistSongs(playlist.id)
                    existing.forEach { entity ->
                        val fresh = refreshed[entity.songId] ?: return@forEach
                        playlistDao.insertSong(
                            entity.copy(
                                title = fresh.title,
                                artist = fresh.artist,
                                thumbnail = fresh.thumbnail,
                                isExplicit = fresh.isExplicit,
                                albumId = fresh.albumId,
                                artistNames = Song.encodeArtistNames(fresh.artistNames),
                                artistIds = Song.encodeArtistIds(fresh.artistIds)
                            )
                        )
                    }
                }
                if (_openPlaylistId.value != null) {
                    _openPlaylistSongs.value = playlistDao.getPlaylistSongs(_openPlaylistId.value!!)
                }

                // Rebuild `combined` with the refreshed metadata so the download pass below
                // caches songs under their corrected names/thumbnails/album links.
                refreshed.forEach { (id, song) -> combined[id] = song }

                prefs.edit().putBoolean("needs_metadata_refresh", false).apply()
            }

            // Use persisted tracklists for saved albums where available; only hit the
            // network for albums we don't have a persisted tracklist for yet.
            val albumSongLists = coroutineScope {
                _savedAlbums.value.map { album ->
                    async {
                        _savedAlbumSongs.value[album.id] ?: try {
                            val songs = Innertube.getAlbumSongs(album.id, album.artist, caller = "cacheAllLibrary").second
                            _savedAlbumSongs.value = _savedAlbumSongs.value + (album.id to songs)
                            songs
                        } catch (e: Exception) {
                            Log.e("YTLite", "cacheAllLibrary: failed to load ${album.title}: ${e.message}")
                            emptyList()
                        }
                    }
                }.map { it.await() }
            }
            saveSavedAlbumSongs()
            albumSongLists.forEach { songs ->
                songs.forEach { if (it.id !in combined) combined[it.id] = it }
            }

            val uncached = combined.values.filter {
                !CacheManager.isCached(getApplication(), it.id)
            }
            if (uncached.isEmpty()) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(getApplication(), "All songs downloaded!", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            cacheAllJob = viewModelScope.launch {
                val total = uncached.size
                var done = 0
                _cacheProgress.value = Pair(0, total)
                try {
                    coroutineScope {
                        uncached.map { song ->
                            async {
                                if (song.id in likedIds) {
                                    updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = false)
                                }
                                cacheSemaphore.withPermit { cacheSongSilently(song) }
                                synchronized(this@MusicViewModel) { done++ }
                                _cacheProgress.value = Pair(done, total)
                            }
                        }.forEach { it.await() }
                    }
                } finally {
                    _cacheProgress.value = null
                    refreshCacheSize()
                    if (_openPlaylistId.value != null) {
                        _openPlaylistSongs.value = playlistDao.getPlaylistSongs(_openPlaylistId.value!!)
                    }
                    Toast.makeText(getApplication(), "Download complete!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun shuffleLiked() {
        val shuffled = _likedSongs.value.shuffled()
        if (shuffled.isEmpty()) return
        playWithQueue(shuffled.first(), shuffled)
    }

    fun reorderLikedSongs(fromIndex: Int, toIndex: Int) {
        val current = _likedSongs.value.toMutableList()
        if (fromIndex < 0 || toIndex < 0 ||
            fromIndex >= current.size || toIndex >= current.size) return
        val song = current.removeAt(fromIndex)
        current.add(toIndex, song)
        _likedSongs.value = current
        saveLikedSongs()
    }

    private fun updateLikedSongCacheStatus(id: String, isCached: Boolean, cacheFailed: Boolean) {
        _likedSongs.value = _likedSongs.value.map { s ->
            if (s.id == id) s.copy(isCached = isCached, cacheFailed = cacheFailed) else s
        }
        saveLikedSongs()
    }

    private suspend fun cacheSongSilently(song: Song): Boolean {
        // Stream-only mode: every download in the app goes through here, so this is the one
        // place that guarantees nothing new is saved. Not a failure — nothing is marked.
        if (_streamOnly.value) return false
        // Resolve this song's album metadata in the background if not already known,
        // so it's ready (and persisted) by the time the song is played offline or
        // Song Info is opened — no need to wait for the user to open Song Info first.
        if (song.albumId.isNotBlank()) {
            resolveAlbumInBackground(song.albumId, song.artist)
        }
        _cachingSongIds.update { it + song.id }
        try {
            return try {
                when (val result = CacheManager.cacheSong(getApplication(), song)) {
                    is CacheResult.Success -> {
                        updateLikedSongCacheStatus(song.id, isCached = true, cacheFailed = false)
                        refreshCacheSize()
                        // Cache lyrics in background
                        viewModelScope.launch(Dispatchers.IO) { cacheLyricsForSong(song) }
                        true
                    }
                    is CacheResult.StorageLow -> {
                        _showStorageLow.value = true
                        updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = true)
                        false
                    }
                    is CacheResult.Failed -> {
                        updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = true)
                        Log.e("YTLite", "Cache failed ${song.title}: ${result.reason}")
                        queueDownloadFailure(song, result)
                        false
                    }
                }
            } catch (e: Exception) {
                updateLikedSongCacheStatus(song.id, isCached = false, cacheFailed = true)
                Log.e("YTLite", "Cache exception ${song.title}: ${e.message}")
                false
            }
        } finally {
            _cachingSongIds.update { it - song.id }
            // The song may have been removed from the library while it was downloading; its
            // file would otherwise stay on this device with nothing pointing at it.
            withContext(NonCancellable + Dispatchers.IO) {
                if (!isInLibrary(song.id)) {
                    CacheManager.removeCachedSong(getApplication(), song.id)
                    refreshCacheSize()
                }
            }
        }
    }

    fun dismissStorageLow() { _showStorageLow.value = false }

    // ─────────────────────────────────────────────────────────────────────────
    // Cloud-first writes (v2.8). While an account is linked, every change to liked songs,
    // saved albums and playlists goes to the account FIRST and is applied here only once the
    // account confirmed it. Any failure (offline, rejected, unclear answer) means the change
    // is simply not made, so this device and the account can't drift apart.
    // ─────────────────────────────────────────────────────────────────────────

    private enum class WriteMode { LOCAL, CLOUD, REFUSED }

    private fun writeMode(): WriteMode = when (val st = AccountManager.state.value) {
        is AccountState.LoggedOut -> WriteMode.LOCAL
        // While an upload is unfinished the account holds only part of the library, so changing
        // the local library now would leave the two out of step. Refused until it's finished.
        is AccountState.LoggedIn ->
            if (st.libraryLinked) WriteMode.CLOUD
            else if (LibraryUpload.isActive()) WriteMode.REFUSED
            else WriteMode.LOCAL
        is AccountState.SessionExpired ->
            if (st.libraryLinked || LibraryUpload.isActive()) WriteMode.REFUSED else WriteMode.LOCAL
    }

    private val _cloudBusy = MutableStateFlow<Set<String>>(emptySet())

    /** Changes currently waiting on the account ("song:ID", "pl:PLAYLIST:SONG", "album:ID", ...). */
    val cloudBusy: StateFlow<Set<String>> = _cloudBusy

    private fun toast(message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(getApplication(), message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun refuseExpired() =
        if (LibraryUpload.isActive()) {
            toast("Your library is being uploaded. Finish the upload before changing it.")
        } else {
            toast("Your session expired. Sign in again to change your library.")
        }

    /**
     * Runs one account change. Returns its result on a confirmed success, or null when the change
     * was not made (and tells the user why). A change with the same [key] already in flight is
     * ignored, so double taps can't send it twice.
     */
    private suspend fun <T> cloudCall(key: String, call: (AccountSession) -> AccountResult<T>): T? {
        if (key in _cloudBusy.value) return null
        val session = AccountManager.activeSession()
        if (session == null) {
            refuseExpired()
            return null
        }
        _cloudBusy.update { it + key }
        try {
            return when (val r = withContext(Dispatchers.IO) { call(session) }) {
                is AccountResult.Success -> r.value
                is AccountResult.SessionExpired -> {
                    AccountManager.reportSessionRejected()
                    refuseExpired()
                    null
                }
                is AccountResult.NetworkError -> {
                    toast("No connection. Nothing was changed.")
                    null
                }
                is AccountResult.ServerError -> {
                    toast("YouTube didn't accept the change (${r.code}). Nothing was changed.")
                    null
                }
                is AccountResult.ParseError -> {
                    toast("YouTube's answer wasn't understood. Nothing was changed.")
                    null
                }
            }
        } finally {
            _cloudBusy.update { it - key }
        }
    }

    /**
     * Runs a whole change (account first, then this device) on the ViewModel's own scope. If the
     * caller goes away halfway (a dialog closing), the change still finishes, so the account is
     * never changed without this device following.
     */
    private suspend fun <T> inVmScope(block: suspend () -> T): T =
        viewModelScope.async(Dispatchers.IO) { block() }.await()

    private suspend fun refreshOpenPlaylist(playlistId: String) {
        if (_openPlaylistId.value == playlistId) {
            _openPlaylistSongs.value = playlistDao.getPlaylistSongs(playlistId)
        }
    }

    /** Likes or unlikes through the account. Returns the new liked state, or null if not changed. */
    private suspend fun toggleLikeCloud(song: Song): Boolean? = inVmScope {
        val wantLike = !isLiked(song.id)
        cloudCall("song:${song.id}") { s -> CloudWriter.likeSong(s, song.id, wantLike) }
            ?: return@inVmScope null
        if (wantLike) like(song) else unlike(song)
        wantLike
    }

    /** Adds or removes a song in an account-linked playlist. Returns whether it is in it afterwards. */
    private suspend fun toggleSongInLinkedPlaylist(song: Song, playlistId: String, cloudId: String): Boolean =
        inVmScope {
            val key = "pl:$playlistId:${song.id}"
            val already = playlistDao.isSongInPlaylist(playlistId, song.id)
            if (already) {
                val entryId = playlistDao.getPlaylistSongs(playlistId)
                    .firstOrNull { it.songId == song.id }?.setVideoId
                cloudCall(key) { s -> CloudWriter.removeSong(s, cloudId, song.id, entryId) }
                    ?: return@inVmScope already
                playlistDao.removeSong(playlistId, song.id)
                sweepOrphanedCacheNow()
                refreshOpenPlaylist(playlistId)
                false
            } else {
                val added = cloudCall(key) { s -> CloudWriter.addSong(s, cloudId, song.id) }
                    ?: return@inVmScope already
                val topAddedAt = (playlistDao.getMinAddedAt(playlistId) ?: System.currentTimeMillis()) - 1
                playlistDao.insertSong(
                    PlaylistSongEntity(
                        playlistId = playlistId,
                        songId = song.id,
                        title = song.title,
                        artist = song.artist,
                        thumbnail = song.thumbnail,
                        isExplicit = song.isExplicit,
                        albumId = song.albumId,
                        duration = song.duration,
                        addedAt = topAddedAt,
                        artistNames = Song.encodeArtistNames(song.artistNames),
                        artistIds = Song.encodeArtistIds(song.artistIds),
                        setVideoId = added.setVideoId
                    )
                )
                viewModelScope.launch { cacheSemaphore.withPermit { cacheSongSilently(song) } }
                refreshOpenPlaylist(playlistId)
                true
            }
        }

    // ─────────────────────────────────────────────────────────────────────────
    // Account library (v2.8): applying a signed-in account's library to this device.
    // Called only through the library flow, which has already read the whole account
    // successfully; nothing here talks to the network.
    // ─────────────────────────────────────────────────────────────────────────

    internal suspend fun libraryCounts(): LibraryCounts = withContext(Dispatchers.IO) {
        LibraryCounts(
            liked = _likedSongs.value.size,
            albums = _savedAlbums.value.size,
            playlists = playlistDao.getPlaylists().size,
            playlistSongs = playlistDao.countAllPlaylistSongs()
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Downloaded files follow the library. One rule, in one place: a song's audio, thumbnail
    // and lyrics stay on this device only while the song is liked, in a playlist, or in a
    // saved album. Everything else is removed — after a sync pull, after any removal, after a
    // download that finishes for a song that was just removed, and once when the app starts
    // (which also clears anything left behind by older versions).
    // ─────────────────────────────────────────────────────────────────────────

    private val cacheSweepMutex = Mutex()

    /** True if [songId] is liked, in any playlist, or in the tracklist of any saved album. */
    private suspend fun isInLibrary(songId: String): Boolean {
        if (isLiked(songId)) return true
        if (_savedAlbumSongs.value.values.any { songs -> songs.any { it.id == songId } }) return true
        return playlistDao.countPlaylistsContainingSong(songId) > 0
    }

    /**
     * Deletes every downloaded file (audio, thumbnail, lyrics, half-finished download) whose
     * song is no longer in the library. Songs being downloaded right now are left alone, and so
     * is the one playing. If anything goes wrong reading the library, nothing is deleted.
     */
    private suspend fun sweepOrphanedCacheNow() {
        cacheSweepMutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val app = getApplication<Application>()
                    val keep = HashSet<String>()
                    _likedSongs.value.forEach { keep += it.id }
                    keep += playlistDao.getAllPlaylistSongIds()
                    _savedAlbumSongs.value.values.forEach { songs -> songs.forEach { keep += it.id } }
                    keep += _cachingSongIds.value
                    _currentSong.value?.id?.let { keep += it }

                    var removed = 0
                    for (id in CacheManager.listCachedSongIds(app)) {
                        if (id.isBlank() || id in keep) continue
                        CacheManager.removeCachedSong(app, id)
                        removed++
                    }
                    if (removed > 0) {
                        Timber.tag("Cache").i("Removed files of $removed songs that are no longer in the library")
                        refreshCacheSize()
                    }
                } catch (e: Exception) {
                    Log.e("YTLite", "Cache sweep failed, nothing was deleted: ${e.message}")
                }
            }
        }
    }

    /**
     * Makes this device's library match [snapshot]. Playlists are written in one database
     * transaction (all or nothing); liked songs and saved albums are replaced afterwards.
     * Songs are NOT downloaded here: they show as not cached, exactly like an imported library.
     */
    internal suspend fun replaceLibraryWithCloud(snapshot: CloudSnapshot, wipeLocalOnly: Boolean) {
        withContext(Dispatchers.IO) {
            val app = getApplication<Application>()

            // ── Playlists ──
            val existing = playlistDao.getPlaylists()
            val existingByCloudId = existing.filter { it.cloudId != null }.associateBy { it.cloudId!! }
            // Skipped generated playlists have no current cloud contents to apply. Keep their
            // prior local rows intact rather than interpreting their absence as deletion.
            val cloudIds = snapshot.playlists.map { it.playlist.id }.toSet() + snapshot.preservedPlaylistIds

            val deleteIds = existing.filter {
                (it.cloudId != null && it.cloudId !in cloudIds) || (wipeLocalOnly && it.cloudId == null)
            }.map { it.id }

            val keptSortOrders = existing
                .filter { it.id !in deleteIds && it.cloudId != null && it.cloudId in cloudIds }
                .map { it.sortOrder }
            val newPlaylistCount = snapshot.playlists.count { existingByCloudId[it.playlist.id] == null }
            // New playlists go above everything already there, keeping the account's own order.
            var nextNewSortOrder = (keptSortOrders.minOrNull() ?: 0) - newPlaylistCount

            val playlistEntities = ArrayList<PlaylistEntity>()
            val songEntities = ArrayList<PlaylistSongEntity>()
            for (cloud in snapshot.playlists) {
                val parsed = PlaylistNameCodec.parse(cloud.playlist.title)
                val emoji = parsed.emoji ?: "\uD83C\uDFB5"   // the app's default playlist icon
                val local = existingByCloudId[cloud.playlist.id]
                val localId = local?.id ?: cloud.playlist.id
                playlistEntities += PlaylistEntity(
                    id = localId,
                    name = parsed.name.ifBlank { cloud.playlist.title },
                    emoji = emoji,
                    createdAt = local?.createdAt ?: System.currentTimeMillis(),
                    sortOrder = local?.sortOrder ?: nextNewSortOrder++,
                    cloudId = cloud.playlist.id
                )
                // The account's order is kept: first song in the account = first in the app
                // (the app lists songs by ascending addedAt).
                cloud.songs.forEachIndexed { index, c ->
                    val song = c.song
                    songEntities += PlaylistSongEntity(
                        playlistId = localId,
                        songId = song.id,
                        title = song.title,
                        artist = song.artist,
                        thumbnail = song.thumbnail,
                        isExplicit = song.isExplicit,
                        albumId = song.albumId,
                        duration = song.duration,
                        addedAt = index.toLong(),
                        artistNames = Song.encodeArtistNames(song.artistNames),
                        artistIds = Song.encodeArtistIds(song.artistIds),
                        setVideoId = c.setVideoId
                    )
                }
            }
            playlistDao.applyCloudPlaylists(deleteIds, playlistEntities, songEntities)

            // ── Liked songs ──
            _likedSongs.value = snapshot.liked.map { c ->
                val cached = CacheManager.isCached(app, c.song.id)
                c.song.copy(isCached = cached, cacheFailed = !cached)
            }
            saveLikedSongs()

            // ── Saved albums (keep details the account's list doesn't carry) ──
            val oldAlbums = _savedAlbums.value.associateBy { it.id }
            _savedAlbums.value = snapshot.albums.map { a ->
                val old = oldAlbums[a.id]
                if (old == null) a else a.copy(
                    duration = old.duration,
                    songCount = old.songCount,
                    youtubeUrl = old.youtubeUrl
                )
            }
            saveSavedAlbums()

            // Tracklists kept for albums that are no longer saved would keep those songs' audio
            // alive. An album counts as still saved if its id OR its title matches (the account
            // can list the same album under a different browse id).
            val keptIds = _savedAlbums.value.map { it.id }.toSet()
            val keptTitles = _savedAlbums.value.map { normalizeAlbumTitle(it.title) }.toSet()
            val staleKeys = _savedAlbumSongs.value.keys.filter { key ->
                key !in keptIds && oldAlbums[key]?.let { normalizeAlbumTitle(it.title) in keptTitles } != true
            }
            if (staleKeys.isNotEmpty()) {
                _savedAlbumSongs.value = _savedAlbumSongs.value - staleKeys.toSet()
                saveSavedAlbumSongs()
            }

            // ── Audio no longer referenced by anything ──
            sweepOrphanedCacheNow()
            refreshCacheSize()
            _openPlaylistId.value?.let { _openPlaylistSongs.value = playlistDao.getPlaylistSongs(it) }
        }
    }

    /** Empties liked songs, saved albums and playlists on this device, and their cached audio. */
    internal suspend fun clearLocalLibrary() {
        withContext(Dispatchers.IO) {
            playlistDao.clearAllLocalPlaylists()
            _likedSongs.value = emptyList()
            saveLikedSongs()
            _savedAlbums.value = emptyList()
            saveSavedAlbums()
            _savedAlbumSongs.value = emptyMap()
            saveSavedAlbumSongs()
            sweepOrphanedCacheNow()
            refreshCacheSize()
            _openPlaylistSongs.value = emptyList()
        }
    }

    /** Turns every account-linked playlist into a plain local one. Nothing is removed. */
    internal suspend fun detachLocalLibraryFromCloud() {
        withContext(Dispatchers.IO) { playlistDao.detachAllFromCloud() }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Custom Playlists (Room)
    // ─────────────────────────────────────────────────────────────────────────

    fun createPlaylist(name: String, emoji: String) {
        viewModelScope.launch { createPlaylistAwait(name, emoji) }
    }

    /**
     * Creates a playlist and returns true once it exists. With an account linked it is created
     * there first (private) and its ID becomes the local ID; any failure returns false and
     * nothing is created. Finishes even if the caller goes away.
     */
    suspend fun createPlaylistAwait(name: String, emoji: String): Boolean = inVmScope {
        val trimmed = name.trim()
        val isDuplicate = customPlaylists.value.any { it.name.equals(trimmed, ignoreCase = true) }
        if (isDuplicate) return@inVmScope false
        val mode = writeMode()
        if (mode == WriteMode.REFUSED) {
            refuseExpired()
            return@inVmScope false
        }
        var cloudId: String? = null
        if (mode == WriteMode.CLOUD) {
            cloudId = cloudCall("create:$trimmed") { s ->
                CloudWriter.createPlaylist(s, PlaylistNameCodec.compose(emoji, trimmed))
            } ?: return@inVmScope false
        }
        val entity = PlaylistEntity(
            id = cloudId ?: UUID.randomUUID().toString(),
            name = trimmed,
            emoji = emoji,
            // New playlists go to the TOP of the list (lowest sortOrder sorts first).
            sortOrder = (playlistDao.getMinSortOrder() ?: 0) - 1,
            cloudId = cloudId
        )
        playlistDao.insertPlaylist(entity)
        true
    }

    fun reorderPlaylists(fromIndex: Int, toIndex: Int) {
        val current = customPlaylists.value.toMutableList()
        if (fromIndex < 0 || toIndex < 0 ||
            fromIndex >= current.size || toIndex >= current.size) return
        val playlist = current.removeAt(fromIndex)
        current.add(toIndex, playlist)
        viewModelScope.launch(Dispatchers.IO) {
            playlistDao.reorderPlaylists(current.map { it.id })
        }
    }

    /**
     * True (with a message) when [playlistId] is a playlist this account can't edit: one someone else
     * made, or a YouTube built-in list. Nothing is sent to YouTube for it.
     */
    private suspend fun refuseReadOnly(playlistId: String): Boolean {
        val cloudId = playlistDao.getPlaylists().firstOrNull { it.id == playlistId }?.cloudId
        if (!PlaylistAccess.flags.value.isReadOnly(cloudId)) return false
        toast("This playlist can't be edited.")
        return true
    }

    fun deletePlaylist(playlistId: String) {
        viewModelScope.launch { deletePlaylistAwait(playlistId) }
    }

    /**
     * Deletes (or, for someone else's playlist, un-saves) a playlist and returns true once it is
     * gone. With an account linked the account is changed first; any failure returns false and
     * nothing changes on this device (the reason has already been shown).
     */
    suspend fun deletePlaylistAwait(playlistId: String): Boolean = inVmScope {
        val cloudId = playlistDao.getPlaylists().firstOrNull { it.id == playlistId }?.cloudId
        if (cloudId != null) {
            val access = PlaylistAccess.flags.value
            if (access.isSpecial(cloudId)) {
                toast("This list can't be removed.")
                return@inVmScope false
            }
            // Someone else's playlist is only taken out of the library; it stays on YouTube.
            val savedOnly = access.isReadOnly(cloudId)
            when (writeMode()) {
                WriteMode.REFUSED -> {
                    refuseExpired()
                    return@inVmScope false
                }
                WriteMode.CLOUD -> {
                    cloudCall("pl:$playlistId") { s ->
                        if (savedOnly) CloudWriter.removeSavedPlaylist(s, cloudId)
                        else CloudWriter.deletePlaylist(s, cloudId)
                    } ?: return@inVmScope false
                }
                WriteMode.LOCAL -> Unit
            }
        }
        playlistDao.clearPlaylist(playlistId)
        playlistDao.deletePlaylist(playlistId)
        // Songs that were only in this playlist lose their files too.
        sweepOrphanedCacheNow()
        refreshCacheSize()
        true
    }

    fun renamePlaylist(playlistId: String, name: String, emoji: String) {
        viewModelScope.launch { renamePlaylistAwait(playlistId, name, emoji) }
    }

    /** Renames / re-icons a playlist and returns true once done. Account first when linked. */
    suspend fun renamePlaylistAwait(playlistId: String, name: String, emoji: String): Boolean = inVmScope {
        if (refuseReadOnly(playlistId)) return@inVmScope false
        val trimmed = name.trim()
        val isDuplicate = customPlaylists.value.any {
            it.id != playlistId && it.name.equals(trimmed, ignoreCase = true)
        }
        if (isDuplicate) return@inVmScope false
        val cloudId = playlistDao.getPlaylists().firstOrNull { it.id == playlistId }?.cloudId
        if (cloudId != null) {
            when (writeMode()) {
                WriteMode.REFUSED -> {
                    refuseExpired()
                    return@inVmScope false
                }
                WriteMode.CLOUD -> {
                    // The icon lives in the account's playlist name, so changing it renames the playlist there.
                    cloudCall("pl:$playlistId") { s ->
                        CloudWriter.renamePlaylist(s, cloudId, PlaylistNameCodec.compose(emoji, trimmed))
                    } ?: return@inVmScope false
                }
                WriteMode.LOCAL -> Unit
            }
        }
        playlistDao.renamePlaylist(playlistId, trimmed, emoji)
        true
    }

    fun loadPlaylistSongs(playlistId: String) {
        // Switching to another playlist: drop the previous one's songs now, so nothing can read
        // them as this playlist's (isSongInPlaylist trusts the list once the id matches) while
        // the database read is in flight. Reopening the same playlist keeps its list.
        if (_openPlaylistId.value != playlistId) _openPlaylistSongs.value = emptyList()
        _openPlaylistId.value = playlistId
        viewModelScope.launch(Dispatchers.IO) {
            _openPlaylistSongs.value = playlistDao.getPlaylistSongs(playlistId)
        }
    }

    fun isSongInPlaylist(songId: String, playlistId: String): Boolean {
        // Optimistic check from loaded songs if this is the open playlist
        if (_openPlaylistId.value == playlistId) {
            return _openPlaylistSongs.value.any { it.songId == songId }
        }
        return false
    }

    // ─────────────────────────────────────────────────────────────────────────
    // "Add to..." bottom sheet
    // ─────────────────────────────────────────────────────────────────────────

    fun openAddToSheet(song: Song) { _addToSheetSong.value = song }
    fun closeAddToSheet() { _addToSheetSong.value = null }

    /**
     * Toggle song in a playlist.
     * If playlistId == LIKED_PLAYLIST_ID → toggleLike
     * Otherwise → custom playlist in Room
     * Returns true if added, false if removed.
     *
     * Caching (when adding) is fired on viewModelScope rather than awaited here — the same
     * pattern like() uses. Previously this suspended until cacheSongSilently finished before
     * returning, so callers on a UI-scoped coroutine (e.g. AddToPlaylistSheet's
     * rememberCoroutineScope) never saw the "added" result if the sheet was dismissed first,
     * since dismissal cancels that scope mid-download — the song's playlist membership was
     * already written to Room, but the download got killed and the checkmark never appeared.
     * Now the membership write + return happen first (fast, reflects immediately), and the
     * cache download runs independently on the ViewModel's own scope so it survives the
     * sheet closing, exactly like liking a song already does.
     */
    suspend fun toggleSongInPlaylist(song: Song, playlistId: String): Boolean {
        if (playlistId != LIKED_PLAYLIST_ID && refuseReadOnly(playlistId)) return false
        // The sheet may have captured the initial link placeholder. Prefer the current resolved
        // song when it represents the same video, so adding after resolution stores real data.
        val songToSave = _currentSong.value?.takeIf {
            it.id == song.id && it.title.isNotBlank() && !it.title.equals("Loading...", ignoreCase = true)
        } ?: song
        if (playlistId == LIKED_PLAYLIST_ID) {
            val wasLiked = isLiked(songToSave.id)
            return when (writeMode()) {
                WriteMode.LOCAL -> {
                    toggleLike(songToSave)
                    !wasLiked
                }
                WriteMode.REFUSED -> {
                    refuseExpired()
                    wasLiked
                }
                // The answer is what is true afterwards, so a refused change reads as "unchanged".
                WriteMode.CLOUD -> toggleLikeCloud(songToSave) ?: wasLiked
            }
        }

        // A playlist linked to the account is changed there first.
        val linkedCloudId = playlistDao.getPlaylists().firstOrNull { it.id == playlistId }?.cloudId
        if (linkedCloudId != null) {
            when (writeMode()) {
                WriteMode.CLOUD -> return toggleSongInLinkedPlaylist(songToSave, playlistId, linkedCloudId)
                WriteMode.REFUSED -> {
                    refuseExpired()
                    return playlistDao.isSongInPlaylist(playlistId, songToSave.id)
                }
                WriteMode.LOCAL -> Unit
            }
        }

        return run {
            withContext(Dispatchers.IO) {
                val already = playlistDao.isSongInPlaylist(playlistId, songToSave.id)
                val added: Boolean
                if (already) {
                    playlistDao.removeSong(playlistId, songToSave.id)
                    // Remove cache if not liked and not in other playlists
                    val liked = isLiked(songToSave.id)
                    val inOther = playlistDao.countPlaylistsContainingSong(songToSave.id) > 0
                    if (!liked && !inOther) {
                        CacheManager.removeCachedSong(getApplication(), songToSave.id)
                        refreshCacheSize()
                    }
                    added = false
                } else {
                    // New songs go to the TOP of the playlist: the list is ordered by addedAt
                    // ascending, so take one less than the current lowest value. This also holds
                    // after a manual reorder (which rewrites addedAt as 0..n-1) and leaves every
                    // existing row exactly as it was.
                    val topAddedAt = (playlistDao.getMinAddedAt(playlistId) ?: System.currentTimeMillis()) - 1
                    playlistDao.insertSong(
                        PlaylistSongEntity(
                            playlistId = playlistId,
                            songId = songToSave.id,
                            title = songToSave.title,
                            artist = songToSave.artist,
                            thumbnail = songToSave.thumbnail,
                            isExplicit = songToSave.isExplicit,
                            albumId = songToSave.albumId,
                            duration = songToSave.duration,
                            addedAt = topAddedAt,
                            artistNames = Song.encodeArtistNames(songToSave.artistNames),
                            artistIds = Song.encodeArtistIds(songToSave.artistIds)
                        )
                    )
                    // Fire caching independently on viewModelScope — do not await it here,
                    // so this function returns as soon as the playlist membership itself is
                    // written, and the download survives even if the caller's own scope
                    // (e.g. the Add to Playlist sheet) gets torn down right after.
                    viewModelScope.launch {
                        cacheSemaphore.withPermit { cacheSongSilently(songToSave) }
                    }
                    added = true
                }
                // Refresh open playlist if it's this one
                if (_openPlaylistId.value == playlistId) {
                    _openPlaylistSongs.value = playlistDao.getPlaylistSongs(playlistId)
                }
                added
            }
        }
    }

    suspend fun isSongInPlaylistAsync(songId: String, playlistId: String): Boolean {
        if (playlistId == LIKED_PLAYLIST_ID) return isLiked(songId)
        return playlistDao.isSongInPlaylist(playlistId, songId)
    }

    fun reorderPlaylistSongs(playlistId: String, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = playlistDao.getPlaylistSongs(playlistId).toMutableList()
            if (fromIndex < 0 || toIndex < 0 ||
                fromIndex >= current.size || toIndex >= current.size) return@launch
            val song = current.removeAt(fromIndex)
            current.add(toIndex, song)
            playlistDao.reorderPlaylistSongs(playlistId, current.map { it.songId })
            if (_openPlaylistId.value == playlistId) {
                _openPlaylistSongs.value = playlistDao.getPlaylistSongs(playlistId)
            }
        }
    }

    fun removeSongFromCustomPlaylist(playlistId: String, song: Song) {
        viewModelScope.launch { removeSongFromCustomPlaylistAwait(playlistId, song) }
    }

    /**
     * Removes a song from a playlist and returns true once it is gone. With an account linked
     * it is removed there first; any failure returns false and nothing changes on this device
     * (the reason has already been shown).
     */
    suspend fun removeSongFromCustomPlaylistAwait(playlistId: String, song: Song): Boolean = inVmScope {
        if (refuseReadOnly(playlistId)) return@inVmScope false
        val cloudId = playlistDao.getPlaylists().firstOrNull { it.id == playlistId }?.cloudId
        if (cloudId != null) {
            when (writeMode()) {
                WriteMode.REFUSED -> {
                    refuseExpired()
                    return@inVmScope false
                }
                WriteMode.CLOUD -> {
                    val entryId = playlistDao.getPlaylistSongs(playlistId)
                        .firstOrNull { it.songId == song.id }?.setVideoId
                    cloudCall("pl:$playlistId:${song.id}") { s ->
                        CloudWriter.removeSong(s, cloudId, song.id, entryId)
                    } ?: return@inVmScope false
                }
                WriteMode.LOCAL -> Unit
            }
        }
        playlistDao.removeSong(playlistId, song.id)
        // The song's files go too, unless it is liked, in another playlist or in a saved album.
        sweepOrphanedCacheNow()
        refreshCacheSize()
        if (_openPlaylistId.value == playlistId) {
            _openPlaylistSongs.value = playlistDao.getPlaylistSongs(playlistId)
        }
        true
    }

    fun playCustomPlaylist(playlistId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val songs = playlistDao.getPlaylistSongs(playlistId).map { it.toSong() }
            if (songs.isEmpty()) return@launch
            viewModelScope.launch(Dispatchers.Main) {
                playWithQueue(songs.first(), songs)
            }
        }
    }

    fun shuffleCustomPlaylist(playlistId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val songs = playlistDao.getPlaylistSongs(playlistId).map { it.toSong() }.shuffled()
            if (songs.isEmpty()) return@launch
            viewModelScope.launch(Dispatchers.Main) {
                playWithQueue(songs.first(), songs)
            }
        }
    }

    private fun PlaylistSongEntity.toSong() = Song(
        id = songId, title = title, artist = artist,
        thumbnail = thumbnail, isExplicit = isExplicit, albumId = albumId,
        duration = duration,
        isCached = CacheManager.isCached(getApplication(), songId),
        artistNames = Song.decodeArtistNames(artistNames),
        artistIds = Song.decodeArtistIds(artistIds)
    )

    /** Retry downloading a single song that belongs to a custom playlist (not liked). */
    fun retryCacheInPlaylist(song: Song) {
        if (_streamOnly.value) return
        viewModelScope.launch {
            CacheManager.removeCachedSong(getApplication(), song.id)
            cacheSemaphore.withPermit { cacheSongSilently(song) }
            // Force a refresh of the open playlist's song list so isCached is re-derived
            _openPlaylistId.value?.let { pid ->
                withContext(Dispatchers.IO) {
                    _openPlaylistSongs.value = playlistDao.getPlaylistSongs(pid)
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Saved Albums
    // ─────────────────────────────────────────────────────────────────────────

    fun saveAlbum(album: Album) {
        when (writeMode()) {
            WriteMode.LOCAL -> saveAlbumLocal(album)
            WriteMode.REFUSED -> refuseExpired()
            WriteMode.CLOUD -> viewModelScope.launch {
                if (isAlbumSaved(album.id, album.title)) return@launch
                cloudCall("album:${album.id}") { s -> CloudWriter.likeAlbum(s, album.id, true) }
                    ?: return@launch
                saveAlbumLocal(album)
            }
        }
    }

    private fun saveAlbumLocal(album: Album) {
        if (!isAlbumSaved(album.id, album.title)) {
            _savedAlbums.value = listOf(album) + _savedAlbums.value
            saveSavedAlbums()
            Toast.makeText(getApplication(), "Album saved", Toast.LENGTH_SHORT).show()
            // Cache all songs of this album, and persist the tracklist itself so the
            // album can be browsed fully offline afterward.
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val (_, songs) = Innertube.getAlbumSongs(album.id, album.artist, caller = "saveAlbum")
                    _savedAlbumSongs.value = _savedAlbumSongs.value + (album.id to songs)
                    saveSavedAlbumSongs()
                    songs.forEach { song ->
                        cacheSemaphore.withPermit { cacheSongSilently(song) }
                    }
                    refreshCacheSize()
                } catch (e: Exception) {
                    Log.e("YTLite", "Failed to cache album songs: ${e.message}")
                }
            }
        }
    }

    /**
     * Repairs a saved album's stored metadata (title/artist/thumbnail/year) in place, keeping
     * the same id. Used when a live lookup reveals better data than what was originally saved
     * (e.g. an album saved before a metadata-resolution bug fix, or saved with a placeholder
     * title from an incomplete nav source).
     */
    fun refreshSavedAlbumMetadata(resolved: Album) {
        val existing = _savedAlbums.value.firstOrNull { it.id == resolved.id } ?: return
        if (existing.title == resolved.title &&
            existing.artist == resolved.artist &&
            existing.thumbnail == resolved.thumbnail &&
            existing.year == resolved.year &&
            existing.isExplicit == resolved.isExplicit
        ) return // already up to date, avoid redundant writes
        _savedAlbums.value = _savedAlbums.value.map {
            if (it.id == resolved.id) resolved.copy(id = it.id) else it
        }
        saveSavedAlbums()
    }

    fun reorderSavedAlbums(fromIndex: Int, toIndex: Int) {
        val current = _savedAlbums.value.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        current.add(toIndex, current.removeAt(fromIndex))
        _savedAlbums.value = current
        saveSavedAlbums()
    }

    fun unsaveAlbum(album: Album) {
        viewModelScope.launch { unsaveAlbumAwait(album) }
    }

    /**
     * Removes a saved album and returns true once it is gone. With an account linked it is
     * removed there first; any failure returns false and nothing changes on this device (the
     * reason has already been shown). Runs on the ViewModel's own scope, so the account and
     * this device always finish together even if the caller goes away halfway.
     */
    suspend fun unsaveAlbumAwait(album: Album): Boolean = viewModelScope.async {
        when (writeMode()) {
            WriteMode.LOCAL -> {
                unsaveAlbumLocal(album)
                true
            }
            WriteMode.REFUSED -> {
                refuseExpired()
                false
            }
            WriteMode.CLOUD -> {
                cloudCall("album:${album.id}") { s -> CloudWriter.likeAlbum(s, album.id, false) }
                    ?: return@async false
                unsaveAlbumLocal(album)
                true
            }
        }
    }.await()

    private fun unsaveAlbumLocal(album: Album) {
        // Remove by id OR by matching title, so unsaving works even if this screen was
        // opened via a different browse id than the one the album was originally saved under.
        val toRemove = _savedAlbums.value.filter {
            it.id == album.id || (album.title.isNotBlank() && normalizeAlbumTitle(it.title) == normalizeAlbumTitle(album.title))
        }
        if (toRemove.isEmpty()) return
        _savedAlbums.value = _savedAlbums.value.filterNot { it in toRemove }
        saveSavedAlbums()
        Toast.makeText(getApplication(), "Album removed", Toast.LENGTH_SHORT).show()
        // Forget the removed albums' tracklists, then delete the files of songs nothing else
        // (a like, a playlist, another saved album) still needs.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                toRemove.forEach { removedAlbum ->
                    _savedAlbumSongs.value = _savedAlbumSongs.value - removedAlbum.id
                }
                saveSavedAlbumSongs()
                sweepOrphanedCacheNow()
                refreshCacheSize()
            } catch (e: Exception) {
                Log.e("YTLite", "Failed to clean album cache: ${e.message}")
            }
        }
    }

    fun isAlbumSaved(albumId: String, albumTitle: String = ""): Boolean {
        if (_savedAlbums.value.any { it.id == albumId }) return true
        if (albumTitle.isBlank()) return false
        return _savedAlbums.value.any { normalizeAlbumTitle(it.title) == normalizeAlbumTitle(albumTitle) }
    }

    // YouTube can expose the same album under more than one browse-id variant (e.g. an
    // artist-page listing vs. a search result) that resolve to different tracklists/video
    // ids for what a user sees as "the same album" they already saved. isAlbumSaved()
    // already tolerates this via a normalized-title fallback, but any code that needs the
    // *actual saved album's id* (to look up its persisted offline tracklist, for example)
    // needs that same fallback — otherwise a saved+downloaded album opened via a different
    // id variant looks unsaved/undownloaded even though it's fully available offline.
    // Returns the id under which the album is actually saved, or null if it isn't saved.
    fun findSavedAlbumId(albumId: String, albumTitle: String = ""): String? {
        _savedAlbums.value.firstOrNull { it.id == albumId }?.let { return it.id }
        if (albumTitle.isBlank()) return null
        return _savedAlbums.value.firstOrNull {
            normalizeAlbumTitle(it.title) == normalizeAlbumTitle(albumTitle)
        }?.id
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Cache helpers
    // ─────────────────────────────────────────────────────────────────────────

    fun refreshCacheSize() {
        _cacheSize.value = CacheManager.getCacheSizeString(getApplication())
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Settings
    // ─────────────────────────────────────────────────────────────────────────


    fun toggleHaptics() {
        _hapticsEnabled.value = !_hapticsEnabled.value
        prefs.edit().putBoolean("haptics_enabled", _hapticsEnabled.value).apply()
    }

    fun toggleLogs() {
        _logsEnabled.value = !_logsEnabled.value
        prefs.edit().putBoolean("logs_enabled", _logsEnabled.value).apply()
    }

    // ── Tempo / Pitch ────────────────────────────────────────────────────

    private fun pitchSemitonesToRatio(semitones: Int): Float =
        Math.pow(2.0, semitones / 12.0).toFloat()

    /** Applies (speed, pitch) to the live player and refreshes the dialog-facing state. */
    private fun applyTempoPitch(speed: Float, pitchSemitones: Int) {
        _currentSpeed.value = speed
        _currentPitch.value = pitchSemitones
        controller?.playbackParameters = PlaybackParameters(speed, pitchSemitonesToRatio(pitchSemitones))
    }

    /** Call whenever the current song changes (or the controller first connects) to load
     *  whichever speed/pitch applies — global, this song's saved value, or the 1.0x/0 default. */
    private fun syncTempoPitchForCurrentSong() {
        val speed: Float
        val pitch: Int
        if (_tempoPitchApplyToAll.value) {
            speed = _globalSpeed.value
            pitch = _globalPitch.value
        } else {
            val saved = _currentSong.value?.id?.let { _perSongTempoPitch.value[it] }
            speed = saved?.first ?: 1.0f
            pitch = saved?.second ?: 0
        }
        applyTempoPitch(speed, pitch)
    }

    fun setTempoSpeed(speed: Float) {
        val clamped = speed.coerceIn(TEMPO_MIN, TEMPO_MAX)
        applyTempoPitch(clamped, _currentPitch.value)
        persistTempoPitch(clamped, _currentPitch.value)
    }

    fun setTempoPitch(pitchSemitones: Int) {
        val clamped = pitchSemitones.coerceIn(PITCH_MIN, PITCH_MAX)
        applyTempoPitch(_currentSpeed.value, clamped)
        persistTempoPitch(_currentSpeed.value, clamped)
    }

    fun resetTempoPitch() {
        applyTempoPitch(1.0f, 0)
        persistTempoPitch(1.0f, 0)
    }

    private fun persistTempoPitch(speed: Float, pitch: Int) {
        if (_tempoPitchApplyToAll.value) {
            _globalSpeed.value = speed
            _globalPitch.value = pitch
            prefs.edit()
                .putFloat("tempo_pitch_global_speed", speed)
                .putInt("tempo_pitch_global_pitch", pitch)
                .apply()
        } else {
            val songId = _currentSong.value?.id ?: return
            val updated = _perSongTempoPitch.value.toMutableMap()
            if (speed == 1.0f && pitch == 0) updated.remove(songId) else updated[songId] = speed to pitch
            _perSongTempoPitch.value = updated
            savePerSongTempoPitch(updated)
        }
    }

    /** Temporary dev-tools-only toggle — see MusicViewModel.tempoPitchApplyToAll. */
    fun toggleTempoPitchApplyToAll() {
        _tempoPitchApplyToAll.value = !_tempoPitchApplyToAll.value
        prefs.edit().putBoolean("tempo_pitch_apply_all", _tempoPitchApplyToAll.value).apply()
        syncTempoPitchForCurrentSong()
    }

    private fun savePerSongTempoPitch(map: Map<String, Pair<Float, Int>>) {
        val obj = JSONObject()
        map.forEach { (songId, pair) ->
            obj.put(songId, JSONObject().apply {
                put("speed", pair.first)
                put("pitch", pair.second)
            })
        }
        prefs.edit().putString("per_song_tempo_pitch", obj.toString()).apply()
    }

    private fun loadPerSongTempoPitch(): Map<String, Pair<Float, Int>> {
        return try {
            val obj = JSONObject(prefs.getString("per_song_tempo_pitch", "{}") ?: "{}")
            obj.keys().asSequence().associateWith { key ->
                val entry = obj.getJSONObject(key)
                entry.getDouble("speed").toFloat() to entry.getInt("pitch")
            }
        } catch (_: Exception) { emptyMap() }
    }

    // Manual recovery for a stale/rotated cipher hash (YouTube periodically rotates
    // player.js) — previously the only fix when playback or downloads got stuck
    // spinning was force-stopping the app from system settings. Guarded against
    // double-taps since a full reset can legitimately take several seconds.
    fun refreshCipherEngine() {
        if (_isRefreshingCipherEngine.value) return
        viewModelScope.launch {
            _isRefreshingCipherEngine.value = true
            val ok = CipherDeobfuscator.forceReset()
            _isRefreshingCipherEngine.value = false
            Toast.makeText(
                getApplication(),
                if (ok) "Playback engine refreshed" else "Refresh failed — try again",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun showUpdatePopup(version: String) { _updatePopupVersion.value = version }
    fun dismissUpdatePopup() { _updatePopupVersion.value = null }
    fun triggerUpdater() { _navigateToUpdater.value = true }
    fun onUpdaterNavigated() { _navigateToUpdater.value = false }

    fun checkForUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            val latest = fetchLatestAppVersion()
            _updateAvailable.value = latest != null && latest != APP_CURRENT_VERSION
        }
    }

    fun fetchHomeHeader() {
        viewModelScope.launch(Dispatchers.IO) {
            MigrationMessageProvider.fetchRemoteMessages(getApplication())
            _homeHeaderReady.value = true
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Loudness backfill
    // ─────────────────────────────────────────────────────────────────────────

    private fun JSONObject.readArtistNames(): List<String> =
        optJSONArray("artistNames")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotBlank() }
        } ?: emptyList()

    private fun JSONObject.readArtistIds(): List<String?> =
        optJSONArray("artistIds")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it, "").ifBlank { null } }
        } ?: emptyList()

    /**
     * One-time pass (flag: needs_loudness_backfill) that looks up YouTube's loudness for songs
     * that were downloaded before it was recorded, so volume normalisation also works for them
     * (streamed songs pick it up on their own the first time they play, and new downloads record
     * it as they go). If nothing needs looking up the flag is cleared silently with no toasts.
     * If nothing at all could be resolved (most likely offline) the flag stays set and it retries
     * next launch.
     */
    fun runLoudnessBackfillIfNeeded() {
        if (!prefs.getBoolean("needs_loudness_backfill", true)) return
        if (loudnessBackfillJob?.isActive == true) return
        loudnessBackfillJob = viewModelScope.launch(Dispatchers.IO) {
            delay(4000) // let startup settle before doing network work
            val app = getApplication<Application>()

            val missing = CacheManager.getCacheDir(app).listFiles()
                ?.filter { it.isFile && it.extension == "m4a" && it.length() > 0 }
                ?.map { it.nameWithoutExtension }
                ?.filter { !LoudnessStore.isKnown(app, it) }
                ?: emptyList()

            if (missing.isEmpty()) {
                prefs.edit().putBoolean("needs_loudness_backfill", false).apply()
                return@launch
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(app, "Optimising metadata, please wait a while", Toast.LENGTH_LONG).show()
            }

            val sem = Semaphore(4)
            val results = coroutineScope {
                missing.map { id ->
                    async { sem.withPermit { id to Innertube.fetchLoudnessDb(id) } }
                }.map { it.await() }
            }

            var resolved = 0
            results.forEach { (id, r) ->
                when (r) {
                    is Innertube.LoudnessLookup.Found -> { LoudnessStore.put(app, id, r.db); resolved++ }
                    is Innertube.LoudnessLookup.Missing -> { LoudnessStore.markMissing(app, id); resolved++ }
                    is Innertube.LoudnessLookup.Failed -> {}
                }
            }

            if (resolved == 0) {
                Log.w("YTLite", "loudness backfill: nothing resolved, will retry next launch")
                return@launch
            }
            // Songs that failed individually stay unknown; they're picked up when they play.
            prefs.edit().putBoolean("needs_loudness_backfill", false).apply()
            withContext(Dispatchers.Main) {
                Toast.makeText(app, "Optimisation complete, enjoy :)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Persistence helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun saveLikedSongs() {
        val arr = JSONArray()
        _likedSongs.value.forEach { song ->
            arr.put(JSONObject().apply {
                put("id", song.id)
                put("title", song.title)
                put("artist", song.artist)
                put("thumbnail", song.thumbnail)
                put("isCached", song.isCached)
                put("cacheFailed", song.cacheFailed)
                put("isExplicit", song.isExplicit)
                put("albumId", song.albumId)
                put("albumTitle", song.albumTitle)
                put("year", song.year)
                put("artistNames", JSONArray(song.artistNames))
                put("artistIds", JSONArray(song.artistIds.map { it ?: "" }))
            })
        }
        prefs.edit().putString("liked_songs", arr.toString()).apply()
    }

    private fun loadLikedSongs(): List<Song> {
        return try {
            val arr = JSONArray(prefs.getString("liked_songs", "[]") ?: "[]")
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val isCached = CacheManager.isCached(getApplication(), id)
                val artistNamesArr = obj.optJSONArray("artistNames")
                val artistNames = if (artistNamesArr != null) {
                    (0 until artistNamesArr.length()).map { artistNamesArr.optString(it, "") }.filter { it.isNotBlank() }
                } else emptyList()
                Song(
                    id = id, title = obj.getString("title"),
                    artist = obj.getString("artist"), thumbnail = obj.getString("thumbnail"),
                    isCached = isCached,
                    cacheFailed = if (isCached) false else obj.optBoolean("cacheFailed", false),
                    isExplicit = obj.optBoolean("isExplicit", false),
                    albumId = obj.optString("albumId", ""),
                    albumTitle = obj.optString("albumTitle", ""),
                    year = obj.optString("year", ""),
                    artistNames = artistNames,
                    artistIds = obj.readArtistIds()
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveResolvedAlbumCache() {
        val arr = JSONArray()
        _resolvedAlbumCache.value.values.forEach { album ->
            arr.put(JSONObject().apply {
                put("id", album.id)
                put("title", album.title)
                put("artist", album.artist)
                put("thumbnail", album.thumbnail)
                put("year", album.year)
            })
        }
        prefs.edit().putString("resolved_album_cache", arr.toString()).apply()
    }

    private fun loadResolvedAlbumCache(): Map<String, Album> {
        return try {
            val arr = JSONArray(prefs.getString("resolved_album_cache", "[]") ?: "[]")
            (0 until arr.length()).associate { i ->
                val obj = arr.getJSONObject(i)
                val album = Album(
                    id = obj.getString("id"), title = obj.getString("title"),
                    artist = obj.optString("artist", ""), thumbnail = obj.optString("thumbnail", ""),
                    year = obj.optString("year", "")
                )
                album.id to album
            }
        } catch (_: Exception) { emptyMap() }
    }

    private fun saveSavedAlbums() {
        val arr = JSONArray()
        _savedAlbums.value.forEach { album ->
            arr.put(JSONObject().apply {
                put("id", album.id)
                put("title", album.title)
                put("artist", album.artist)
                put("thumbnail", album.thumbnail)
                put("duration", album.duration)
                put("songCount", album.songCount)
                put("youtubeUrl", album.youtubeUrl)
                put("year", album.year)
                put("isExplicit", album.isExplicit)
            })
        }
        prefs.edit().putString("saved_albums", arr.toString()).apply()
    }

    private fun loadSavedAlbums(): List<Album> {
        return try {
            val arr = JSONArray(prefs.getString("saved_albums", "[]") ?: "[]")
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                Album(
                    id = obj.getString("id"), title = obj.getString("title"),
                    artist = obj.getString("artist"), thumbnail = obj.getString("thumbnail"),
                    duration = obj.optLong("duration", 0L),
                    songCount = obj.optInt("songCount", 0),
                    youtubeUrl = obj.optString("youtubeUrl", ""),
                    year = obj.optString("year", ""),
                    isExplicit = obj.optBoolean("isExplicit", false)
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveSavedAlbumSongs() {
        val root = JSONObject()
        _savedAlbumSongs.value.forEach { (albumId, songs) ->
            val arr = JSONArray()
            songs.forEach { song ->
                arr.put(JSONObject().apply {
                    put("id", song.id)
                    put("title", song.title)
                    put("artist", song.artist)
                    put("thumbnail", song.thumbnail)
                    put("duration", song.duration)
                    put("albumId", song.albumId)
                    put("albumTitle", song.albumTitle)
                    put("isExplicit", song.isExplicit)
                    put("year", song.year)
                    put("artistNames", JSONArray(song.artistNames))
                    put("artistIds", JSONArray(song.artistIds.map { it ?: "" }))
                })
            }
            root.put(albumId, arr)
        }
        prefs.edit().putString("saved_album_songs", root.toString()).apply()
    }

    private fun loadSavedAlbumSongs(): Map<String, List<Song>> {
        return try {
            val root = JSONObject(prefs.getString("saved_album_songs", "{}") ?: "{}")
            val map = mutableMapOf<String, List<Song>>()
            root.keys().forEach { albumId ->
                val arr = root.getJSONArray(albumId)
                val songs = (0 until arr.length()).map { i ->
                    val obj = arr.getJSONObject(i)
                    val artistNamesArr = obj.optJSONArray("artistNames")
                    val artistNames = if (artistNamesArr != null) {
                        (0 until artistNamesArr.length()).map { artistNamesArr.optString(it, "") }.filter { it.isNotBlank() }
                    } else emptyList()
                    Song(
                        id = obj.getString("id"), title = obj.getString("title"),
                        artist = obj.getString("artist"), thumbnail = obj.getString("thumbnail"),
                        duration = obj.optLong("duration", 0L),
                        albumId = obj.optString("albumId", ""),
                        albumTitle = obj.optString("albumTitle", ""),
                        isExplicit = obj.optBoolean("isExplicit", false),
                        year = obj.optString("year", ""),
                        artistNames = artistNames,
                        artistIds = obj.readArtistIds()
                    )
                }
                map[albumId] = songs
            }
            map
        } catch (_: Exception) { emptyMap() }
    }

    fun exportData(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val root = JSONObject()
                val songsArr = JSONArray()
                _likedSongs.value.forEach { song ->
                    songsArr.put(JSONObject().apply {
                        put("id", song.id); put("title", song.title)
                        put("artist", song.artist); put("thumbnail", song.thumbnail)
                        put("artistNames", JSONArray(song.artistNames))
                        put("artistIds", JSONArray(song.artistIds.map { it ?: "" }))
                    })
                }
                val albumsArr = JSONArray()
                _savedAlbums.value.forEach { album ->
                    albumsArr.put(JSONObject().apply {
                        put("id", album.id); put("title", album.title)
                        put("artist", album.artist); put("thumbnail", album.thumbnail)
                        put("duration", album.duration); put("songCount", album.songCount)
                        put("youtubeUrl", album.youtubeUrl); put("year", album.year)
                        put("isExplicit", album.isExplicit)
                    })
                }
                val playlistsArr = JSONArray()
                withContext(Dispatchers.IO) {
                    playlistDao.getPlaylists().forEach { playlist ->
                        val playlistSongs = playlistDao.getPlaylistSongs(playlist.id)
                        val playlistSongsArr = JSONArray()
                        playlistSongs.forEach { song ->
                            playlistSongsArr.put(JSONObject().apply {
                                put("id", song.songId); put("title", song.title)
                                put("artist", song.artist); put("thumbnail", song.thumbnail)
                                put("isExplicit", song.isExplicit); put("albumId", song.albumId)
                                put("duration", song.duration)
                                put("artistNames", JSONArray(Song.decodeArtistNames(song.artistNames)))
                                put("artistIds", JSONArray(Song.decodeArtistIds(song.artistIds).map { it ?: "" }))
                            })
                        }
                        playlistsArr.put(JSONObject().apply {
                            put("id", playlist.id); put("name", playlist.name)
                            put("emoji", playlist.emoji); put("songs", playlistSongsArr)
                        })
                    }
                }
                root.put("liked_songs", songsArr)
                root.put("saved_albums", albumsArr)
                root.put("custom_playlists", playlistsArr)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(root.toString(2).toByteArray())
                }
                Toast.makeText(context, "Exported! :)", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Export failed :( ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun importData(context: Context, uri: Uri) {
        // A backup import would silently diverge from the account, so it is only allowed
        // while signed out (the Settings row is disabled too; this is the backstop).
        if (AccountManager.state.value !is AccountState.LoggedOut) return
        viewModelScope.launch {
            try {
                val text = context.contentResolver
                    .openInputStream(uri)?.bufferedReader()?.readText() ?: return@launch
                val root = JSONObject(text)
                val songs = (0 until root.getJSONArray("liked_songs").length()).map { i ->
                    val obj = root.getJSONArray("liked_songs").getJSONObject(i)
                    Song(
                        id = obj.getString("id"), title = obj.getString("title"),
                        artist = obj.getString("artist"), thumbnail = obj.getString("thumbnail"),
                        isCached = false, cacheFailed = true,
                        artistNames = obj.readArtistNames(), artistIds = obj.readArtistIds()
                    )
                }
                val albums = (0 until root.getJSONArray("saved_albums").length()).map { i ->
                    val obj = root.getJSONArray("saved_albums").getJSONObject(i)
                    Album(
                        id = obj.getString("id"), title = obj.getString("title"),
                        artist = obj.getString("artist"), thumbnail = obj.getString("thumbnail"),
                        duration = obj.optLong("duration", 0L),
                        songCount = obj.optInt("songCount", 0),
                        youtubeUrl = obj.optString("youtubeUrl", ""),
                        isExplicit = obj.optBoolean("isExplicit", false)
                    )
                }

                // Exports from before custom playlists were included won't have this key at
                // all — that also tells us the export predates this version's metadata fixes
                // (multi-artist comma splitting, album title stamping), so flag a one-time
                // refresh the next time the user downloads their library.
                val hasCustomPlaylists = root.has("custom_playlists")
                var importedPlaylistCount = 0
                var importedPlaylistSongCount = 0
                if (hasCustomPlaylists) {
                    withContext(Dispatchers.IO) {
                        val playlistsArr = root.getJSONArray("custom_playlists")
                        for (i in 0 until playlistsArr.length()) {
                            val pObj = playlistsArr.getJSONObject(i)
                            val playlistId = pObj.getString("id")
                            playlistDao.insertPlaylist(
                                PlaylistEntity(
                                    id = playlistId,
                                    name = pObj.getString("name"),
                                    emoji = pObj.optString("emoji", "🎵"),
                                    sortOrder = i
                                )
                            )
                            importedPlaylistCount++
                            val songsArr = pObj.getJSONArray("songs")
                            // Exports list songs top-to-bottom. Stamp strictly increasing addedAt
                            // values so that order is kept (the default timestamp ties within a ms).
                            val importBase = System.currentTimeMillis()
                            for (j in 0 until songsArr.length()) {
                                val sObj = songsArr.getJSONObject(j)
                                playlistDao.insertSong(
                                    PlaylistSongEntity(
                                        playlistId = playlistId,
                                        songId = sObj.getString("id"),
                                        title = sObj.getString("title"),
                                        artist = sObj.getString("artist"),
                                        thumbnail = sObj.getString("thumbnail"),
                                        isExplicit = sObj.optBoolean("isExplicit", false),
                                        albumId = sObj.optString("albumId", ""),
                                        duration = sObj.optLong("duration", 0L),
                                        addedAt = importBase + j,
                                        artistNames = Song.encodeArtistNames(sObj.readArtistNames()),
                                        artistIds = Song.encodeArtistIds(sObj.readArtistIds())
                                    )
                                )
                                importedPlaylistSongCount++
                            }
                        }
                    }
                }

                _likedSongs.value = songs
                _savedAlbums.value = albums
                saveLikedSongs()
                saveSavedAlbums()

                if (!hasCustomPlaylists) {
                    prefs.edit().putBoolean("needs_metadata_refresh", true).apply()
                }

                val summary = buildString {
                    append("Imported :)  ${songs.size} songs, ${albums.size} albums")
                    if (hasCustomPlaylists) append(", $importedPlaylistCount playlists ($importedPlaylistSongCount songs)")
                }
                Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Import failed :( ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun cacheLyricsForSong(song: Song) {
        try {
            if (CacheManager.isLyricsCached(getApplication(), song.id)) return
            
            val resolvedSong = if (song.duration > 0) song
                else com.rkd.audiobasics.api.Innertube.refreshSongMetadata(song)
            val result = LyricsRepository.getLyrics(
                title = resolvedSong.title,
                artist = com.rkd.audiobasics.api.Innertube.splitArtistNames(resolvedSong.artist).firstOrNull() ?: resolvedSong.artist,
                duration = resolvedSong.duration
            ) ?: return
            CacheManager.saveLyrics(getApplication(), song.id, LyricsCache.serialize(result))
        } catch (_: Exception) {}
    }

    override fun onCleared() {
        // Downloads run in viewModelScope, so they end with it.
        DownloadService.update(getApplication<Application>(), null)
        stopProgressTracking()
        syncJob?.cancel()
        cacheAllJob?.cancel()
        sleepTimerJob?.cancel()
        sleepTimerSongWatcherJob?.cancel()
        getApplication<Application>().unregisterComponentCallbacks(systemThemeCallback)
        controller?.removeListener(listener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }

    companion object {
        const val LIKED_PLAYLIST_ID = "__liked__"
        const val SLEEP_TIMER_OFF = 0
        const val SLEEP_TIMER_CUSTOM = 1
        const val SLEEP_TIMER_END_OF_SONG = 2
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val TEMPO_MIN = 0.25f
        const val TEMPO_MAX = 2.0f
        const val TEMPO_STEP = 0.05f
        const val PITCH_MIN = -12
        const val PITCH_MAX = 12
        private const val SEARCH_HISTORY_DELIMITER = "\u001E"
    }
}
