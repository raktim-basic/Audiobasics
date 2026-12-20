package com.rkd.audiobasics.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalContext
import com.rkd.audiobasics.utils.HapticUtils
import kotlin.math.abs

/*
 * A small haptic tick whenever a vertical scroll reaches the very top or bottom of its content, whether
 * the finger dragged it there or a fling carried it there.
 *
 * It is done once for the whole app: Compose lets one OverscrollFactory be provided for everything below
 * it (LocalOverscrollFactory), so every list and scrolling screen gets it without being edited. The
 * factory wraps the system's normal overscroll effect, so the stretch/glow looks exactly as before;
 * we only watch how much of each scroll the content could NOT take (that leftover is the overscroll,
 * i.e. the moment the edge is hit).
 *
 * What does not tick, on purpose:
 *  - content that is shorter than its container (Compose doesn't dispatch overscroll for it at all),
 *  - horizontal scrollers (only vertical leftovers count),
 *  - the top of a pull-to-refresh screen (the pull consumes that scroll first; it has its own tick),
 *  - dragging a row to reorder (that auto-scroll doesn't go through overscroll).
 */

/** Shared by every overscroll effect in the app: the settings it needs and the rate limit. */
class EdgeHaptics {
    var context: Context? = null
    var enabled: Boolean = true
    private var lastTickAt = 0L

    fun tick() {
        val ctx = context ?: return
        if (!enabled) return
        // Bouncing against an edge shouldn't buzz continuously.
        val now = SystemClock.uptimeMillis()
        if (now - lastTickAt < MIN_GAP_MS) return
        lastTickAt = now
        HapticUtils.performSubtleHaptic(ctx)
    }

    private companion object {
        const val MIN_GAP_MS = 350L
    }
}

private class EdgeHapticsOverscrollEffect(
    private val inner: OverscrollEffect,
    private val haptics: EdgeHaptics
) : OverscrollEffect by inner {

    // True from the moment the edge is hit until the content moves away from it again,
    // so one hit gives one tick however long the finger keeps pushing.
    private var atEdge = false

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset
    ): Offset = inner.applyToScroll(delta, source) { d ->
        val consumed = performScroll(d)
        if (d != Offset.Zero) {
            val leftover = d - consumed
            // A finger drag counts from the first pixel; a fling decays smoothly into the edge and
            // leaves a pixel or two, so it needs a real impact to count.
            val minLeftover = if (source == NestedScrollSource.UserInput) 1f else 3f
            if (abs(leftover.y) >= minLeftover && abs(leftover.y) > abs(leftover.x)) {
                if (!atEdge) {
                    atEdge = true
                    haptics.tick()
                }
            } else if (abs(consumed.y) > 0f) {
                atEdge = false
            }
        }
        consumed
    }
}

private class EdgeHapticsOverscrollFactory(
    private val inner: OverscrollFactory,
    private val haptics: EdgeHaptics
) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect =
        EdgeHapticsOverscrollEffect(inner.createOverscrollEffect(), haptics)

    // Compose requires factories to implement equals/hashCode.
    override fun equals(other: Any?): Boolean =
        other is EdgeHapticsOverscrollFactory && other.inner == inner && other.haptics === haptics

    override fun hashCode(): Int = 31 * inner.hashCode() + System.identityHashCode(haptics)
}

/**
 * The factory to provide as LocalOverscrollFactory at the root of the app: the system's overscroll plus
 * the edge tick. [hapticsEnabled] is the app's haptics setting.
 */
@Composable
fun rememberEdgeHapticsOverscrollFactory(hapticsEnabled: Boolean): OverscrollFactory? {
    val base = LocalOverscrollFactory.current
    val context = LocalContext.current
    val haptics = remember { EdgeHaptics() }
    SideEffect {
        haptics.context = context
        haptics.enabled = hapticsEnabled
    }
    return remember(base, haptics) { base?.let { EdgeHapticsOverscrollFactory(it, haptics) } }
}
