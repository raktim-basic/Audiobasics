package com.rkd.audiobasics.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rkd.audiobasics.ui.theme.AmoledBlack
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.animatedSettingWeight
import com.rkd.audiobasics.ui.theme.bodyFontAt
import com.rkd.audiobasics.utils.HapticUtils
import com.rkd.audiobasics.wallpaper.FallbackWallpaper
import com.rkd.audiobasics.wallpaper.WallpaperStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings > Appearance > Music wallpaper: the on/off switch for the album art wallpaper
 * (Android 14+; older versions get a plain "Set" button), and the fallback wallpaper (what shows when no music is playing / the app isn't
 * running) with a small preview beside it.
 *
 * The switch mirrors whether Audiobasics really is the home and/or lock screen wallpaper
 * (re-checked every time the app resumes), and the subtitle says which. Turning it on opens the system live wallpaper picker, and once the wallpaper has
 * been applied and the user is back, the fallback question is asked. Turning it off puts the lock
 * screen back to the system wallpaper.
 */
@Composable
fun MusicWallpaperSettings(
    isDarkMode: Boolean,
    hapticsEnabled: Boolean,
    context: Context
) {
    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFF888888) else Color(0xFF666666)
    val surfaceColor = if (isDarkMode) AmoledBlack else Color.White
    val scope = rememberCoroutineScope()

    // Android 14+ can see where the wallpaper is applied; older versions can't, so they get a plain "Set" button.
    val detectionSupported = WallpaperStatus.detectionSupported
    var location by remember { mutableStateOf(WallpaperStatus.location(context)) }
    val wallpaperActive = location != WallpaperStatus.Location.NONE
    // Set when the switch is turned on; consumed when the app is back from the system picker.
    var askFallbackAfterApply by rememberSaveable { mutableStateOf(false) }
    var showFallbackDialog by rememberSaveable { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val active = WallpaperStatus.refresh(context)
                location = WallpaperStatus.location(context)
                if (askFallbackAfterApply) {
                    askFallbackAfterApply = false
                    if (active) {
                        showFallbackDialog = true
                        // Asked now; only switching the wallpaper off by hand makes it ask again.
                        WallpaperStatus.setAskFallback(context, false)
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val pickFallback = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { FallbackWallpaper.setFromUri(context, uri) }
                Toast.makeText(
                    context,
                    if (ok) "Fallback wallpaper set" else "Couldn't use that image",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // ── Fallback question (after turning the switch on, and when tapping the fallback row) ──
    if (showFallbackDialog) {
        MorphAlertDialog(
            onDismissRequest = { showFallbackDialog = false },
            isDarkMode = isDarkMode,
            title = {
                Text("Fallback wallpaper", fontFamily = NothingFont, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = textColor)
            },
            text = {
                Text(
                    "Select a wallpaper that will be used when no music is playing",
                    fontFamily = BodyFont,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    FallbackWallpaper.clear(context)
                    showFallbackDialog = false
                }) {
                    Text("Use pure black", fontFamily = NothingFont, fontWeight = FontWeight.Bold, color = Color.Red)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    showFallbackDialog = false
                    pickFallback.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) {
                    Text("Select", fontFamily = NothingFont, fontWeight = FontWeight.Bold, color = Color.Red)
                }
            }
        )
    }

    // ── 1. The switch (Android 14+) or a plain "Set" button (older versions) ──
    if (detectionSupported) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(surfaceColor)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Wallpaper, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                val settingWeight = animatedSettingWeight(wallpaperActive)
                Text(
                    text = "Music wallpaper",
                    fontFamily = bodyFontAt(settingWeight),
                    fontWeight = FontWeight(settingWeight),
                    fontSize = 15.sp,
                    color = textColor
                )
                Text(
                    text = when (location) {
                        WallpaperStatus.Location.BOTH -> "On home and lock screen"
                        WallpaperStatus.Location.HOME -> "On home screen"
                        WallpaperStatus.Location.LOCK -> "On lock screen"
                        WallpaperStatus.Location.NONE -> "Show the cover of the playing song on your wallpaper"
                    },
                    fontFamily = bodyFontAt(settingWeight),
                    fontWeight = FontWeight(settingWeight),
                    fontSize = 12.sp,
                    color = subTextColor
                )
            }
            Switch(
                checked = wallpaperActive,
                onCheckedChange = { turnOn ->
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    if (turnOn) {
                        if (openAlbumArtWallpaperPicker(context)) {
                            askFallbackAfterApply = WallpaperStatus.shouldAskFallback(context)
                        } else {
                            Toast.makeText(context, "Live wallpaper picker not available", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        // Put the system wallpaper back on whichever screens show ours. The user chose
                        // this, so the "your wallpaper was reset" announcement must not fire afterwards.
                        val cleared = WallpaperStatus.turnOff(context)
                        WallpaperStatus.dontRemindAgain(context)
                        // Switched off by hand: the next time it is turned on, ask for a fallback again.
                        WallpaperStatus.setAskFallback(context, true)
                        location = WallpaperStatus.location(context)
                        if (!cleared) {
                            Toast.makeText(context, "Couldn't turn it off. Change the wallpaper in system settings", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color.Red,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color.Gray
                )
            )
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(surfaceColor)
                .clickable {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    if (!openAlbumArtWallpaperPicker(context)) {
                        Toast.makeText(context, "Live wallpaper picker not available", Toast.LENGTH_SHORT).show()
                    }
                }
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Wallpaper, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "Music wallpaper", fontFamily = BodyFont, fontSize = 15.sp, color = textColor)
                Text(
                    text = "Show the cover of the playing song on your wallpaper",
                    fontFamily = BodyFont,
                    fontSize = 12.sp,
                    color = subTextColor
                )
            }
            Text("Set", fontFamily = NothingFont, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color.Red)
        }
    }

    // ── 2. Select fallback wallpaper, with a small preview beside it ──
    // Without detection (below Android 14) the fallback is just a stored setting, always available.
    val fallbackEnabled = wallpaperActive || !detectionSupported
    val revision by FallbackWallpaper.revision.collectAsState()
    val preview by produceState<ImageBitmap?>(initialValue = null, revision) {
        value = withContext(Dispatchers.IO) { loadFallbackPreview(context) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(surfaceColor)
            .alpha(if (fallbackEnabled) 1f else 0.4f)
            .clickable(enabled = fallbackEnabled) {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                showFallbackDialog = true
            }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Image, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "Select fallback wallpaper", fontFamily = BodyFont, fontSize = 15.sp, color = textColor)
            Spacer(Modifier.height(2.dp))
            Text(text = "Shown when no music is playing", fontFamily = BodyFont, fontSize = 12.sp, color = subTextColor)
        }
        Spacer(Modifier.width(12.dp))
        val previewShape = RoundedCornerShape(6.dp)
        val bitmap = preview
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "Selected fallback wallpaper",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(width = 36.dp, height = 64.dp)
                    .clip(previewShape)
            )
        } else {
            // Nothing selected: the fallback is pure black.
            Spacer(
                Modifier
                    .size(width = 36.dp, height = 64.dp)
                    .clip(previewShape)
                    .background(Color.Black)
                    .border(1.dp, if (isDarkMode) Color(0xFF3A3A3A) else Color(0xFFCCCCCC), previewShape)
            )
        }
    }
}

/** Small decode of the saved fallback image for the settings preview; null when none is set. */
private fun loadFallbackPreview(context: Context): ImageBitmap? = try {
    if (!FallbackWallpaper.exists(context)) null else {
        val path = FallbackWallpaper.path(context)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }
} catch (_: Throwable) {
    null
}
