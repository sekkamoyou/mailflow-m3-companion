package dev.mailflow.m3

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

// WindowManager reports pixel coordinates in the window. MailPanes is inset
// from the window origin, and uses the user's display density.
internal data class PaneBoundary(val split: Split, val before: Float, val gap: Float)

internal fun paneBoundary(
    split: Split, start: Int, end: Int, inset: Int, density: Float, extent: Float
): PaneBoundary? {
    if (split == Split.NONE || density <= 0 || end < start) return null
    val axis = (start - inset) / density
    val gap = (end - start) / density
    val min = if (split == Split.SIDE) 280f else 232f
    if (axis < min || extent - axis - gap < min) return null
    return PaneBoundary(split, axis, gap)
}

@Composable
internal fun rememberMailFold(width: Float, height: Float, left: Int, top: Int): PaneBoundary? {
    val activity = LocalActivity.current ?: return null
    val info by remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)
    }.collectAsStateWithLifecycle(initialValue = null)
    val feature = info?.displayFeatures?.filterIsInstance<FoldingFeature>()
        ?.firstOrNull { it.isSeparating } ?: return null
    val bounds = feature.bounds
    val density = LocalDensity.current.density
    return if (feature.orientation == FoldingFeature.Orientation.VERTICAL)
        paneBoundary(Split.SIDE, bounds.left, bounds.right, left, density, width)
    else paneBoundary(Split.STACKED, bounds.top, bounds.bottom, top, density, height)
}
