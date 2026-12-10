package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.AmoledBlack
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import android.content.Intent
import androidx.activity.result.PickVisualMediaRequest
import com.rkd.audiobasics.wallpaper.FallbackWallpaper
import com.rkd.audiobasics.wallpaper.WallpaperStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rkd.audiobasics.api.Innertube
import com.rkd.audiobasics.api.account.AccountManager
import com.rkd.audiobasics.api.account.AccountState
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.bodyFontAt
import com.rkd.audiobasics.ui.theme.animatedBodyWeight
import com.rkd.audiobasics.ui.theme.animatedSettingWeight
import com.rkd.audiobasics.ui.theme.animatedPulseWeight
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.utils.HapticUtils
import com.rkd.audiobasics.ui.theme.AppShapes

sealed class SettingsPage {
    object Main : SettingsPage()
    object Appearance : SettingsPage()
    object General : SettingsPage()
    // Library now also carries what used to be the standalone "Downloads" (Cache) page —
    // renamed "Library management" in the UI. openCache/openLibrary both route here.
    object Library : SettingsPage()
    object Account : SettingsPage()
    object Login : SettingsPage()
    object DevTools : SettingsPage()
    object EngineInfo : SettingsPage()
}

@Composable
fun SettingsScreen(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    openCache: Boolean = false,
    openLibrary: Boolean = false,
    openLogin: Boolean = false,
    openAccount: Boolean = false,
    onBack: () -> Unit,
    onNavigateUpdater: () -> Unit
) {
    val context = LocalContext.current
    // Opened from the Home screen's sign-in link: back leaves Settings (to Home) rather than
    // stepping through the Settings pages.
    val loginFirst = remember { openLogin }
    // Opened from the Home banner straight onto the Account page: back leaves Settings too.
    val accountFirst = remember { openAccount }
    var currentPage by remember { 
        mutableStateOf<SettingsPage>(
            // Downloads settings live inside the merged Library management page now, so
            // both deep links land there.
            when {
                openLogin -> SettingsPage.Login
                openAccount -> SettingsPage.Account
                openCache || openLibrary -> SettingsPage.Library
                else -> SettingsPage.Main
            }
        ) 
    }
    // Tracked explicitly rather than guessed from targetState (the old code's
    // `if (targetState != Main) push-style else pop-style` got EngineInfo -> DevTools
    // wrong, since DevTools != Main made it look like a forward push even though that's
    // a back navigation) — same fix as the top-level Nav3 setup in MainActivity.kt.
    var isForwardNav by remember { mutableStateOf(true) }
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()

    fun goTo(page: SettingsPage) {
        isForwardNav = true
        currentPage = page
    }

    fun goBack(page: SettingsPage) {
        isForwardNav = false
        currentPage = page
    }

    BackHandler(enabled = currentPage != SettingsPage.Main) {
        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
        when (currentPage) {
            SettingsPage.EngineInfo -> goBack(SettingsPage.DevTools)
            SettingsPage.Login -> if (loginFirst) onBack() else goBack(SettingsPage.Account)
            SettingsPage.Account -> if (loginFirst || accountFirst) onBack() else goBack(SettingsPage.Main)
            else -> goBack(SettingsPage.Main)
        }
    }

    AnimatedContent(
        targetState = currentPage,
        transitionSpec = {
            if (isForwardNav) defaultPushTransform() else defaultPopTransform()
        },
        label = "settings_transition"
    ) { page ->
        when (page) {
            is SettingsPage.Main -> SettingsMainPage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = onBack,
                onNavigateUpdater = onNavigateUpdater,
                onNavigateAppearance = { goTo(SettingsPage.Appearance) },
                onNavigateGeneral = { goTo(SettingsPage.General) },
                onNavigateLibrary = { goTo(SettingsPage.Library) },
                onNavigateDevTools = { goTo(SettingsPage.DevTools) },
                onNavigateAccount = { goTo(SettingsPage.Account) }
            )
            is SettingsPage.Appearance -> AppearancePage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = { goBack(SettingsPage.Main) }
            )
            is SettingsPage.General -> GeneralPage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = { goBack(SettingsPage.Main) }
            )
            is SettingsPage.Library -> LibraryPage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = { goBack(SettingsPage.Main) }
            )
            is SettingsPage.Account -> AccountPage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = { if (loginFirst || accountFirst) onBack() else goBack(SettingsPage.Main) },
                onNavigateLogin = { goTo(SettingsPage.Login) }
            )
            is SettingsPage.Login -> LoginPage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = { if (loginFirst) onBack() else goBack(SettingsPage.Account) },
                onLoggedIn = { goBack(SettingsPage.Account) }
            )
            is SettingsPage.DevTools -> DevToolsPage(
                vm = vm,
                isDarkMode = isDarkMode,
                onBack = { goBack(SettingsPage.Main) },
                onNavigateEngineInfo = { goTo(SettingsPage.EngineInfo) }
            )
            is SettingsPage.EngineInfo -> EngineInfoScreen(
                isDarkMode = isDarkMode,
                onBack = { goBack(SettingsPage.DevTools) }
            )
        }
    }
}

