package dev.mailflow.m3

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5COComposeFlowTest {
    @get:Rule val ui = createComposeRule()
    private val account = json("id" to "studio", "email_address" to "studio@example.invalid")

    @Test fun tablePresetInsertsImmediatelyFromTheToolbar() {
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(360.dp)) {
                    ComposerScreen(SampleMailbox(), listOf(account), ComposeSeed(subject = "Hi"), {}, {})
                }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("표 삽입").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("표 삽입").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("3×3").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("3×3").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("표 1 편집").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("표 1 편집").assertExists()
        ui.onNodeWithText("3×3").assertDoesNotExist()
    }

    @Test fun discardButtonConfirmsWithoutSavingFromANewComposer() {
        var closed = false
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(400.dp)) {
                    ComposerScreen(SampleMailbox(), listOf(account), ComposeSeed(subject = "Hello"), { closed = true }, {})
                }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("삭제").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Hello").performTextReplacement("Changed")
        ui.onNodeWithContentDescription("삭제").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText("작성 중인 메일을 삭제할까요?") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("임시 저장") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        ui.onNode(hasText("변경 버리기") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("계속 작성") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText("작성 중인 메일을 삭제할까요?") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithText("Changed").assertExists()
        ui.runOnIdle { assertTrue(!closed) }
        ui.onNodeWithContentDescription("삭제").performClick()
        ui.onNode(hasText("변경 버리기") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { closed }
    }

    @Test fun templatesNewSearchEntryOpensTheNewTemplateEditorDirectly() {
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                return when {
                    method == "GET" && path == "/plugins" -> JSONArray().put(json("id" to "templates", "activated" to true))
                    method == "GET" && path == "/templates" -> JSONArray()
                    else -> error("unexpected $method $path")
                }
            }
            override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
        }
        ui.setContent {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val mail = androidx.compose.runtime.remember { Mailbox(api, json("id" to "u"), scope) }
            CompositionLocalProvider(LocalSettingsEntry provides "templates-new") {
                MaterialExpressiveTheme { TemplatesScreen(mail, {}) }
            }
        }
        ui.waitUntil(8000) { ui.onAllNodesWithText("새 템플릿").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("이름").assertExists()
        ui.onNodeWithText("저장").assertIsDisplayed()
        ui.onNodeWithText("저장한 템플릿이 없습니다").assertDoesNotExist()
    }
}
