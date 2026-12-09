package com.rkd.audiobasics.ui

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rkd.audiobasics.ui.theme.BodyFont
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.utils.HapticUtils
import com.rkd.audiobasics.wallpaper.AlbumArtWallpaperService
import com.rkd.audiobasics.wallpaper.WallpaperStatus

/** Opens the system live wallpaper picker with the album art wallpaper preselected. */
fun openAlbumArtWallpaperPicker(context: Context): Boolean {
    val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
        WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
        ComponentName(context, AlbumArtWallpaperService::class.java)
    )
    return try {
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

/**
 * Announces that the lock screen wallpaper stopped being Audiobasics' (force stop or crash resets it,
 * and nothing can run at that moment, so this is checked each time the app comes to the front).
 * "Not now" hides it until the next app start; "Don't remind me" stops it for good until the
 * wallpaper is applied again.
 */
@Composable
fun WallpaperResetPrompt(isDarkMode: Boolean, hapticsEnabled: Boolean, context: Context) {
    var show by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (WallpaperStatus.refresh(context)) show = false
                else if (!dismissedThisProcess && WallpaperStatus.wasReset(context)) show = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    if (!show) return

    val textColor = if (isDarkMode) Color.White else Color.Black
    val subTextColor = if (isDarkMode) Color(0xFFAAAAAA) else Color(0xFF666666)
    MorphAlertDialog(
        onDismissRequest = {
            dismissedThisProcess = true
            show = false
        },
        isDarkMode = isDarkMode,
        title = {
            Text("Lock screen wallpaper", fontFamily = NothingFont, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = textColor)
        },
        text = {
            Column {
                Text(
                    "The album art wallpaper isn't active any more. Android resets it when the app " +
                        "is force stopped or crashes. Apply it again to get your covers back on the lock screen.",
                    fontFamily = BodyFont,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = subTextColor
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = {
                    if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                    WallpaperStatus.dontRemindAgain(context)
                    show = false
                }) {
                    Text("Don't remind me", fontFamily = BodyFont, color = subTextColor)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                dismissedThisProcess = true
                show = false
            }) {
                Text("Not now", fontFamily = BodyFont, fontWeight = FontWeight.Bold, color = Color.Red)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (hapticsEnabled) HapticUtils.performSubtleHaptic(context)
                dismissedThisProcess = true
                show = false
                openAlbumArtWallpaperPicker(context)
            }) {
                Text("Apply again", fontFamily = BodyFont, fontWeight = FontWeight.Bold, color = Color.Red)
            }
        }
    )
}

private var dismissedThisProcess = false
