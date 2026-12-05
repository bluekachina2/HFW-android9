package dev.hfw.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

/** Where an [AppIcon] reports its position to the icon flight (the icon that travels between list row and detail page). */
enum class IconTrack { NONE, ROW, DETAIL }

/**
 * Bookkeeping for the icon that travels between an Apps row and the detail page. Rows and the detail icon report their
 * bounds here; while a flight is running ([flying] is the app key) both real icons hide and the shell draws one icon on top.
 */
class IconFlight {
    private class Entry(val owner: Any, val rect: Rect)

    private val rows = HashMap<String, Entry>()

    /** Which pager page is on screen; a row only counts as a flight target when it lives on that page. */
    var currentGroup: () -> Int = { 0 }

    /** Size of the root layout, used to reject rects that are not actually on screen. */
    var viewport: Size = Size.Zero
    var detailRect by mutableStateOf<Rect?>(null)
    var detailKey by mutableStateOf<String?>(null)
    var flying by mutableStateOf<String?>(null)

    private fun id(group: Int, key: String) = "$group|$key"

    /** Bounds of the row for [key] on the visible page, or null when it is missing or not on screen (then no flight). */
    fun rowRect(key: String): Rect? {
        val r = rows[id(currentGroup(), key)]?.rect ?: return null
        if (r.width <= 0f || r.height <= 0f) return null
        val v = viewport
        if (v.width > 0f && v.height > 0f) {
            val c = r.center
            if (c.x < 0f || c.x > v.width || c.y < 0f || c.y > v.height) return null
        }
        return r
    }

    fun setRow(key: String, group: Int, owner: Any, rect: Rect) { rows[id(group, key)] = Entry(owner, rect) }
    fun clearRow(key: String, group: Int, owner: Any) { if (rows[id(group, key)]?.owner === owner) rows.remove(id(group, key)) }
}

val LocalIconFlight = staticCompositionLocalOf { IconFlight() }

/** Pager page the composition below belongs to (see [IconFlight.currentGroup]). */
val LocalIconGroup = compositionLocalOf { 0 }

@Composable
internal fun Modifier.flightTrack(key: String, track: IconTrack): Modifier {
    if (track == IconTrack.NONE) return this
    val flight = LocalIconFlight.current
    val group = LocalIconGroup.current
    val owner = remember { Any() }
    if (track == IconTrack.ROW) {
        DisposableEffect(key, group) { onDispose { flight.clearRow(key, group, owner) } }
    }
    return this
        .onGloballyPositioned {
            if (track == IconTrack.ROW) flight.setRow(key, group, owner, it.boundsInRoot())
            // DETAIL: the detail page computes its own (scroll-dependent) rect and writes flight.detailRect itself.
        }
        .graphicsLayer { alpha = if (flight.flying == key) 0f else 1f }
}