@Composable
private fun SettingsMainPage(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onNavigateUpdater: () -> Unit,
    onNavigateAppearance: () -> Unit,
    onNavigateGeneral: () -> Unit,
    onNavigateLibrary: () -> Unit,
    onNavigateDevTools: () -> Unit,
    onNavigateAccount: () -> Unit
) {
    val context = LocalContext.current
    val accountState by AccountManager.state.collectAsState()
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val logsEnabled by vm.logsEnabled.collectAsState()
    val isRefreshingCipherEngine by vm.isRefreshingCipherEngine.collectAsState()
    val textColor = if (isDarkMode) Color.White else Color.Black
    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)

    val listState = rememberLazyListState()

    FloatingBarHost(
        barAlignment = Alignment.BottomStart,
        listState = listState,
        bar = {
            BackOnlyPill(
                isDarkMode = isDarkMode,
                onBack = onBack,
                hapticsEnabled = hapticsEnabled,
                context = context
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize().background(bodyColor)) {
          Column(modifier = Modifier.fillMaxWidth().background(bgColor)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Settings",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = textColor,
                    modifier = Modifier.weight(1f)
                )
                // Kept together in one Row so the pair shifts as a unit — previously only
                // the dev-tools button had the logs-on offset applied to it individually.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = if (logsEnabled) Modifier.padding(end = 80.dp) else Modifier
                ) {
                    IconButton(
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            vm.refreshCipherEngine()
                        },
                        enabled = !isRefreshingCipherEngine
                    ) {
                        if (isRefreshingCipherEngine) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = textColor
                            )
                        } else {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Refresh playback engine",
                                tint = textColor
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onNavigateDevTools()
                        }
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "Dev tools",
                            tint = textColor
                        )
                    }
                }
            }

            StaticDashedDivider(modifier = Modifier.fillMaxWidth(), isDarkMode = isDarkMode)
          }

            LazyColumn(
                modifier = Modifier.weight(1f),
                state = listState,
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Account",
                        subtitle = when (val acc = accountState) {
                            is AccountState.LoggedOut -> "Sign in to YouTube Music"
                            is AccountState.LoggedIn -> acc.profile.name
                            is AccountState.SessionExpired -> "Session expired. Sign in again"
                        },
                        icon = {
                            Icon(
                                Icons.Default.AccountCircle,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onNavigateAccount()
                        }
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Appearance",
                        subtitle = "Theme and more",
                        icon = {
                            Icon(
                                Icons.Default.Palette,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onNavigateAppearance()
                        }
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "General",
                        subtitle = "The usual settings",
                        icon = {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onNavigateGeneral()
                        }
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Library management",
                        subtitle = "Downloads and backups",
                        icon = {
                            Icon(
                                Icons.Default.LibraryMusic,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onNavigateLibrary()
                        }
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Desk Connect",
                        subtitle = "Coming soon :D",
                        icon = {
                            Icon(
                                Icons.Default.Computer,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            Toast.makeText(context, "Coming soon", Toast.LENGTH_SHORT).show()
                        }
                    )
                }

                item { SettingsDivider(isDarkMode) }

                item {
                    Text(
                        text = "VERSION AND UPDATE",
                        fontFamily = NothingFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = Color.Red,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Updater",
                        subtitle = "Check for updates",
                        icon = {
                            Icon(
                                Icons.Default.ArrowForward,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            onNavigateUpdater()
                        }
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "App Version",
                        subtitle = APP_CURRENT_VERSION,
                        icon = {},
                        onClick = {}
                    )
                }

                item { SettingsDivider(isDarkMode) }

                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 20.dp, bottom = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Audiobasics GitHub",
                            fontFamily = NothingFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = Color(0xFF1565C0),
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier.clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW,
                                        Uri.parse("https://github.com/raktim-basic/Audiobasics"))
                                )
                            }
                        )
                    }
                }

                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Discord server",
                            fontFamily = NothingFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = Color(0xFF1565C0),
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier.clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW,
                                        Uri.parse("https://discord.gg/FaW4jUU5Z"))
                                )
                            }
                        )
                    }
                }
            
            // "Made by" credit (used to live in the bottom bar)
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
        val madeByText = buildAnnotatedString {
                        withStyle(SpanStyle(
                            fontFamily = NothingFont,
                            fontSize = 14.sp,
                            color = textColor
                        )) { append("Made by ") }
                        withStyle(SpanStyle(
                            fontFamily = NothingFont,
                            fontSize = 14.sp,
                            color = Color(0xFF1565C0),
                            textDecoration = TextDecoration.Underline
                        )) { append("raktim-basic") }
                    }
                    Text(
                        text = madeByText,
                        modifier = Modifier.clickable {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/raktim-basic"))
                            )
                        }
                    )
                }
            }
        }


        }
    }
}

