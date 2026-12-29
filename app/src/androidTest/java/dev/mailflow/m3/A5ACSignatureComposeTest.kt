package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextRange
import org.junit.Rule
import org.junit.Test

class A5ACSignatureComposeTest {
    @get:Rule val ui = createComposeRule()

    @Test
    fun signatureLinkDialogNormalizesBareDomainAndWrapsSelectedText() {
        var value by mutableStateOf("Hello")
        ui.setContent { MaterialTheme { AccountSignature(value, true) { value = it } } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Hello").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Hello").performTextInputSelection(TextRange(0, 5))
        ui.onNodeWithContentDescription(tr("링크 삽입")).performClick()
        val dialogField = hasSetTextAction() and hasAnyAncestor(isDialog())
        ui.waitUntil(5000) { ui.onAllNodes(dialogField).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(dialogField).performTextReplacement("example.com")
        ui.onNodeWithText(tr("적용")).performClick()
        ui.waitUntil(10000) {
            value.contains("<a href=\"https://example.com\">Hello</a>")
        }
    }

    @Test
    fun signatureToolbarFormatsSelectedTextBold() {
        var value by mutableStateOf("Hello")
        ui.setContent { MaterialTheme { AccountSignature(value, true) { value = it } } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Hello").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Hello").performTextInputSelection(TextRange(0, 5))
        ui.onNodeWithContentDescription(tr("굵게")).performClick()
        ui.waitUntil(10000) { value.contains("<strong>Hello</strong>") }
    }

    @Test
    fun signatureColorDialogAppliesChosenHexToSelection() {
        var value by mutableStateOf("Hello")
        ui.setContent { MaterialTheme { AccountSignature(value, true) { value = it } } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Hello").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Hello").performTextInputSelection(TextRange(0, 5))
        ui.onNodeWithContentDescription(tr("텍스트 색상")).performClick()
        val dialogField = hasSetTextAction() and hasAnyAncestor(isDialog())
        ui.waitUntil(5000) { ui.onAllNodes(dialogField).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(dialogField).performTextReplacement("#1565C0")
        ui.onNodeWithText(tr("적용")).performClick()
        ui.waitUntil(10000) {
            value.contains("style=\"color:#1565c0\"") && value.contains("Hello")
        }
    }

    @Test
    fun signatureHtmlSourceModeRoundTripsEditedSource() {
        var value by mutableStateOf("<strong>Hi</strong>")
        ui.setContent { MaterialTheme { AccountSignature(value, true) { value = it } } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithContentDescription(tr("HTML 원본")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(tr("HTML 원본")).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription(tr("서식 편집")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("<em>Bye</em>")
        ui.waitUntil(10000) { value == "<em>Bye</em>" }
        ui.onNodeWithContentDescription(tr("서식 편집"))
            .performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10000) {
            ui.onAllNodesWithContentDescription(tr("HTML 원본")).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
