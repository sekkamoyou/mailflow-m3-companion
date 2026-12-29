package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import java.io.OutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MessageContentUpdateTest {
    @get:Rule val ui = createComposeRule()

    private class NoRequestApi : MailApi {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
            error("Unexpected request: $method $path")
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun layoutResult(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.firstOrNull() ?: error("No text layout result")
    }

    @Test fun longSenderNameAndEmailWrapAtPhoneWidthWhileControlsRemainUsable() {
        val api = NoRequestApi()
        val longName = "Alexandria Cassandra Montgomery-Wellington the Third"
        val longEmail = "alexandria.montgomery.wellington.the.third@very-long-example-domain.invalid"
        val message = json(
            "id" to "281c9ffd-e37b-4ceb-91a0-8451e04b6eee",
            "subject" to "Quarterly report",
            "from_name" to longName,
            "from_email" to longEmail,
            "date" to "2026-01-02T03:04:05Z"
        )
        var starred = 0
        ui.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp).height(800.dp)) {
                    MessageContent(
                        api = api, message = message,
                        body = json("html" to "<p>Body</p>"), onCompose = {}, onStar = { starred++ }
                    )
                }
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(longName, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val nameLayout = layoutResult(ui.onNodeWithText(longName, useUnmergedTree = true))
        assertTrue("sender name should wrap", nameLayout.lineCount > 1)
        assertFalse(nameLayout.isLineEllipsized(nameLayout.lineCount - 1))
        val emailLayout = layoutResult(ui.onNodeWithText(longEmail, useUnmergedTree = true))
        assertTrue("sender email should wrap", emailLayout.lineCount > 1)
        assertFalse(emailLayout.isLineEllipsized(emailLayout.lineCount - 1))

        ui.onNodeWithContentDescription(tr("별표 추가")).assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, starred) }

        ui.onNodeWithText(longName, useUnmergedTree = true).performTouchInput { click() }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("메일 헤더")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("메일 헤더")).assertExists()
    }

    @Test fun readerRendersBlockDirectionFromHtmlDirAttribute() {
        val api = NoRequestApi()
        val message = json(
            "id" to "381c9ffd-e37b-4ceb-91a0-8451e04b6eee",
            "subject" to "Direction",
            "from_name" to "Sender",
            "from_email" to "sender@example.org",
            "date" to "2026-01-02T03:04:05Z"
        )
        val browser = MailFrameProbe { ui.waitForIdle() }
        ui.setContent {
            browser.root = LocalView.current
            MaterialTheme {
                MessageContent(
                    api = api, message = message,
                    body = json("html" to """<p dir="rtl"><span style="background:#e21748">مرحبا بالعالم</span></p><ul dir="ltr"><li><span style="background:#1252ce">List item</span></li></ul>"""),
                    onCompose = {}
                )
            }
        }
        browser.assertPixels("RTL paragraph and LTR list") { bm, area ->
            val rtl = bm.colorBounds(area, 0xe21748)
            val ltr = bm.colorBounds(area, 0x1252ce)
            !rtl.isEmpty && !ltr.isEmpty && rtl.centerX() > area.centerX() &&
                ltr.centerX() < area.centerX() && rtl.bottom < ltr.top
        }
        browser.assertInDocument("مرحبا بالعالم")
        browser.assertInDocument("List item")
    }
}
