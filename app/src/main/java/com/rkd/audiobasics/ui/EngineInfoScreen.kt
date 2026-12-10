package com.rkd.audiobasics.ui

import com.rkd.audiobasics.ui.theme.AmoledBlack
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import com.rkd.audiobasics.ui.theme.NothingFont
import com.rkd.audiobasics.ui.theme.BodyFont

private const val NEWPIPE_CURRENT = "v0.27.1"
private const val YTM_CURRENT = "1.20261018.16.00"

private const val NEWPIPE_REPO = "https://github.com/TeamNewPipe/NewPipeExtractor"

private val plainClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build()

// Same client, but it hands back the redirect itself instead of following it.
private val noRedirectClient: OkHttpClient = plainClient.newBuilder()
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

private fun request(url: String): Request =
    Request.Builder().url(url).header("User-Agent", "Audiobasics").build()

/**
 * The GitHub API allows only 60 unauthenticated requests an hour per IP, and phones on mobile
 * data share IPs, so it often answers with an error body instead of the release list. Asking
 * the website itself has no such limit, so the API is only the last resort.
 *
 * 1. /releases/latest redirects to /releases/tag/<tag> (never a pre-release or draft)
 * 2. the releases Atom feed lists the tags too
 * 3. the API
 */
private suspend fun fetchLatestNewPipeVersion(): String? = withContext(Dispatchers.IO) {
    val tagPattern = Regex("""/releases/tag/([^"<?#\s]+)""")

    runCatching {
        noRedirectClient.newCall(request("$NEWPIPE_REPO/releases/latest")).execute().use { r ->
            r.header("Location")?.let { tagPattern.find(it)?.groupValues?.get(1) }
        }
    }.getOrNull()?.let { return@withContext it }

    runCatching {
        plainClient.newCall(request("$NEWPIPE_REPO/releases.atom")).execute().use { r ->
            if (!r.isSuccessful) null
            else r.body?.string()?.let { tagPattern.find(it)?.groupValues?.get(1) }
        }
    }.getOrNull()?.let { return@withContext it }

    runCatching {
        val req = request("https://api.github.com/repos/TeamNewPipe/NewPipeExtractor/releases?per_page=10")
            .newBuilder().header("Accept", "application/vnd.github.v3+json").build()
        plainClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) null
            else r.body?.string()?.let { body ->
                val arr = JSONArray(body)
                (0 until arr.length()).asSequence()
                    .map { arr.getJSONObject(it) }
                    .firstOrNull { !it.optBoolean("prerelease") && !it.optBoolean("draft") }
                    ?.optString("tag_name")
                    ?.takeIf { it.isNotBlank() }
            }
        }
    }.getOrNull()
}

@Composable
fun EngineInfoScreen(
    isDarkMode: Boolean,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()

    var isChecking by remember { mutableStateOf(false) }
    var latestNewPipe by remember { mutableStateOf<String?>(null) }
    var checked by remember { mutableStateOf(false) }

    // Used by the button, and once automatically when the page opens.
    val runCheck: () -> Unit = {
        if (!isChecking) {
            scope.launch {
                isChecking = true
                latestNewPipe = fetchLatestNewPipeVersion()
                checked = true
                isChecking = false
            }
        }
    }
    LaunchedEffect(Unit) { runCheck() }

    val bgColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF5F5F5)
    val bodyColor = if (isDarkMode) AmoledBlack else bgColor
    val textColor = if (isDarkMode) Color.White else Color.Black
    val cardColor = if (isDarkMode) Color(0xFF2A2A2A) else Color(0xFFE0E0E0)
    val subTextColor = if (isDarkMode) Color(0xFFCCCCCC) else Color(0xFF444444)

    // The whole page scrolls (so a small / low-dpi screen can reach the button), yet on a tall
    // screen the button still sits at the bottom: the column is at least as tall as the screen.
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(bodyColor)) {
    val minContentHeight = maxHeight
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .heightIn(min = minContentHeight),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, start = 4.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = textColor,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = "Engine info.",
            fontFamily = NothingFont,
            fontWeight = FontWeight.Bold,
            fontSize = 32.sp,
            color = Color.Red
        )

        Spacer(Modifier.height(40.dp))

        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(cardColor)
                    .padding(16.dp)
            ) {
                Text(
                    text = "Newpipe extractor",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = textColor
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Current version : $NEWPIPE_CURRENT",
                    fontFamily = BodyFont,
                    fontSize = 13.sp,
                    color = subTextColor
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Latest version : ${
                        when {
                            isChecking -> "Checking…"
                            !checked -> "—"
                            latestNewPipe == NEWPIPE_CURRENT -> "$NEWPIPE_CURRENT (up to date)"
                            latestNewPipe != null -> latestNewPipe!!
                            else -> "Couldn't check. Tap the button to retry"
                        }
                    }",
                    fontFamily = BodyFont,
                    fontSize = 13.sp,
                    color = subTextColor
                )
            }

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(cardColor)
                    .padding(16.dp)
            ) {
                Text(
                    text = "Innertube version",
                    fontFamily = NothingFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = textColor
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Current version : $YTM_CURRENT",
                    fontFamily = BodyFont,
                    fontSize = 13.sp,
                    color = subTextColor
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = "YTM web remix by Innertube :)",
                fontFamily = BodyFont,
                fontSize = 12.sp,
                color = subTextColor,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }

        Spacer(Modifier.weight(1f))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Red)
                .clickable(enabled = !isChecking) { runCheck() }
                .padding(vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isChecking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            } else {
                Text(
                    text = "check latest version",
                    fontFamily = BodyFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color.White
                )
            }
        }

        Spacer(Modifier.height(40.dp))
    }
    }
}
