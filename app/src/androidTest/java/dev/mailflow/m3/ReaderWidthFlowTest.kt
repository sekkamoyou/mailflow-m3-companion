package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.test.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReaderWidthFlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun bothEdgesOfLockedWidthInvoiceFitAndTheLastLinkRemainsClickable() {
        val frame = MailFrameProbe { ui.waitForIdle() }
        val width = mutableIntStateOf(326)
        val html = """<table style="width:740px!important;min-width:740px!important;border-collapse:collapse">
            <tr><td width="320" style="background:#d54719;height:88px">Order</td>
            <td width="420"><a href="https://example.invalid/invoice" style="display:block;background:#047878;height:88px">Invoice</a></td></tr>
            </table><p>End of order 3928</p>"""
        val document = mailHtmlDocument(html, "one", false, false, "", false, "#ffffff", "#222222", "#1155cc")
        val sample = SampleMailbox()
        var clicked = ""
        ui.setContent {
            frame.root = LocalView.current
            MaterialTheme {
                Box(Modifier.safeDrawingPadding().width(width.intValue.dp).height(390.dp)) {
                    MailHtmlView(document, sample, "one", false, { clicked = it }, { error("Renderer gone") })
                }
            }
        }
        for (limit in listOf(326, 710, 302)) {
            ui.runOnIdle { width.intValue = limit }
            frame.assertPixels("locked invoice at $limit dp") { bitmap, view ->
                val left = bitmap.colorBounds(view, 0xd54719)
                val right = bitmap.colorBounds(view, 0x047878)
                left.width() > view.width() * .34 && right.width() > view.width() * .5 &&
                    right.left >= left.right && right.bottom > view.top
            }
        }
        frame.assertInDocument("End of order 3928")
        frame.assertIsolated()
        frame.tapColor(0x047878)
        ui.waitUntil(5000) { clicked.isNotEmpty() }
        assertEquals("https://example.invalid/invoice", clicked)
    }

    @Test fun findingTextKeepsTheHtmlAndCyclesResultsWithButtonsAndCommands() {
        val frame = MailFrameProbe { ui.waitForIdle() }
        val term = mutableStateOf("")
        val command = mutableIntStateOf(0)
        val api = SampleMailbox()
        val row = json("id" to "one", "subject" to "Monthly statement")
        val body = json("html" to """<table style="width:100%;background:#107d7d">
            <tr><td>Invoice one</td><td>Invoice two</td><td>Invoice three</td></tr></table>""")
        ui.setContent {
            frame.root = LocalView.current
            MaterialTheme { MessageContent(api, row, body, {}, search = term.value, findCommand = command.intValue) }
        }
        frame.waitForContent()
        ui.runOnIdle { term.value = "invoice" }
        fun at(counter: String) {
            ui.waitUntil(6000) { ui.onNodeWithText(counter).isDisplayed() }
        }
        at("1 / 3")
        frame.assertPixels("table background during search") { bm, area ->
            !bm.colorBounds(area, 0x107d7d, area.width() / 3).isEmpty
        }
        ui.onNodeWithContentDescription("이전 검색 결과").performClick()
        at("3 / 3")
        ui.runOnIdle { command.intValue++ }
        at("1 / 3")
        ui.onNodeWithContentDescription("다음 검색 결과").performClick()
        at("2 / 3")
        ui.runOnIdle { command.intValue-- }
        at("1 / 3")
        ui.runOnIdle { term.value = "three" }
        at("1 / 1")
        ui.runOnIdle { term.value = "" }
        frame.assertInDocument("Invoice one")
    }

    @Test fun blockedBannerKeepsItsAspectRatioAndTheFollowingRowVisible() {
        val frame = MailFrameProbe { ui.waitForIdle() }
        val width = mutableIntStateOf(315)
        val placeholder = "data:image/svg+xml," + encode(
            """<svg xmlns="http://www.w3.org/2000/svg" width="600" height="200"><rect width="100%" height="100%" fill="#e8e8e8"/></svg>""")
        val html = """<img src="$placeholder" style="width:100%;height:auto;display:block">
            <div style="height:40px;background:#107d7d">End of newsletter</div>"""
        val document = mailHtmlDocument(html, "one", false, false, "", false, "#ffffff", "#222222", "#1155cc")
        val sample = SampleMailbox()
        ui.setContent {
            frame.root = LocalView.current
            MaterialTheme {
                Box(Modifier.safeDrawingPadding().width(width.intValue.dp).height(360.dp)) {
                    MailHtmlView(document, sample, "one", false, { error("Unexpected link") }, { error("Renderer gone") })
                }
            }
        }
        for (limit in listOf(315, 219)) {
            ui.runOnIdle { width.intValue = limit }
            frame.assertPixels("blocked banner at $limit dp") { bitmap, view ->
                val slot = bitmap.colorBounds(view, 0xe8e8e8, view.width() / 2)
                val below = bitmap.colorBounds(view, 0x107d7d)
                slot.width() > view.width() * .95 && kotlin.math.abs(slot.height() * 3 - slot.width()) < 9 &&
                    !below.isEmpty && below.top >= slot.bottom - 1
            }
        }
        frame.assertIsolated()
    }
}
