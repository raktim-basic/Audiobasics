package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.animatedRowWeight
import com.rkd.audiobasics.ui.theme.rememberWeightWindow
import com.rkd.audiobasics.ui.theme.trackWeightWindow
import com.rkd.audiobasics.ui.theme.AmoledBlack
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.rkd.audiobasics.api.Innertube
import com.rkd.audiobasics.data.Album
import com.rkd.audiobasics.data.Song
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.ui.theme.animatedPulseWeight
import com.rkd.audiobasics.ui.theme.bodyFontAt
import com.rkd.audiobasics.utils.HapticUtils
import com.rkd.audiobasics.ui.theme.AppShapes

private fun formatAlbumDuration(ms: Long): String {
    if (ms <= 0) return ""
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%02d:%02d:%02d".format(h, m, s)
    else "%02d:%02d".format(m, s)
}

// Upper bounds for the artist-data lookup below, so a slow or failing search can never keep the
// album screen on its loading spinner for long (it just falls back to the string-split names).
private const val MAX_ARTIST_LOOKUPS = 4
private const val ARTIST_LOOKUP_TIMEOUT_MS = 4000L

/**
 * Albums normally arrive with every track's artists already structured (real run boundaries +
 * channel ids), so this does nothing for them — no network calls at all. Tracks that came back
 * WITHOUT that data (typically a single/EP, whose lone track row carries the header's joined
 * credit like "The Weeknd & Kendrick Lamar" instead of separate artist runs) get their artist
 * names/ids from the song's own catalog metadata via refreshSongMetadata.
 *
 * Tracks sharing the exact same credit string share one lookup, and the number of lookups is
 * capped, so even an album full of unresolved tracks costs a handful of calls, not one per track.
 * Only artistNames/artistIds are applied — the display string and everything else on the song is
 * left untouched. If a lookup fails or times out the song is returned unchanged.
 */
