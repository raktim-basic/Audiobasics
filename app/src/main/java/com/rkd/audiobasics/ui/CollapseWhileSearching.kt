package com.rkd.audiobasics.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Wraps the big header at the top of a list screen (the emoji, the album cover, the artist photo).
 * While the in-screen search is open ([collapsed] = true) it shrinks to zero height, so the sticky
 * title row sits at the top of the screen and the header can't be scrolled back into view.
 *
 * The list item itself stays in place (just with no height), so every item index in the screens stays
 * the same, and nothing is scrolled to hide the header.
 */
@Composable
fun CollapseWhileSearching(collapsed: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = !collapsed,
        enter = expandVertically(animationSpec = tween(200)),
        exit = shrinkVertically(animationSpec = tween(200))
    ) {
        // A Column so a header made of several pieces is stacked, not overlapped.
        Column(modifier = Modifier.fillMaxWidth()) { content() }
    }
}
