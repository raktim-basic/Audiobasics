package com.rkd.audiobasics.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

private val TopGap = 32.dp
private val BottomGap = 24.dp
private val IconSize = 100.dp
private val HeroHeight = TopGap + IconSize + BottomGap

/** The big icon above a screen's title. It scrolls away; the title below it stays. */
@Composable
fun IconHero(
    icon: ImageVector,
    tint: Color,
    background: Color,
    // Optional button in the top-right corner; it scrolls away with the icon.
    corner: (@Composable () -> Unit)? = null
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(HeroHeight)
            .background(background)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = TopGap).size(IconSize)
        )
        if (corner != null) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 16.dp)) { corner() }
        }
    }
}

/**
 * Sticky title for pages that use verticalScroll (no stickyHeader there): once the hero
 * has scrolled away, the title is pushed down by the extra scroll so it stays at the top.
 */
fun Modifier.pinBelowHero(scrollState: ScrollState): Modifier = this
    .zIndex(1f)
    .graphicsLayer {
        translationY = (scrollState.value - HeroHeight.roundToPx()).coerceAtLeast(0).toFloat()
    }
    // Swallows taps so rows scrolled underneath can't be pressed through the title.
    .clickable(indication = null, interactionSource = null) { }