@Composable
private fun AppearancePage(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val textColor = if (isDarkMode) Color.White else Color.Black
    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)
    val surfaceColor = if (isDarkMode) AmoledBlack else Color.White
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val themeMode by vm.themeMode.collectAsState()
    val newPlayerDesign by vm.newPlayerDesign.collectAsState()
    val fullscreenPlayer by vm.fullscreenPlayer.collectAsState()
    val autoImmerseEnabled by vm.autoImmerseEnabled.collectAsState()
    val immersiveText by vm.immersiveText.collectAsState()

    val scrollState = rememberScrollState()

    FloatingBarHost(
        barAlignment = Alignment.BottomStart,
        scrollState = scrollState,
        bar = {
            BackOnlyPill(
                isDarkMode = isDarkMode,
                onBack = onBack,
                hapticsEnabled = hapticsEnabled,
                context = context
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize().background(bodyColor)) {
          Column(modifier = Modifier.fillMaxWidth().background(bgColor)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Appearance",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = textColor
                )
            }

            StaticDashedDivider(modifier = Modifier.fillMaxWidth(), isDarkMode = isDarkMode)
          }
            // Everything under the header scrolls, so a small / low-dpi screen can reach every row.
            Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState)) {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Palette,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = "Theme",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = textColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.Medium)
                        .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFE0E0E0)),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    val options = listOf(
                        Triple(MusicViewModel.THEME_SYSTEM, "System", Icons.Default.Palette),
                        Triple(MusicViewModel.THEME_LIGHT, "Light", Icons.Default.LightMode),
                        Triple(MusicViewModel.THEME_DARK, "Dark", Icons.Default.DarkMode)
                    )
                    options.forEach { (mode, label, icon) ->
                        val isSelected = themeMode == mode
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(AppShapes.Medium)
                                .background(if (isSelected) Color.Red else Color.Transparent)
                                .clickable {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    vm.setThemeMode(mode)
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = if (isSelected) Color.White else textColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            val segWeight = animatedBodyWeight(isSelected)
                            Text(
                                text = label,
                                fontFamily = bodyFontAt(segWeight),
                                fontWeight = FontWeight(segWeight),
                                fontSize = 13.sp,
                                color = if (isSelected) Color.White else textColor
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth().height(1.dp)
                    .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFDDDDDD))
            )

            // Feb 22 anniversary easter egg: the picker below stays visible and Dark/Light theme
            // is unaffected, but selecting a player design is disabled for the day (dimmed, and
            // taps show a toast instead of changing anything) — see MusicViewModel.isAnniversaryDay.
            val isAnniversaryDay = vm.isAnniversaryDay
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .alpha(if (isAnniversaryDay) 0.4f else 1f)
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = "Player design",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = textColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.Medium)
                        .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFE0E0E0)),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    // 0 = OG (classic card), 1 = basics (art-first card), 2 = Full (slide-up sheet).
                    // Fullscreen keeps the Classic/New choice stored underneath, so it is a
                    // separate flag rather than a third value of newPlayerDesign.
                    val selectedDesign = if (fullscreenPlayer) 2 else if (newPlayerDesign) 1 else 0
                    val playerDesignOptions = listOf(0 to "OG", 1 to "basics", 2 to "Full")
                    playerDesignOptions.forEach { (value, label) ->
                        val isSelected = selectedDesign == value
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(AppShapes.Medium)
                                .background(if (isSelected) Color.Red else Color.Transparent)
                                .clickable {
                                    if (isAnniversaryDay) {
                                        Toast.makeText(context, "Audiobasics anniversary :D", Toast.LENGTH_SHORT).show()
                                        return@clickable
                                    }
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    when (value) {
                                        0 -> { vm.setFullscreenPlayer(false); vm.setNewPlayerDesign(false) }
                                        1 -> { vm.setFullscreenPlayer(false); vm.setNewPlayerDesign(true) }
                                        else -> vm.setFullscreenPlayer(true)
                                    }
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val segWeight = animatedBodyWeight(isSelected)
                            Text(
                                text = label,
                                fontFamily = bodyFontAt(segWeight),
                                fontWeight = FontWeight(segWeight),
                                fontSize = 13.sp,
                                color = if (isSelected) Color.White else textColor
                            )
                        }
                    }
                }
            }

            // Auto-immerse: only meaningful for the new player design, so it's greyed out
            // (disabled, dimmed) whenever Classic or Fullscreen is selected above, or on the Feb 22 anniversary
            // (when the player is force-classic'd regardless of the stored preference) — rather
            // than hidden, which keeps its position stable and hints at the dependency.
            val autoImmerseRowAlpha = if (newPlayerDesign && !fullscreenPlayer && !isAnniversaryDay) 1f else 0.4f
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .alpha(autoImmerseRowAlpha)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val settingWeight = animatedSettingWeight(autoImmerseEnabled)
                    Text(
                        text = "Auto-immerse",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 15.sp,
                        color = textColor
                    )
                    Text(
                        text = "Hide controls automatically",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 12.sp,
                        color = if (isDarkMode) Color(0xFF888888) else Color(0xFF666666)
                    )
                }
                Switch(
                    checked = autoImmerseEnabled,
                    enabled = newPlayerDesign && !fullscreenPlayer && !isAnniversaryDay,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.setAutoImmerseEnabled(it)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.TextFields,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val settingWeight = animatedSettingWeight(immersiveText)
                    Text(
                        text = "Immersive text",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 15.sp,
                        color = textColor
                    )
                    Text(
                        text = "Change weight on taps and long presses",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 12.sp,
                        color = if (isDarkMode) Color(0xFF888888) else Color(0xFF666666)
                    )
                }
                Switch(
                    checked = immersiveText,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.setImmersiveText(it)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Spacer(Modifier.weight(1f))


            }
        }
    }
}

