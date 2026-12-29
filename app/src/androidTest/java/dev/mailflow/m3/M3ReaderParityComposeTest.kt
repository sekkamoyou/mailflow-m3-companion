package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import java.io.OutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class M3ReaderParityComposeTest {
    @get:Rule val ui = createComposeRule()

    private class NoRequestApi : MailApi {
        override val demo = false
        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any = error("Unexpected request: $method $path")
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun backBarShowsSubjectAndNavigatesBackAndNext() {
        var back = 0
        var next = 0
        ui.setContent {
            MaterialTheme {
                M3ReaderBackBar(
                    subject = "Design review",
                    hasPrev = false,
                    hasNext = true,
                    onBack = { back++ },
                    onPrev = {},
                    onNext = { next++ }
                )
            }
        }
        ui.onNodeWithText("Design review").assertIsDisplayed()
        ui.onNodeWithContentDescription(tr("목록으로")).assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription(tr("다음 메일")).assertIsEnabled().performClick()
        ui.onNodeWithContentDescription(tr("이전 메일")).assertIsNotEnabled()
        ui.runOnIdle {
            assertEquals(1, back)
            assertEquals(1, next)
        }
    }

    @Test fun splitReplyUsesDefaultModeAndMenuOffersOtherMode() {
        val replied = mutableListOf<String>()
        val choices = m3ReaderReplyChoices(false)
        ui.setContent {
            MaterialTheme {
                M3ReaderSplitButton(choices.first, choices.second, enabled = true) { replied.add(it) }
            }
        }
        ui.onNodeWithContentDescription(tr("답장")).performClick()
        ui.onNodeWithContentDescription(tr("답장 옵션")).performClick()
        ui.onNodeWithText(tr("전체 답장")).performClick()
        ui.runOnIdle { assertEquals(listOf("reply", "replyAll"), replied) }
    }

    @Test fun senderCardKeepsSubjectSenderStarAndHeaderDetails() {
        val api = NoRequestApi()
        var starred = 0
        val message = json(
            "id" to "481c9ffd-e37b-4ceb-91a0-8451e04b6eee",
            "subject" to "Quarterly report",
            "from_name" to "Alexandria Montgomery",
            "from_email" to "alexandria@example.org",
            "date" to "2026-01-02T03:04:05Z",
            "account_email" to "me@example.org"
        )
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
            ui.onAllNodesWithText("Quarterly report", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Quarterly report", useUnmergedTree = true).assertExists()
        ui.onNodeWithText("Alexandria Montgomery", useUnmergedTree = true).assertExists()
        ui.onNodeWithContentDescription(tr("별표 추가")).performClick()
        ui.runOnIdle { assertEquals(1, starred) }
        ui.onNodeWithText("Alexandria Montgomery", useUnmergedTree = true).performTouchInput { click() }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("메일 헤더")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("메일 헤더")).assertExists()
    }

    @Test fun messageContentCanHideHeaderTagsForConversationCards() {
        val api = NoRequestApi()
        val message = json(
            "id" to "581c9ffd-e37b-4ceb-91a0-8451e04b6eee",
            "subject" to "Thread card",
            "from_name" to "Sender",
            "from_email" to "sender@example.org",
            "date" to "2026-01-02T03:04:05Z"
        )
        ui.setContent {
            MaterialTheme {
                MessageContent(
                    api = api, message = message,
                    body = json("text" to "Card body"), onCompose = {},
                    showHeaderTags = false
                )
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Thread card", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(ui.onAllNodesWithText("Thread card", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }
}
