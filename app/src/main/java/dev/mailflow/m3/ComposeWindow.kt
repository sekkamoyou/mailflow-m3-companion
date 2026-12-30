package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import kotlin.math.min

// CO-011/012/013: adaptive large-display compose window geometry. All measurements are dp so
// rotation/window-size recomposition can clamp the surface without density drift.
internal const val COMPOSE_WINDOW_MIN_DISPLAY_WIDTH = 840f
internal const val COMPOSE_WINDOW_MIN_DISPLAY_HEIGHT = 560f
internal const val COMPOSE_WINDOW_MIN_WIDTH = 400f
internal const val COMPOSE_WINDOW_MIN_HEIGHT = 360f
internal const val COMPOSE_WINDOW_DEFAULT_WIDTH = 540f
private const val DEFAULT_HEIGHT_FRACTION = 0.75f
internal const val COMPOSE_WINDOW_MARGIN = 16f
internal const val COMPOSE_WINDOW_STEP = 40f

internal data class ComposeWindowRect(val x: Float, val y: Float, val width: Float, val height: Float)

internal fun composeWindowSupported(widthDp: Float, heightDp: Float): Boolean =
    widthDp.isFinite() && heightDp.isFinite() &&
        widthDp >= COMPOSE_WINDOW_MIN_DISPLAY_WIDTH && heightDp >= COMPOSE_WINDOW_MIN_DISPLAY_HEIGHT

internal fun sanitizeComposeWindowSize(width: Float?, height: Float?): Pair<Float, Float>? {
    if (width == null || height == null) return null
    if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return null
    return width.coerceAtLeast(COMPOSE_WINDOW_MIN_WIDTH) to height.coerceAtLeast(COMPOSE_WINDOW_MIN_HEIGHT)
}

private fun windowMargin(availableWidth: Float, availableHeight: Float): Float =
    min(COMPOSE_WINDOW_MARGIN, min(availableWidth, availableHeight) / 4f).coerceAtLeast(0f)

internal fun defaultComposeWindow(
    availableWidth: Float,
    availableHeight: Float,
    saved: Pair<Float, Float>? = null
): ComposeWindowRect {
    val availW = availableWidth.coerceAtLeast(1f)
    val availH = availableHeight.coerceAtLeast(1f)
    val margin = windowMargin(availW, availH)
    val maxW = (availW - margin * 2f).coerceAtLeast(1f)
    val maxH = (availH - margin * 2f).coerceAtLeast(1f)
    val minW = min(COMPOSE_WINDOW_MIN_WIDTH, maxW)
    val minH = min(COMPOSE_WINDOW_MIN_HEIGHT, maxH)
    val width = (saved?.first ?: COMPOSE_WINDOW_DEFAULT_WIDTH).coerceIn(minW, maxW)
    val height = (saved?.second ?: availH * DEFAULT_HEIGHT_FRACTION).coerceIn(minH, maxH)
    return ComposeWindowRect(
        x = (availW - width - 24f).coerceAtLeast(margin),
        y = availH - height,
        width = width,
        height = height
    )
}

internal fun maximizedComposeWindow(availableWidth: Float, availableHeight: Float): ComposeWindowRect {
    val inset = min(28f, min(availableWidth, availableHeight) / 4f)
    return ComposeWindowRect(inset, inset, availableWidth - inset * 2f, availableHeight - inset * 2f)
}

internal fun clampComposeWindow(
    rect: ComposeWindowRect,
    availableWidth: Float,
    availableHeight: Float
): ComposeWindowRect {
    val availW = availableWidth.coerceAtLeast(1f)
    val availH = availableHeight.coerceAtLeast(1f)
    val margin = windowMargin(availW, availH)
    val maxW = (availW - margin * 2f).coerceAtLeast(1f)
    val maxH = (availH - margin * 2f).coerceAtLeast(1f)
    val minW = min(COMPOSE_WINDOW_MIN_WIDTH, maxW)
    val minH = min(COMPOSE_WINDOW_MIN_HEIGHT, maxH)
    val width = rect.width.takeIf { it.isFinite() }?.coerceIn(minW, maxW) ?: minW
    val height = rect.height.takeIf { it.isFinite() }?.coerceIn(minH, maxH) ?: minH
    val maxX = (availW - width).coerceAtLeast(0f)
    val maxY = (availH - height).coerceAtLeast(0f)
    val minX = min(margin, maxX)
    val minY = min(margin, maxY)
    val topX = (maxX - margin).coerceAtLeast(minX)
    val topY = maxY
    val x = rect.x.takeIf { it.isFinite() }?.coerceIn(minX, topX) ?: minX
    val y = rect.y.takeIf { it.isFinite() }?.coerceIn(minY, topY) ?: minY
    return ComposeWindowRect(x, y, width, height)
}

internal fun moveComposeWindow(
    rect: ComposeWindowRect,
    dx: Float,
    dy: Float,
    availableWidth: Float,
    availableHeight: Float
): ComposeWindowRect {
    if (!dx.isFinite() || !dy.isFinite()) return clampComposeWindow(rect, availableWidth, availableHeight)
    return clampComposeWindow(rect.copy(x = rect.x + dx, y = rect.y + dy), availableWidth, availableHeight)
}

internal fun resizeComposeWindow(
    rect: ComposeWindowRect,
    dw: Float,
    dh: Float,
    availableWidth: Float,
    availableHeight: Float
): ComposeWindowRect {
    if (!dw.isFinite() || !dh.isFinite()) return clampComposeWindow(rect, availableWidth, availableHeight)
    return clampComposeWindow(rect.copy(width = rect.width + dw, height = rect.height + dh), availableWidth, availableHeight)
}

internal class ComposeWindowStore(context: Context) {
    private val prefs = context.getSharedPreferences("compose-window", Context.MODE_PRIVATE)

    fun load(): Pair<Float, Float>? =
        sanitizeComposeWindowSize(prefs.getFloat("width", Float.NaN), prefs.getFloat("height", Float.NaN))

    fun save(width: Float, height: Float) {
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return
        prefs.edit {
            putFloat("width", width)
            putFloat("height", height)
        }
    }
}