@Composable
private fun GeneralPage(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val textColor = if (isDarkMode) Color.White else Color.Black
    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)
    val surfaceColor = if (isDarkMode) AmoledBlack else Color.White
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val tempoPitchApplyToAll by vm.tempoPitchApplyToAll.collectAsState()
    val shareYoutubeLinkEnabled by vm.shareYoutubeLinkEnabled.collectAsState()
    val audioQuality by vm.audioQuality.collectAsState()
    val loudnessNormalization by vm.loudnessNormalization.collectAsState()
    val streamOnly by vm.streamOnly.collectAsState()
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
    var showStreamOnlyChoice by remember { mutableStateOf(false) }

    // Turning Stream-only on asks what to do with the downloads already on the device.
    if (showStreamOnlyChoice) {
        MorphAlertDialog(
            onDismissRequest = { showStreamOnlyChoice = false },
            isDarkMode = isDarkMode,
            title = {
                Text(
                    text = "Stream-only mode",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = textColor
                )
            },
            text = {
                Text(
                    text = "Songs will play over the internet and nothing new gets downloaded. " +
                        "What should happen to the songs you've already downloaded? " +
                        "Your library stays as it is either way.",
                    fontFamily = bodyFontAt(if (streamOnly) 400 else 200),
                    fontSize = 14.sp,
                    color = subTextColor
                )
            },
            confirmButton = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AppShapes.Medium)
                            .background(Color.Red)
                            .clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                showStreamOnlyChoice = false
                                vm.setStreamOnly(true, clearDownloads = true)
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Clear downloads (keep the library)",
                            fontFamily = bodyFontAt(if (streamOnly) 400 else 200),
                            fontWeight = FontWeight(if (streamOnly) 400 else 200),
                            color = Color.White
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AppShapes.Medium)
                            .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFE0E0E0))
                            .clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                showStreamOnlyChoice = false
                                vm.setStreamOnly(true, clearDownloads = false)
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Stop downloading more",
                            fontFamily = BodyFont,
                            fontWeight = FontWeight(if (streamOnly) 400 else 200),
                            color = textColor
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AppShapes.Medium)
                            .clickable {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                showStreamOnlyChoice = false
                            }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Cancel", fontFamily = BodyFont, color = Color.Gray)
                    }
                }
            }
        )
    }

    val scrollState = rememberScrollState()

    FloatingBarHost(
        barAlignment = Alignment.BottomStart,
        scrollState = scrollState,
        bar = {
            BackOnlyPill(
                isDarkMode = isDarkMode,
                onBack = onBack,
                hapticsEnabled = hapticsEnabled,
                context = context
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize().background(bodyColor)) {
          Column(modifier = Modifier.fillMaxWidth().background(bgColor)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "General",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = textColor
                )
            }

            StaticDashedDivider(modifier = Modifier.fillMaxWidth(), isDarkMode = isDarkMode)
          }
            // Everything under the header scrolls, so a small / low-dpi screen can reach every row.
            Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState)) {

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.PhoneAndroid,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                val settingWeight = animatedSettingWeight(hapticsEnabled)
                Text(
                    text = "Haptic feedback (vibration)",
                    fontFamily = bodyFontAt(settingWeight),
                    fontWeight = FontWeight(settingWeight),
                    fontSize = 15.sp,
                    color = textColor,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = hapticsEnabled,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.toggleHaptics()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Speed,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val settingWeight = animatedSettingWeight(tempoPitchApplyToAll)
                    Text(
                        text = "Tempo/Pitch applies to all songs",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 15.sp,
                        color = textColor
                    )
                    Text(
                        text = "Apply the set tempo/pitch to all songs",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 12.sp,
                        color = textColor.copy(alpha = 0.6f)
                    )
                }
                Switch(
                    checked = tempoPitchApplyToAll,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.toggleTempoPitchApplyToAll()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Share,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val settingWeight = animatedSettingWeight(shareYoutubeLinkEnabled)
                    Text(
                        text = "Show YouTube Link option on share",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 15.sp,
                        color = textColor
                    )
                    Text(
                        text = "Show option to share Youtube links on share alongside Audiobasics link",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 12.sp,
                        color = textColor.copy(alpha = 0.6f)
                    )
                }
                Switch(
                    checked = shareYoutubeLinkEnabled,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.toggleShareYoutubeLinkEnabled()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.VolumeUp,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val settingWeight = animatedSettingWeight(loudnessNormalization)
                    Text(
                        text = "Loudness normalisation",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 15.sp,
                        color = textColor
                    )
                    Text(
                        text = "Turns down songs that are mastered louder, so volume stays even between songs",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 12.sp,
                        color = textColor.copy(alpha = 0.6f)
                    )
                }
                Switch(
                    checked = loudnessNormalization,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.toggleLoudnessNormalization()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Cloud,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val settingWeight = animatedSettingWeight(streamOnly)
                    Text(
                        text = "Stream-only mode",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 15.sp,
                        color = textColor
                    )
                    Text(
                        text = "Don't download songs, play everything over the internet",
                        fontFamily = bodyFontAt(settingWeight),
                        fontWeight = FontWeight(settingWeight),
                        fontSize = 12.sp,
                        color = textColor.copy(alpha = 0.6f)
                    )
                }
                Switch(
                    checked = streamOnly,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        if (streamOnly) vm.setStreamOnly(false) else showStreamOnlyChoice = true
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Spacer(Modifier.height(24.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = "Audio quality",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = textColor,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.Medium)
                        .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFE0E0E0)),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    val options = listOf(
                        Triple(Innertube.AUDIO_QUALITY_AUTO, "Auto", Icons.Default.AutoAwesome),
                        Triple(Innertube.AUDIO_QUALITY_HIGH, "High", Icons.Default.Hd),
                        Triple(Innertube.AUDIO_QUALITY_BASIC, "Basic", Icons.Default.SignalCellularAlt)
                    )
                    options.forEach { (mode, label, icon) ->
                        val isSelected = audioQuality == mode
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(AppShapes.Medium)
                                .background(if (isSelected) Color.Red else Color.Transparent)
                                .clickable {
                                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                    vm.setAudioQuality(mode)
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = if (isSelected) Color.White else textColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            val segWeight = animatedBodyWeight(isSelected)
                            Text(
                                text = label,
                                fontFamily = bodyFontAt(segWeight),
                                fontWeight = FontWeight(segWeight),
                                fontSize = 13.sp,
                                color = if (isSelected) Color.White else textColor
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Auto adjusts quality depending on the network and speed.",
                    fontSize = 12.sp,
                    color = textColor.copy(alpha = 0.6f)
                )
            }

            Spacer(Modifier.weight(1f))


            }
        }
    }
}

