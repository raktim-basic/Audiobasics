package com.rkd.audiobasics.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's corner scale — the single place to tune how square the UI feels.
 * Squarish, not sharp: every step is a small radius.
 *
 * Shapes are allocated ONCE here (no per-recomposition `RoundedCornerShape(...)` objects), so
 * using them in modifiers costs nothing extra.
 */
object AppCorners {
    val Tiny: Dp = 2.dp     // badges, progress bars, scrubber dots
    val Small: Dp = 3.dp    // small thumbnails (list rows, mini player art)
    val Medium: Dp = 4.dp   // artwork, buttons, settings rows, small cards
    val Large: Dp = 6.dp    // menus, cards, text fields, round-ish buttons
    val XLarge: Dp = 8.dp   // dialogs, sheets, the big player card
    val Pill: Dp = 8.dp     // floating pill / search container (was fully round)
}

object AppShapes {
    val Tiny = RoundedCornerShape(AppCorners.Tiny)
    val Small = RoundedCornerShape(AppCorners.Small)
    val Medium = RoundedCornerShape(AppCorners.Medium)
    val Large = RoundedCornerShape(AppCorners.Large)
    val XLarge = RoundedCornerShape(AppCorners.XLarge)
    val Pill = RoundedCornerShape(AppCorners.Pill)

    /** Docked mini player: only the top corners are rounded. */
    val TopLarge = RoundedCornerShape(topStart = AppCorners.Large, topEnd = AppCorners.Large)
}

/** Feeds Material components (buttons, text fields, surfaces) the same squarish scale. */
internal val AppMaterialShapes = Shapes(
    extraSmall = AppShapes.Tiny,
    small = AppShapes.Medium,
    medium = AppShapes.Large,
    large = AppShapes.XLarge,
    extraLarge = AppShapes.XLarge
)
