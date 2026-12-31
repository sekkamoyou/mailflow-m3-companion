package dev.mailflow.m3

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream
import kotlin.math.abs

class ReaderRefitTest {
    @get:Rule val ui = createComposeRule()
    private val frame = MailFrameProbe { ui.waitForIdle() }
    private val available = mutableIntStateOf(278)
    private var clicked = ""
    private val id = "381c9ffd-e37b-4ceb-91a0-8451e04b6eee"

    private fun render(natural: Int, wrapped: Boolean = false) {
        val table = """<table style="border-collapse:collapse;table-layout:fixed;min-width:${natural}px!important;width:${natural}px!important">
            <tr><td style="background:#d54719;height:116px">A</td>
            <td style="background:#047878;height:116px">B</td></tr>
            <tr><td colspan="2"><a href="https://example.invalid/end" style="display:block;background:#096abb;height:90px">Finish</a></td></tr>
            </table>"""
        val html = if (wrapped) """<center><div style="width:${natural}px;overflow:hidden">$table</div></center>""" else table
        show(html)
    }

    private fun show(html: String, api: MailApi = SampleMailbox(), proxy: Boolean = false) {
        val doc = mailHtmlDocument(html, id, proxy, false, "", false, "#ffffff", "#222222", "#1155cc")
        ui.setContent {
            frame.root = LocalView.current
            Box(Modifier.safeDrawingPadding().width(available.intValue.dp).height(410.dp)) {
                MailHtmlView(doc, api, id, proxy, { clicked = it }, { error("Renderer gone") })
            }
        }
    }

    private fun checkFit(dp: Int) {
        ui.runOnIdle { available.intValue = dp }
        ui.waitForIdle()
        frame.assertPixels("both halves fit at $dp dp") { bitmap, area ->
            val left = bitmap.colorBounds(area, 0xd54719)
            val right = bitmap.colorBounds(area, 0x047878)
            val half = area.width() * .5
            abs(left.width() - half) < half * .07 && abs(right.width() - half) < half * .07 &&
                left.left <= area.left + 4 && right.right >= area.right - 5
        }
    }

    @Test fun wideningThenNarrowingRefitsTheSameDocument() {
        render(960)
        for (dp in listOf(278, 752, 330, 605)) checkFit(dp)
        frame.assertIsolated()
        frame.tapColor(0x096abb)
        ui.waitUntil(5000) { clicked.isNotBlank() }
        assertEquals("https://example.invalid/end", clicked)
    }

    @Test fun veryWideStatementFitsInsideANarrowReadingPane() {
        render(1440)
        checkFit(278)
    }

    @Test fun fixedLayoutInsideANewsletterWrapperKeepsBothColumns() {
        render(680, wrapped = true)
        checkFit(278)
    }

    @Test fun centeredReceiptInTheReaderKeepsItsNaturalWidthWhenThereIsRoom() {
        val api = SampleMailbox()
        val row = json("id" to id, "subject" to "Receipt")
        val body = json("html" to """<center><div style="width:342px;overflow:hidden">
            <table style="width:342px;min-width:342px;border-collapse:collapse">
            <tr><td style="background:#047878;height:80px">Total</td></tr>
            </table></div></center>""")
        ui.setContent {
            frame.root = LocalView.current
            Box(Modifier.safeDrawingPadding().width(available.intValue.dp).height(640.dp)) {
                MessageContent(api, row, body, {})
            }
        }
        for (dp in listOf(278, 734, 316)) {
            ui.runOnIdle { available.intValue = dp }
            ui.waitForIdle()
            frame.assertPixels("centered receipt in $dp dp reader") { bitmap, area ->
                val bar = bitmap.colorBounds(area, 0x047878)
                val natural = 342 * frame.root.resources.displayMetrics.density
                abs(bar.width() - minOf(area.width().toFloat(), natural)) < 6 &&
                    abs(bar.centerX() - area.centerX()) < 4
            }
        }
    }

    @Test fun fluidBannerDoesNotShrinkTheTextAroundIt() {
        show("""<div><img width="1250" src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIW2P4//8/w38ACfsD/Q9bqJIAAAAASUVORK5CYII="
            style="display:block;max-width:100%"><div style="height:46px;background:#047878">Text</div></div>""")
        frame.assertPixels("regular text size under a fluid image") { bitmap, area ->
            val bar = bitmap.colorBounds(area, 0x047878)
            val density = frame.root.resources.displayMetrics.density
            bar.width() > area.width() * .95 && abs(bar.height() - 46 * density) < 5
        }
    }

    @Test fun lateImageCanExpandATableAfterThePaneHasBeenResized() {
        val requested = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val api = object : MailApi by SampleMailbox() {
            override suspend fun download(path: String, output: OutputStream) {
                requested.complete(Unit)
                resume.await()
                val logo = createBitmap(1250, 120)
                logo.eraseColor(Color.rgb(213, 71, 25))
                logo.compress(Bitmap.CompressFormat.PNG, 100, output)
                logo.recycle()
            }
        }
        show("""<center><div style="width:100%;overflow:hidden"><table cellspacing="0" cellpadding="0"><tr>
            <td><img src="/api/mail/messages/$id/image?u=logo" style="display:block;max-width:none!important"></td>
            <td style="min-width:150px!important;background:#047878">End</td></tr></table></div></center>""",api,true)
        try {
            ui.waitUntil(5000) { requested.isCompleted }
            ui.runOnIdle { available.intValue = 312 }
            ui.waitForIdle()
        } finally {
            resume.complete(Unit)
        }
        for (size in listOf(312, 708, 278)) {
            ui.runOnIdle { available.intValue = size }
            ui.waitForIdle()
            frame.assertPixels("delayed image and end column at $size dp") { bm, area ->
                val image = bm.colorBounds(area, 0xd54719)
                val end = bm.colorBounds(area, 0x047878)
                image.width() > area.width() * .82 && end.width() > area.width() * .085 &&
                    end.right >= area.right - 6
            }
        }
        frame.assertIsolated()
    }
}