@Composable
private fun LibraryPage(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val cacheSize by vm.cacheSize.collectAsState()
    val cacheProgress by vm.cacheProgress.collectAsState()
    val streamOnly by vm.streamOnly.collectAsState()
    val textColor = if (isDarkMode) Color.White else Color.Black
    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)
    val surfaceColor = if (isDarkMode) AmoledBlack else Color.White
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)

    var showImportWarning by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<android.net.Uri?>(null) }
    // Restoring a backup while an account is linked would silently diverge from it, so it is
    // only available when signed out. Export always works.
    val signedIn = AccountManager.state.collectAsState().value !is AccountState.LoggedOut

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let { vm.exportData(context, it) } }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            pendingImportUri = it
            showImportWarning = true
        }
    }

    if (showImportWarning) {
        MorphAlertDialog(
            onDismissRequest = {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                showImportWarning = false
            },
            isDarkMode = isDarkMode,
            title = {
                Text(
                    text = "Import Warning",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = textColor
                )
            },
            text = {
                Text(
                    text = "This will replace your current liked songs and saved albums. All your previous library will be gone forever              :(  Are you sure?",
                    fontFamily = BodyFont,
                    fontSize = 14.sp,
                    color = subTextColor
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    showImportWarning = false
                }) {
                    Text("Cancel", fontFamily = BodyFont, color = Color.Gray)
                }
            },
            confirmButton = {
                Box(
                    modifier = Modifier
                        .clip(AppShapes.Medium)
                        .background(Color.Red)
                        .clickable {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            showImportWarning = false
                            pendingImportUri?.let { vm.importData(context, it) }
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                ) {
                    Text(
                        "Import",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        )
    }

    val listState = rememberLazyListState()

    FloatingBarHost(
        barAlignment = Alignment.BottomStart,
        listState = listState,
        bar = {
            BackOnlyPill(
                isDarkMode = isDarkMode,
                onBack = onBack,
                hapticsEnabled = hapticsEnabled,
                context = context
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize().background(bodyColor)) {
          Column(modifier = Modifier.fillMaxWidth().background(bgColor)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Library management",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = textColor
                )
            }

            StaticDashedDivider(modifier = Modifier.fillMaxWidth(), isDarkMode = isDarkMode)
          }

            LazyColumn(
                modifier = Modifier.weight(1f),
                state = listState,
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                // Downloads (formerly the standalone "Downloads" settings page)
                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Download Size",
                        subtitle = if (cacheSize.isBlank()) "No downloads" else cacheSize,
                        icon = {},
                        onClick = {}
                    )
                }

                // Nothing downloads in Stream-only mode, so there's nothing to "Download All".
                if (!streamOnly) item {
                    val isCurrentlyCaching = cacheProgress != null

                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Download All",
                        subtitle = when {
                            isCurrentlyCaching -> {
                                val (done, total) = cacheProgress!!
                                val percent = if (total > 0)
                                    ((done.toFloat() / total.toFloat()) * 100).toInt() else 0
                                "Downloading... $done / $total ($percent%)"
                            }
                            else -> "Download every song in your library"
                        },
                        icon = {
                            if (isCurrentlyCaching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.Red
                                )
                            } else {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = null,
                                    tint = textColor,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        },
                        onClick = {
                            if (!isCurrentlyCaching) {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                vm.cacheAllLibrary()
                            }
                        }
                    )

                    if (isCurrentlyCaching) {
                        val (done, total) = cacheProgress!!
                        val progress = if (total > 0) done.toFloat() / total.toFloat() else 0f
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 4.dp),
                            color = Color.Red,
                            trackColor = if (isDarkMode) Color(0xFF333333) else Color(0xFFE0E0E0)
                        )
                        Text(
                            text = "Starting the download.. do not close the app",
                            fontFamily = BodyFont,
                            fontSize = 12.sp,
                            color = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 2.dp)
                        )
                    }
                }

                item { Spacer(Modifier.height(20.dp)) }
                item { SettingsDivider(isDarkMode) }
                item { Spacer(Modifier.height(4.dp)) }

                // Export / import (originally this page's own content)
                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Export Library",
                        subtitle = "Create a backup file of your library",
                        icon = {
                            Icon(
                                Icons.Default.Upload,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                            exportLauncher.launch("audiobasics_backup.json")
                        }
                    )
                }

                item {
                    SettingsRow(
                        isDarkMode = isDarkMode,
                        title = "Import Library",
                        subtitle = if (signedIn) "Log out to import a backup" else "Import a backup file of your library",
                        icon = {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        onClick = {
                            if (!signedIn) {
                                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                                importLauncher.launch(arrayOf("application/json"))
                            }
                        }
                    )
                }
            }


        }
    }
}

