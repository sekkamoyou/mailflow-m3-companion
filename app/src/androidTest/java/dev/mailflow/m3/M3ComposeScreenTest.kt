package dev.mailflow.m3

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test

class M3ComposeScreenTest {
    @get:Rule val ui = createComposeRule()

    private val account = json("id" to "studio", "email_address" to "studio@example.invalid")

    @Test fun narrowHeaderOverflowSheetOpensScheduleAndPriority() {
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(360.dp)) {
                    ComposerScreen(SampleMailbox(), listOf(account), ComposeSeed(), {}, {})
                }
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("더보기").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("더보기").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("전송 예약").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("전송 예약").assertIsDisplayed()
        ui.onNodeWithText("중요도").assertIsDisplayed()
        ui.onNodeWithText("취소").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("전송 예약").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun ccAndBccMenuAddsOnlyTheChosenField() {
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(360.dp)) {
                    ComposerScreen(SampleMailbox(), listOf(account), ComposeSeed(), {}, {})
                }
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("참조 및 숨은참조").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("참조 및 숨은참조").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("숨은참조").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("숨은참조").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 4
        }
        ui.onNodeWithText("숨은참조").assertExists()
        // The Cc menu entry is still offered because only Bcc became visible.
        ui.onNodeWithContentDescription("참조 및 숨은참조").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("참조").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("참조").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 5
        }
    }

    @Test fun compactFormattingBarShowsMoreToolsOnDemand() {
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(360.dp)) {
                    ComposerScreen(SampleMailbox(), listOf(account), ComposeSeed(subject = "Hi"), {}, {})
                }
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("서식").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("서식").assertIsDisplayed()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("굵게").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("굵게").assertIsDisplayed()
        ui.onNodeWithContentDescription("밑줄").assertDoesNotExist()
        ui.onNodeWithContentDescription("추가 서식 도구").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("밑줄").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("밑줄").assertExists()
    }
}
