package dev.mailflow.m3

import kotlin.math.ceil
import kotlin.math.floor

internal const val PDF_MAX_EDGE = 1536
internal const val PDF_MAX_TEXT = 65_536
internal const val PDF_MAX_TEXT_BLOCKS = 512
internal const val PDF_MAX_BLOCK_BOUNDS = 64
internal const val PDF_PAGE_CACHE_SIZE = 3
internal const val PDF_MIN_ZOOM = 0.5f
internal const val PDF_MAX_ZOOM = 5f
internal const val PDF_MAX_FIT = 1.6f
internal const val PDF_MAX_PAGES = 20_000
internal const val PDF_MAX_PAGE_DIMENSION = 100_000

internal data class PdfPageSize(val width: Int, val height: Int)

internal data class PdfDocumentInfo(val pages: List<PdfPageSize>) {
    val pageCount: Int get() = pages.size
    val widestWidth: Int get() = pages.maxOfOrNull { it.width }?.coerceAtLeast(1) ?: 1
    fun size(index: Int): PdfPageSize = pages.getOrNull(index) ?: PdfPageSize(1, 1)
}

internal data class PdfTextRect(
    val left: Float, val top: Float, val right: Float, val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val valid: Boolean get() =
        left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
            right > left && bottom > top
}

internal data class PdfTextBlock(val text: String, val bounds: List<PdfTextRect>)

internal data class PdfTextPlacement(val left: Int, val top: Int, val width: Int, val height: Int)

/** Keeps only the visible range plus one adjacent page on each side, capped at maxPages. */
internal fun pdfPageWindow(
    count: Int, visible: Set<Int>, current: Int, maxPages: Int = PDF_PAGE_CACHE_SIZE
): List<Int> {
    if (count <= 0 || maxPages <= 0) return emptyList()
    val valid = visible.filter { it in 0 until count }
    val first: Int
    val last: Int
    if (valid.isNotEmpty()) {
        first = valid.min()
        last = valid.max()
    } else {
        val center = current.coerceIn(0, count - 1)
        first = center
        last = center
    }
    val start = (first - 1).coerceAtLeast(0)
    val end = (last + 1).coerceAtMost(count - 1)
    val span = end - start + 1
    if (span <= maxPages) return (start..end).toList()
    // Large visible ranges keep one stable contiguous window derived from the visible range
    // rather than shifting on every current-page change (prevents render churn).
    val anchor = (first + last) / 2
    val windowStart = (anchor - maxPages / 2).coerceIn(start, end - maxPages + 1)
    return (windowStart until windowStart + maxPages).toList()
}

/** Web fits the widest page into the reading area, capped at 1.6x so a portrait page is not a poster. */
internal fun pdfFitScale(
    availableWidth: Float, widestPageWidth: Float, maxFit: Float = PDF_MAX_FIT
): Float {
    if (!availableWidth.isFinite() || !widestPageWidth.isFinite() || !maxFit.isFinite()) return 1f
    if (availableWidth <= 0f || widestPageWidth <= 0f || maxFit <= 0f) return 1f
    return minOf(availableWidth / widestPageWidth, maxFit)
}

internal fun pdfClampZoom(value: Float): Float =
    if (!value.isFinite() || value <= 0f) 1f else value.coerceIn(PDF_MIN_ZOOM, PDF_MAX_ZOOM)

internal fun pdfPositionText(current: Int, total: Int): String {
    if (total <= 0) return "0 / 0"
    return "${current.coerceIn(0, total - 1) + 1} / $total"
}

private fun pdfRectPlacement(
    rect: PdfTextRect, displayWidth: Int, displayHeight: Int, pageWidth: Float, pageHeight: Float
): PdfTextPlacement? {
    if (displayWidth <= 0 || displayHeight <= 0 || pageWidth <= 0f || pageHeight <= 0f) return null
    if (!rect.valid) return null
    val sx = displayWidth / pageWidth
    val sy = displayHeight / pageHeight
    val rawLeft = floor(rect.left * sx).toInt()
    val rawTop = floor(rect.top * sy).toInt()
    val rawRight = ceil(rect.right * sx).toInt()
    val rawBottom = ceil(rect.bottom * sy).toInt()
    val left = rawLeft.coerceIn(0, displayWidth - 1)
    val top = rawTop.coerceIn(0, displayHeight - 1)
    val right = rawRight.coerceIn(left + 1, displayWidth)
    val bottom = rawBottom.coerceIn(top + 1, displayHeight)
    return PdfTextPlacement(left, top, right - left, bottom - top)
}

/** Maps the API 35 text-content bounds (page points) onto the rendered page box in pixels. */
internal fun pdfTextPlacement(
    block: PdfTextBlock, displayWidth: Int, displayHeight: Int, pageWidth: Float, pageHeight: Float
): PdfTextPlacement? {
    for (rect in block.bounds) {
        pdfRectPlacement(rect, displayWidth, displayHeight, pageWidth, pageHeight)?.let { return it }
    }
    return null
}