@Composable
fun SettingsRow(
    isDarkMode: Boolean,
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
    val bgColor = if (isDarkMode) AmoledBlack else Color.White
    val pulseId = "setting:$title"
    val playPulse = LocalPlayPulse.current
    val pulsedHere = playPulse.active && playPulse.songId == pulseId
    val titleWeight = animatedPulseWeight(pulsedHere, playPulse.active)
    val pulseInteraction = rememberPlayPulseInteractionSource(pulseId)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .clickable(interactionSource = pulseInteraction, indication = LocalIndication.current, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = bodyFontAt(titleWeight),
                fontWeight = FontWeight(titleWeight),
                fontSize = 15.sp,
                color = textColor
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontFamily = BodyFont,
                    fontSize = 12.sp,
                    color = subTextColor
                )
            }
        }
    }
}

@Composable
fun SettingsDivider(isDarkMode: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFEEEEEE))
    )
}


@Composable
private fun DevToolsPage(
    vm: MusicViewModel,
    isDarkMode: Boolean,
    onBack: () -> Unit,
    onNavigateEngineInfo: () -> Unit
) {
    val context = LocalContext.current
    val hapticsEnabled by vm.hapticsEnabled.collectAsState()
    val logsEnabled by vm.logsEnabled.collectAsState()
    val textColor = if (isDarkMode) Color.White else Color.Black
    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val barColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFE8E8E8)
    val surfaceColor = if (isDarkMode) AmoledBlack else Color.White

    val scrollState = rememberScrollState()

    FloatingBarHost(
        barAlignment = Alignment.BottomStart,
        scrollState = scrollState,
        bar = {
            BackOnlyPill(
                isDarkMode = isDarkMode,
                onBack = onBack,
                hapticsEnabled = hapticsEnabled,
                context = context
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize().background(bodyColor)) {
          Column(modifier = Modifier.fillMaxWidth().background(bgColor)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Dev tools",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    color = textColor
                )
            }

            StaticDashedDivider(modifier = Modifier.fillMaxWidth(), isDarkMode = isDarkMode)
          }
            // Everything under the header scrolls, so a small / low-dpi screen can reach every row.
            Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState)) {

            SettingsRow(
                isDarkMode = isDarkMode,
                title = "Engine info",
                subtitle = "Extractor and Innertube versions",
                icon = {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    onNavigateEngineInfo()
                }
            )

            SyncPreviewRow(vm = vm, isDarkMode = isDarkMode, hapticsEnabled = hapticsEnabled)

            // Lock screen album art wallpaper: opens the live wallpaper picker, and shows whether
            // Audiobasics is currently the lock screen wallpaper (re-checked every time the app resumes).
            var wallpaperActive by remember { mutableStateOf(WallpaperStatus.isActive(context)) }
            DisposableEffect(context) {
                val owner = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                    .filterIsInstance<LifecycleOwner>().firstOrNull()
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) wallpaperActive = WallpaperStatus.refresh(context)
                }
                owner?.lifecycle?.addObserver(observer)
                onDispose { owner?.lifecycle?.removeObserver(observer) }
            }
            SettingsRow(
                isDarkMode = isDarkMode,
                title = "Lock screen wallpaper",
                subtitle = if (wallpaperActive) "Active. Tap to change" else "Not active. Tap to set it up",
                icon = {
                    Icon(
                        Icons.Default.Palette,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    if (!openAlbumArtWallpaperPicker(context)) {
                        Toast.makeText(context, "Live wallpaper picker not available", Toast.LENGTH_SHORT).show()
                    }
                }
            )

            // Fallback wallpaper: what the lock screen shows whenever Audiobasics is not running.
            var fallbackSet by remember { mutableStateOf(FallbackWallpaper.exists(context)) }
            val fallbackScope = rememberCoroutineScope()
            val pickFallback = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                if (uri != null) {
                    fallbackScope.launch {
                        val ok = withContext(Dispatchers.IO) { FallbackWallpaper.setFromUri(context, uri) }
                        fallbackSet = FallbackWallpaper.exists(context)
                        Toast.makeText(
                            context,
                            if (ok) "Fallback wallpaper set" else "Couldn't use that image",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            SettingsRow(
                isDarkMode = isDarkMode,
                title = "Fallback wallpaper",
                subtitle = if (fallbackSet) "Custom image. Shown when Audiobasics isn't running"
                else "Black. Shown when Audiobasics isn't running. Tap to choose",
                icon = {
                    Icon(
                        Icons.Default.Palette,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    pickFallback.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            )
            if (fallbackSet) {
                SettingsRow(
                    isDarkMode = isDarkMode,
                    title = "Reset fallback to black",
                    subtitle = "Remove the custom fallback image",
                    icon = {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(24.dp)
                        )
                    },
                    onClick = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        FallbackWallpaper.clear(context)
                        fallbackSet = false
                    }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val settingWeight = animatedSettingWeight(logsEnabled)
                Text(
                    text = "The LOGS",
                    fontFamily = bodyFontAt(settingWeight),
                    fontWeight = FontWeight(settingWeight),
                    fontSize = 15.sp,
                    color = textColor,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = logsEnabled,
                    onCheckedChange = {
                        if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                        vm.toggleLogs()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color.Red,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color.Gray
                    )
                )
            }

            Spacer(Modifier.weight(1f))


            }
        }
    }
}