private suspend fun resolveMissingArtistData(songs: List<Song>): List<Song> {
    fun lacksArtistLinks(s: Song) = s.artistNames.isEmpty() || s.artistIds.none { it != null }
    fun creditKey(s: Song) = s.artist.trim().lowercase()

    val unresolved = songs.filter { lacksArtistLinks(it) }
    if (unresolved.isEmpty()) return songs

    val representatives = unresolved.distinctBy { creditKey(it) }.take(MAX_ARTIST_LOOKUPS)
    val semaphore = Semaphore(3)
    val resolvedByCredit: Map<String, Song> = withTimeoutOrNull(ARTIST_LOOKUP_TIMEOUT_MS) {
        coroutineScope {
            representatives.map { rep ->
                async { semaphore.withPermit { creditKey(rep) to Innertube.refreshSongMetadata(rep) } }
            }.awaitAll().toMap()
        }
    } ?: emptyMap()

    return songs.map { song ->
        if (!lacksArtistLinks(song)) return@map song
        val fresh = resolvedByCredit[creditKey(song)] ?: return@map song
        if (fresh.artistNames.isEmpty() || fresh.artistIds.none { it != null }) song
        else song.copy(artistNames = fresh.artistNames, artistIds = fresh.artistIds)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumScreen(
    vm: MusicViewModel,
    album: Album,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onNavigateQueue: () -> Unit,
    onNavigateArtist: (String, String?) -> Unit = { _, _ -> },
    onAddTo: (Song) -> Unit = {},
    onNavigateCacheSettings: () -> Unit = {},
    onNavigateAlbum: (Album) -> Unit = {}
) {
    val context = LocalContext.current
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val likedSongs by vm.likedSongs.collectAsState()
    val currentSong by vm.currentSong.collectAsState()

    var enrichedAlbum by remember { mutableStateOf(album) }

    // The same album can show up under a different browse-id variant depending on where it
    // was opened from (e.g. an artist page listing vs. search) — resolve to the id it's
    // actually saved under (falling back to a normalized-title match, same as isAlbumSaved)
    // so a saved+downloaded album is recognized regardless of which variant we were opened with.
    val savedAlbumId by remember(vm.savedAlbums.collectAsState().value, enrichedAlbum) {
        derivedStateOf { vm.findSavedAlbumId(album.id, enrichedAlbum.title) }
    }
    val isSaved = savedAlbumId != null
    // True while a save/unsave of this album is waiting on the account.
    val albumSaveBusy = "album:${enrichedAlbum.id}" in vm.cloudBusy.collectAsState().value

    var albumSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    // Pull-down refresh: bumping the tick re-runs the loads below; the flag drives the indicator.
    var albumRefreshTick by remember { mutableStateOf(0) }
    var isPullRefreshing by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var cacheRefreshTick by remember { mutableStateOf(0) }
    var showShareChoice by remember { mutableStateOf(false) }

    // Wikipedia page for this album; null until found (or if there isn't one), in which case the
    // Wiki item in the header menu is grayed out. Looked up in the background, never blocks the screen.
    var albumWikiUrl by remember(album.id) { mutableStateOf<String?>(null) }
    val wikiTitle = enrichedAlbum.title.ifBlank { album.title }
    val wikiArtistLine = enrichedAlbum.artist.ifBlank { album.artist }
    LaunchedEffect(album.id, wikiTitle, wikiArtistLine) {
        val artists = if (Innertube.isVariousArtists(wikiArtistLine)) emptyList()
        else enrichedAlbum.artistNames.ifEmpty {
            Innertube.splitArtistNames(wikiArtistLine.substringBeforeLast("•").trim())
        }
        albumWikiUrl = Innertube.resolveAlbumWikipediaUrl(wikiTitle, artists)
    }

    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    // The results change as the query changes, so start from the top of them (instant, no animation).
    LaunchedEffect(searchQuery) {
        if (isSearching) listState.scrollToItem(0)
    }

    LaunchedEffect(isSearching) {
        if (isSearching) {
            // Nothing is scrolled: the album hero (item 0) collapses while searching, which
            // puts the sticky header at the top above the keyboard.
            focusRequester.requestFocus()
        }
    }

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF888888)
    val surfaceColor = if (isDarkMode) Color(0xFF1E1E1E) else Color.White
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)

    val savedAlbumSongsMap by vm.savedAlbumSongs.collectAsState()
    val persistedForThisAlbum = savedAlbumId?.let { savedAlbumSongsMap[it] }

    // Other editions of this album (deluxe etc.). Always a live lookup, never cached or
    // persisted — so it simply doesn't appear when offline, even on a saved album.
    var otherVersions by remember { mutableStateOf<List<Album>>(emptyList()) }
    LaunchedEffect(album.id, albumRefreshTick) {
        otherVersions = try {
            com.rkd.audiobasics.api.Innertube.getOtherAlbumVersions(album.id)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
    }

    LaunchedEffect(album.id, savedAlbumId, persistedForThisAlbum != null, albumRefreshTick) {
        val refreshBegan = System.currentTimeMillis()
        // If this album has a persisted offline tracklist — looked up via the resolved saved
        // id, not necessarily the id we were opened with — show it immediately. This is what
        // lets a saved album open fully offline, from any entry point.
        val persisted = savedAlbumId?.let { savedAlbumSongsMap[it] }
        if (persisted != null) {
            albumSongs = persisted.map { it.copy(albumTitle = album.title.ifBlank { it.albumTitle }) }
            isLoading = false
        }

        // Still attempt a live refresh (updates metadata / picks up tracklist changes)
        // unless we already have a persisted copy and there's no network — errors are
        // silently ignored in that case since we already have something to show.
        try {
            if (persisted == null && !isPullRefreshing) isLoading = true
            val (meta, fetchedSongs) = Innertube.getAlbumSongs(
                browseId = album.id,
                fallbackArtist = album.artist,
                caller = "AlbumScreen"
            )
            // Fill in artist names/ids for any track that came back unstructured (singles/EPs)
            // BEFORE showing anything, so the loading spinner covers it and the header never
            // flashes the joined credit. A no-op (no network) for albums that already have it.
            val songs = resolveMissingArtistData(fetchedSongs)
            val isVariousArtists = Innertube.isVariousArtists(meta?.artist ?: album.artist)
            val resolvedArtistNames = if (isVariousArtists) emptyList() else Innertube.commonAlbumArtistNames(songs)
            val resolvedArtistIds = if (isVariousArtists) emptyMap() else Innertube.commonAlbumArtistIds(songs)
            // Innertube.getAlbumSongs fails silently (returns null/empty) rather than
            // throwing on network errors — don't let a failed live refresh clobber a
            // working persisted tracklist with an empty one.
            val resolvedTitle = (meta?.title?.ifBlank { null } ?: album.title)
            // If we're viewing via a different browse-id variant than the one this album was
            // actually saved/downloaded under (savedAlbumId != album.id), the live fetch above
            // was keyed on OUR variant's id and can return a different video-id set for what
            // is nominally "the same" catalog entry — none of those ids would be cached. In
            // that case keep the persisted (correctly cached) tracklist as canonical rather
            // than letting the live fetch's uncached variant clobber it; live metadata (title
            // etc.) below still applies normally.
            val fetchWasForSavedVariant = savedAlbumId == null || savedAlbumId == album.id
            if (fetchWasForSavedVariant && (songs.isNotEmpty() || (persisted == null && albumSongs.isEmpty()))) {
                // Stamp the album's own title directly onto each song — this is what Song
                // Info reads immediately, with no separate browse-id lookup needed.
                albumSongs = songs.map { it.copy(albumTitle = resolvedTitle) }
            } else if (persisted != null) {
                // Live fetch failed, or was for a different unsaved variant — we still have
                // persisted songs shown; make sure they at least carry the most accurate title.
                albumSongs = albumSongs.map { it.copy(albumTitle = resolvedTitle) }
            }
            if (meta != null) {
                enrichedAlbum = album.copy(
                    title = meta.title.ifBlank { album.title },
                    artist = when {
                        isVariousArtists -> "Various Artists"
                        resolvedArtistNames.isNotEmpty() -> resolvedArtistNames.joinToString(" & ")
                        else -> meta.artist.ifBlank { album.artist }
                    },
                    thumbnail = meta.thumbnail.ifBlank { album.thumbnail },
                    year = meta.year.ifBlank { album.year },
                    artistNames = if (isVariousArtists) emptyList()
                        else resolvedArtistNames.ifEmpty { meta.artistNames.ifEmpty { album.artistNames } },
                    artistIds = if (isVariousArtists) emptyMap()
                        else resolvedArtistIds.ifEmpty { meta.artistIds.ifEmpty { album.artistIds } },
                    // An album is explicit if YTM says so, or if even one of its songs is
                    isExplicit = album.isExplicit || meta.isExplicit || albumSongs.any { it.isExplicit }
                )
                // Share this resolved metadata app-wide so Song Info (and anywhere else
                // that looks up album titles by id) benefits immediately, not just this screen.
                if (meta.title.isNotBlank()) {
                    vm.cacheResolvedAlbum(enrichedAlbum)
                    // If this album was saved previously with incomplete metadata (e.g. a
                    // blank title from before this fix), refresh the saved copy too.
                    if (isSaved) vm.refreshSavedAlbumMetadata(enrichedAlbum)
                }
            }
            if (isPullRefreshing) {
                if (songs.isEmpty() && meta == null) {
                    android.widget.Toast.makeText(context, "Couldn't refresh. Nothing was changed.", android.widget.Toast.LENGTH_SHORT).show()
                }
                // An instant (e.g. offline) answer would flash the indicator; let it play.
                val left = 600L - (System.currentTimeMillis() - refreshBegan)
                if (left > 0) kotlinx.coroutines.delay(left)
            }
        } catch (e: Exception) {
            android.util.Log.e("AlbumScreen", "Failed to load: ${e.message}")
            // Network failed — fall back to whatever we have persisted, if anything.
            if (persisted != null) {
                albumSongs = persisted.map { it.copy(albumTitle = album.title.ifBlank { it.albumTitle }) }
            }
        } finally {
            isLoading = false
            isPullRefreshing = false
        }
    }

    val filteredSongs = remember(albumSongs, searchQuery) {
        if (searchQuery.isBlank()) albumSongs
        else albumSongs.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                    it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    val cacheProgress by vm.cacheProgress.collectAsState()
    val cachingSongIds by vm.cachingSongIds.collectAsState()
    LaunchedEffect(cacheProgress) {
        if (cacheProgress == null) cacheRefreshTick++
    }

    // Stream-only mode: nothing is downloaded, so nothing counts as "not downloaded".
    val streamOnly = LocalStreamOnly.current
    val uncachedInAlbumCount = remember(albumSongs, cacheRefreshTick, isSaved, cachingSongIds, streamOnly) {
        if (!isSaved || streamOnly) 0
        else albumSongs.count { !com.rkd.audiobasics.cache.CacheManager.isCached(context, it.id) }
    }
    val isAlbumCaching = remember(albumSongs, cachingSongIds) {
        albumSongs.any { it.id in cachingSongIds }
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
                contextLabel = "(ALBUM)",
                isSearching = isSearching,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                searchPlaceholder = "Search in album...",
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
            if (isLoading) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = Color.Red)
                }
            } else {
                RefreshBox(
                    isRefreshing = isPullRefreshing,
                    onRefresh = {
                        isPullRefreshing = true
                        albumRefreshTick++
                    },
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
                                modifier = Modifier.fillMaxWidth().background(bgColor),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Spacer(Modifier.height(24.dp))
                                AsyncImage(
                                    model = enrichedAlbum.thumbnail.ifBlank { album.thumbnail },
                                    contentDescription = null,
                                    modifier = Modifier
                                        .fillMaxWidth(0.75f)
                                        .aspectRatio(1f)
                                        .clip(AppShapes.Medium),
                                    contentScale = ContentScale.Crop
                                )
                                Spacer(Modifier.height(12.dp))

                                // Clickable artists (red, underlined) — use the album's own structured
                                // artistNames (real run boundaries from the response) rather than
                                // re-splitting the joined display string, which can't tell a genuine
                                // "Name A, Name B" separator comma apart from a comma that's part of a
                                // single artist's own name (e.g. "¥$, Kanye West" vs "Tyler, The
                                // Creator") and would silently re-merge names that are already correct.
                                val artistList = enrichedAlbum.artistNames.ifEmpty {
                                    val displayedArtist = enrichedAlbum.artist.substringBeforeLast("•").trim()
                                    com.rkd.audiobasics.api.Innertube.splitArtistNames(displayedArtist)
                                }

                                // FlowRow (not Row) so that when there are many artists, extra names
                                // wrap onto new lines instead of each getting squeezed into whatever
                                // horizontal space is left by earlier siblings — a plain Row shrinks
                                // later children's available width instead of wrapping the whole
                                // group, which on a long artist list forced individual names into a
                                // near-zero-width column, wrapping letter-by-letter down the screen.
                                val albumIsExplicit = enrichedAlbum.isExplicit || albumSongs.any { it.isExplicit }
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    if (albumIsExplicit) {
                                        ExplicitBadge(isDarkMode, Modifier.align(Alignment.CenterVertically))
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    if (Innertube.isVariousArtists(enrichedAlbum.artist)) {
                                        // Compilation: plain text, not a link — there's no single
                                        // artist page to open.
                                        Text(
                                            text = "Various artists",
                                            fontFamily = BodyFont,
                                            fontSize = 14.sp,
                                            color = textColor
                                        )
                                    } else artistList.forEachIndexed { i, artist ->
                                        Text(
                                            text = buildAnnotatedString {
                                                withStyle(SpanStyle(
                                                    color = Color.Red,
                                                    textDecoration = TextDecoration.Underline
                                                )) { append(artist) }
                                            },
                                            fontFamily = BodyFont,
                                            fontSize = 14.sp,
                                            modifier = Modifier.clickable {
                                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                onNavigateArtist(artist, enrichedAlbum.artistIds[artist])
                                            }
                                        )
                                        if (i < artistList.lastIndex) {
                                            Text(", ", fontFamily = BodyFont, fontSize = 14.sp, color = subTextColor)
                                        }
                                    }
                                }

                                if (albumSongs.isNotEmpty()) {
                                    val totalDuration = albumSongs.sumOf { it.duration }
                                    val durationText = formatAlbumDuration(totalDuration)
                                    val yearStr = enrichedAlbum.year.ifBlank { "" }
                                    val detailsText = buildString {
                                        if (durationText.isNotBlank()) append("$durationText • ")
                                        append("${albumSongs.size} tracks")
                                        if (yearStr.isNotBlank()) append(" • $yearStr")
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = detailsText,
                                        fontFamily = BodyFont,
                                        fontSize = 13.sp,
                                        color = subTextColor,
                                        textAlign = TextAlign.Center
                                    )
                                }

                                Spacer(Modifier.height(16.dp))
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
                                var titleOverflowed by remember { mutableStateOf(false) }
                                var titleExpanded by remember { mutableStateOf(false) }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 8.dp)
                                        .clickable(enabled = titleOverflowed || titleExpanded) {
                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                            titleExpanded = !titleExpanded
                                        },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = enrichedAlbum.title.ifBlank { album.title },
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

                                        // More: Share, Wiki
                                        val moreOverlay = LocalMorphOverlay.current
                                        val moreMenuAnchor = rememberMorphAnchor()
                                        IconButton(
                                            onClick = {
                                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                moreOverlay.show(anchor = moreMenuAnchor.bounds(), placement = MorphPlacement.Anchored) { close ->
                                                    MorphMenuColumn {
                                                        MorphMenuItem(
                                                            text = "Share",
                                                            onClick = {
                                                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                                close()
                                                                if (com.rkd.audiobasics.utils.AudiobasicsLinks.isYoutubeShareOptionEnabled(context)) {
                                                                    showShareChoice = true
                                                                } else {
                                                                    com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                                                                        context,
                                                                        com.rkd.audiobasics.utils.AudiobasicsLinks.albumLink(
                                                                            album.id, enrichedAlbum.title, enrichedAlbum.thumbnail, enrichedAlbum.year
                                                                        ),
                                                                        "Share album"
                                                                    )
                                                                }
                                                            }
                                                        )
                                                        // Grayed out until a Wikipedia page is found (and for good if none exists).
                                                        MorphMenuItem(
                                                            text = "Wiki",
                                                            leadingIcon = Icons.Default.Info,
                                                            enabled = albumWikiUrl != null,
                                                            onClick = {
                                                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                                close()
                                                                albumWikiUrl?.let { wiki ->
                                                                    try {
                                                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(wiki)))
                                                                    } catch (_: Exception) {
                                                                        Toast.makeText(context, "Couldn't open Wikipedia", Toast.LENGTH_SHORT).show()
                                                                    }
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                            },
                                            modifier = Modifier.morphAnchor(moreMenuAnchor)
                                        ) {
                                            Icon(Icons.Default.MoreVert, contentDescription = "More", tint = textColor, modifier = Modifier.size(22.dp))
                                        }

                                    // Save/unsave
                                    IconButton(
                                        enabled = !albumSaveBusy,
                                        onClick = {
                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                            if (isSaved) vm.unsaveAlbum(enrichedAlbum) else vm.saveAlbum(enrichedAlbum)
                                        }
                                    ) {
                                        if (albumSaveBusy) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(20.dp),
                                                strokeWidth = 2.dp,
                                                color = textColor
                                            )
                                        } else {
                                            Icon(
                                                imageVector = if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                                contentDescription = "Save",
                                                tint = textColor,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }

                                    // Play dropdown
                                    val overlay = LocalMorphOverlay.current
                                    val playMenuAnchor = rememberMorphAnchor()
                                    IconButton(
                                        onClick = {
                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                            if (albumSongs.size == 1) {
                                                // One track (single): nothing to choose between, so just
                                                // play it — same call as tapping its row.
                                                vm.playWithQueue(albumSongs.first(), albumSongs)
                                            } else overlay.show(anchor = playMenuAnchor.bounds(), placement = MorphPlacement.Anchored) { close ->
                                                MorphMenuColumn {
                                                    MorphMenuItem(
                                                        text = "Play all",
                                                        onClick = {
                                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                            close()
                                                            if (albumSongs.isNotEmpty()) vm.playWithQueue(albumSongs.first(), albumSongs)
                                                        }
                                                    )
                                                    MorphMenuItem(
                                                        text = "Shuffle",
                                                        onClick = {
                                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                            close()
                                                            if (albumSongs.isNotEmpty()) {
                                                                val shuffled = albumSongs.shuffled()
                                                                vm.playWithQueue(shuffled.first(), shuffled)
                                                            }
                                                        }
                                                    )
                                                    MorphMenuItem(
                                                        text = "Play next",
                                                        onClick = {
                                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                            close()
                                                            albumSongs.forEach { vm.playNext(it) }
                                                        }
                                                    )
                                                    MorphMenuItem(
                                                        text = "Add to queue",
                                                        onClick = {
                                                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                            close()
                                                            albumSongs.forEach { vm.addToQueue(it) }
                                                        }
                                                    )
                                                }
                                            }
                                        },
                                        modifier = Modifier.morphAnchor(playMenuAnchor)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = textColor, modifier = Modifier.size(26.dp))
                                    }
                                    } // end if (!titleExpanded)
                                }

                                if (uncachedInAlbumCount > 0) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (isAlbumCaching) "Downloading songs. "
                                                   else "This album isn't available offline. ",
                                            fontFamily = BodyFont,
                                            fontSize = 13.sp,
                                            color = Color.Gray
                                        )
                                        Text(
                                            text = if (isAlbumCaching) "See progress" else "Download now?",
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
                                }

                                DashedDivider(
                                    modifier = Modifier.fillMaxWidth(),
                                    isDarkMode = isDarkMode,
                                    scrollProgress = scrollProgress.value
                                )
                            }
                        }

                        if (filteredSongs.isEmpty()) {
                            item {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(top = 80.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (searchQuery.isBlank()) "No songs found" else "No results",
                                        fontFamily = BodyFont,
                                        color = Color.Gray,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(filteredSongs) { index, song ->
                                val isLiked = likedSongs.any { it.id == song.id }
                                val isPlaying = currentSong?.id == song.id
                                val thisSongCaching = song.id in cachingSongIds
                                val songIsCached = remember(song.id, cacheRefreshTick, isSaved, thisSongCaching, streamOnly) {
                                    !isSaved || streamOnly || com.rkd.audiobasics.cache.CacheManager.isCached(context, song.id)
                                }
                                AlbumSongRow(
                                    trackNumber = index + 1,
                                    song = song,
                                    isDarkMode = isDarkMode,
                                    isLiked = isLiked,
                                    isPlaying = isPlaying,
                                    isCached = songIsCached,
                                    hapticsEnabled = hapticsEnabled,
                                    context = context,
                                    onClick = { vm.playWithQueue(song, albumSongs) },
                                    onAddToQueue = { vm.addToQueue(song) },
                                    onPlayNext = { vm.playNext(song) },
                                    onLike = { vm.toggleLike(song) },
                                    onAddTo = { onAddTo(song) },
                                    onRetryCache = {
                                        vm.retryCacheStandalone(song)
                                        cacheRefreshTick++
                                    },
                                    isCaching = thisSongCaching
                                )
                            }
                        }

                        if (otherVersions.isNotEmpty() && searchQuery.isBlank()) {
                            item {
                                Column(Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 20.dp)) {
                                    Text(
                                        text = "Other versions",
                                        fontFamily = NothingFont,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = Color.Red,
                                        modifier = Modifier.padding(horizontal = 20.dp)
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 20.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        items(otherVersions, key = { it.id }) { version ->
                                            OtherVersionCard(
                                                album = version,
                                                isDarkMode = isDarkMode,
                                                textColor = textColor,
                                                subTextColor = subTextColor,
                                                onClick = {
                                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                                    onNavigateAlbum(version)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }


        }
    }

    if (showShareChoice) {
        ShareChoiceDialog(
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onAudiobasicsLink = {
                com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                    context,
                    com.rkd.audiobasics.utils.AudiobasicsLinks.albumLink(
                        album.id, enrichedAlbum.title, enrichedAlbum.thumbnail, enrichedAlbum.year
                    ),
                    "Share album"
                )
            },
            onYoutubeLink = {
                com.rkd.audiobasics.utils.AudiobasicsLinks.shareText(
                    context,
                    album.youtubeUrl.ifBlank { "https://www.youtube.com/playlist?list=${album.id}" },
                    "Share album"
                )
            },
            onDismiss = { showShareChoice = false }
        )
    }
}

@Composable
fun AlbumSongRow(
    trackNumber: Int,
    song: Song,
    isDarkMode: Boolean,
    isLiked: Boolean,
    isPlaying: Boolean,
    isCached: Boolean,
    hapticsEnabled: Boolean,
    context: android.content.Context,
    onClick: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlayNext: () -> Unit,
    onLike: () -> Unit,
    onAddTo: (() -> Unit)? = null,
    onRetryCache: (() -> Unit)? = null,
    isCaching: Boolean = false
) {
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
    val bgColor = if (isDarkMode) AmoledBlack else Color.White
    val titleColor = if (isPlaying) Color.Red else textColor
    var showBrokenHeartDialog by remember { mutableStateOf(false) }
    var showShareChoice by remember { mutableStateOf(false) }
    var contextMenuOpen by remember { mutableStateOf(false) }

    // "Just played" pulse: the pressed song goes thin and the rest heavy for a moment, then back.
    val playPulse = LocalPlayPulse.current
    val pulsedHere = playPulse.active && playPulse.songId == "song:${song.id}"
    val window = rememberWeightWindow()
    val titleWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, pulseActive = playPulse.active, pulsed = pulsedHere
    )
    val subWeight = animatedRowWeight(
        window, menuOpen = contextMenuOpen, pulseActive = playPulse.active, pulsed = pulsedHere,
        base = 400, menuWeight = 700, pulsedWeight = 200, othersWeight = 650
    )
    val pulseInteraction = rememberPlayPulseInteractionSource("song:${song.id}")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .trackWeightWindow(window)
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
        Text(
            text = trackNumber.toString(),
            fontFamily = NothingFont,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = if (isPlaying) Color.Red else subTextColor,
            modifier = Modifier.width(36.dp),
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            FadeText(
                text = song.title,
                fontFamily = bodyFontAt(titleWeight),
                fontWeight = FontWeight(titleWeight),
                fontSize = 14.sp,
                color = titleColor,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.isExplicit) {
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
        }

        if (!isCached) {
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

        run {
            val overlay = LocalMorphOverlay.current
            val showSongInfo = LocalSongInfo.current
            val menuAnchor = rememberMorphAnchor()

            fun openMenu() {
                contextMenuOpen = true
                overlay.show(
                    anchor = menuAnchor.bounds(),
                    placement = MorphPlacement.Anchored,
                    onDismissRequest = { contextMenuOpen = false }
                ) { close ->
                    MorphMenuColumn {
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
                        if (onAddTo != null) {
                            MorphMenuItem(
                                text = "Add to playlist...",
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    onAddTo()
                                }
                            )
                        } else {
                            MorphMenuItem(
                                text = if (isLiked) "Unlike" else "Like",
                                onClick = {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    close()
                                    onLike()
                                }
                            )
                        }
                        MorphMenuItem(
                            text = "Play next",
                            onClick = {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                close()
                                onPlayNext()
                            }
                        )
                        MorphMenuItem(
                            text = "Add to queue",
                            onClick = {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                close()
                                onAddToQueue()
                            }
                        )
                        MorphMenuItem(
                            text = "Song info",
                            onClick = {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                close()
                                showSongInfo(song)
                            }
                        )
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

    if (showBrokenHeartDialog) {
        BrokenHeartDialog(
            song = song,
            isDarkMode = isDarkMode,
            hapticsEnabled = hapticsEnabled,
            context = context,
            onDismiss = { showBrokenHeartDialog = false },
            onPlayOnline = {
                showBrokenHeartDialog = false
                onClick()
            },
            onRetryCache = {
                showBrokenHeartDialog = false
                onRetryCache?.invoke()
            }
        )
    }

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
}

/** One edition in the "Other versions" row. Just a cover, title and artist — no play button;
 *  you open the album first, then play from there. */
@Composable
private fun OtherVersionCard(
    album: Album,
    isDarkMode: Boolean,
    textColor: Color,
    subTextColor: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(140.dp)
            .clip(AppShapes.Medium)
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = album.thumbnail,
            contentDescription = null,
            modifier = Modifier.size(140.dp).clip(AppShapes.Medium),
            contentScale = ContentScale.Crop
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = album.title,
            fontFamily = BodyFont,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = textColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (album.artist.isNotBlank() || album.isExplicit) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (album.isExplicit) {
                    ExplicitBadge(isDarkMode)
                    Spacer(Modifier.width(5.dp))
                }
                FadeText(
                    text = album.artist,
                    fontFamily = BodyFont,
                    fontSize = 11.sp,
                    color = subTextColor,
                )
            }
        }
    }
}
