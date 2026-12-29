package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class PdfReaderStage3Test {
    @Test fun pageWindowKeepsOnlyVisibleAndNearbyPagesBounded() {
        assertEquals(listOf(3, 4, 5), pdfPageWindow(10, setOf(4), 4))
        assertEquals(listOf(0, 1), pdfPageWindow(10, setOf(0), 0))
        assertEquals(listOf(8, 9), pdfPageWindow(10, setOf(9), 9))
        assertEquals(listOf(0, 1, 2), pdfPageWindow(3, setOf(0, 1), 0))
        assertEquals(listOf(9), pdfPageWindow(10, emptySet(), 9, maxPages = 1))
        assertEquals(emptyList<Int>(), pdfPageWindow(0, setOf(0), 0))
        assertEquals(emptyList<Int>(), pdfPageWindow(10, setOf(1), 1, maxPages = 0))
        for (current in 0 until 500) {
            val window = pdfPageWindow(500, setOf(current), current)
            assertTrue(window.size <= PDF_PAGE_CACHE_SIZE)
            assertTrue(window.isNotEmpty())
            assertTrue(window.all { it in 0 until 500 })
            assertTrue(window.contains(current))
            assertEquals(window.sorted(), window)
        }
    }

    @Test fun largeVisibleRangeStaysBoundedAndStableAcrossCurrentPage() {
        val a = pdfPageWindow(20, setOf(4, 5, 6, 7, 8), 4)
        val b = pdfPageWindow(20, setOf(4, 5, 6, 7, 8), 8)
        assertEquals(a, b)
        assertEquals(3, a.size)
        assertEquals(a.sorted(), a)
        assertTrue(a.all { it in 3..9 })
        val edge = pdfPageWindow(20, setOf(0, 1, 2, 3, 4), 0)
        assertEquals(3, edge.size)
        assertEquals(edge.sorted(), edge)
        assertTrue(edge.all { it in 0..5 })
    }

    @Test fun fitScaleMatchesWebCapAndDegenerateInputs() {
        assertEquals(1.6f, pdfFitScale(800f, 200f), 0.001f)
        assertEquals(0.5f, pdfFitScale(300f, 600f), 0.001f)
        assertEquals(1f, pdfFitScale(0f, 600f), 0f)
        assertEquals(1f, pdfFitScale(300f, 0f), 0f)
        assertEquals(1f, pdfFitScale(Float.NaN, 300f), 0f)
        assertEquals(1f, pdfFitScale(300f, 600f, maxFit = 0f), 0f)
        assertEquals(1.2f, pdfFitScale(300f, 250f, maxFit = 1.2f), 0.001f)
    }

    @Test fun zoomClampAndPositionTextStayBounded() {
        assertEquals(1f, pdfClampZoom(Float.NaN), 0f)
        assertEquals(1f, pdfClampZoom(0f), 0f)
        assertEquals(1f, pdfClampZoom(-2f), 0f)
        assertEquals(PDF_MIN_ZOOM, pdfClampZoom(0.1f), 0f)
        assertEquals(PDF_MAX_ZOOM, pdfClampZoom(99f), 0f)
        assertEquals(2.5f, pdfClampZoom(2.5f), 0f)
        assertEquals("1 / 2", pdfPositionText(0, 2))
        assertEquals("2 / 2", pdfPositionText(5, 2))
        assertEquals("0 / 0", pdfPositionText(0, 0))
    }

    @Test fun textBoundsMapToRenderedPagePixelsForSelectionLayer() {
        val block = PdfTextBlock("boleto line", listOf(PdfTextRect(10f, 20f, 110f, 40f)))
        val placement = pdfTextPlacement(block, displayWidth = 400, displayHeight = 800, pageWidth = 200f, pageHeight = 400f)
        assertEquals(PdfTextPlacement(20, 40, 200, 40), placement)

        val invalid = PdfTextBlock("bad", listOf(PdfTextRect(50f, 50f, 50f, 80f), PdfTextRect(10f, 10f, 50f, 30f)))
        assertEquals(PdfTextPlacement(40, 80, 160, 160),
            pdfTextPlacement(invalid, 400, 800, 100f, 100f))
        assertNull(pdfTextPlacement(PdfTextBlock("none", emptyList()), 400, 800, 200f, 400f))
        assertNull(pdfTextPlacement(block, 0, 800, 200f, 400f))
        assertNull(pdfTextPlacement(block, 400, 800, 0f, 400f))
        assertNull(pdfTextPlacement(PdfTextBlock("nan", listOf(PdfTextRect(Float.NaN, 0f, 1f, 1f))),
            400, 800, 200f, 400f))

        val clipped = pdfTextPlacement(PdfTextBlock("edge", listOf(PdfTextRect(190f, 390f, 260f, 450f))),
            displayWidth = 200, displayHeight = 400, pageWidth = 200f, pageHeight = 400f)
        assertEquals(PdfTextPlacement(190, 390, 10, 10), clipped)
    }

    @Test fun documentInfoExposesPageSizesSafely() {
        val info = PdfDocumentInfo(listOf(PdfPageSize(595, 842), PdfPageSize(842, 595)))
        assertEquals(2, info.pageCount)
        assertEquals(842, info.widestWidth)
        assertEquals(PdfPageSize(842, 595), info.size(1))
        assertEquals(PdfPageSize(1, 1), info.size(5))
        assertEquals(1, PdfDocumentInfo(emptyList()).widestWidth)
    }
}
