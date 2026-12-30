package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextRange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class ComposerEditorTest {
    @get:Rule val ui = createComposeRule()

    private val account = json("id" to "studio", "email_address" to "studio@example.invalid")

    @Test fun narrowComposerKeepsTitleAndAnAccessibleSendButton() {
        val sample = SampleMailbox()
        val seed = ComposeSeed(to = "test@example.invalid")
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(sample, sample.user, scope) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MaterialExpressiveTheme {
                    Column(Modifier.width(320.dp)) {
                        ComposerScreen(sample, listOf(account), seed, {}, {}, mail = mail)
                    }
                }
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("새 메일").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithContentDescription("데모 보내기").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithContentDescription("최소화").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("새 메일").assertIsDisplayed().assertWidthIsAtLeast(64.dp)
        ui.onNodeWithContentDescription("데모 보내기").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithContentDescription("최소화").assertIsDisplayed()
    }

    @Test fun inlineTableCanBeEditedAndUndoneWithoutLosingBodyText() {
        val text = mutableStateOf(MailDocument.fromHtml("Before<table><tr><td>Cell</td></tr></table>After"))
        val cursor = ComposeCursor()
        ui.setContent { MaterialExpressiveTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RichField(text.value, cursor, true) { text.value = it }
            }
        } }
        ui.onNodeWithText("Before").assertExists()
        ui.onNodeWithText("After").assertExists()
        ui.onNodeWithContentDescription("표 1 편집").performClick()
        ui.onNode(hasSetTextAction() and hasText("Cell") and hasAnyAncestor(isDialog())).performTextReplacement("Updated")
        ui.onNodeWithText("적용").performClick()
        ui.onNodeWithText("Updated").assertExists()
        ui.runOnIdle {
            assertTrue(text.value.toHtml().contains("<td>Updated</td>"))
            assertTrue(cursor.canUndo)
            text.value = cursor.restore(text.value, true)
        }
        ui.onNodeWithText("Cell").assertExists()
        ui.onNodeWithText("After").assertExists()
    }

    @Test fun externalShareShowsEveryRecipientBeforeAnyDelivery() {
        val api = Capture()
        val seed = ComposeSeed(to = "a@example.invalid, b@example.invalid", cc = "team@example.invalid",
            bcc = "hidden@example.invalid", subject = "Design", text = "Body", externallyShared = true)
        ui.setContent { MaterialExpressiveTheme { ComposerScreen(api, listOf(account), seed, {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("hidden@example.invalid").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("보내기") or hasContentDescription("보내기")).assertIsDisplayed().performClick()
        val confirmation = ui.onNode(hasText("다른 앱에서 공유한 메일", substring = true) and hasAnyAncestor(isDialog()))
        confirmation.assertTextContains("a@example.invalid, b@example.invalid", substring = true)
        confirmation.assertTextContains("team@example.invalid", substring = true)
        confirmation.assertTextContains("hidden@example.invalid", substring = true)
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithText("Body").assertExists()
        ui.runOnIdle {
            assertNull(api.saved)
            assertTrue(seed.session?.error.isNullOrEmpty())
        }
    }

    private class Capture : MailApi {
        override val demo = false
        @Volatile var saved: JSONObject? = null
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (path.startsWith("/search/contacts")) return json("contacts" to JSONArray())
            check(method == "POST" && path == "/mail/draft")
            saved = checkNotNull(body)
            return json("folder" to "Drafts", "uid" to 5)
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected draft download")
    }

    @Test fun selectingTextAndFormattingSavesRichHtml() {
        val api = Capture()
        val seed = ComposeSeed(to = "team@example.invalid", subject = "Design", text = "Studio")
        ui.setContent { MaterialExpressiveTheme {
            ComposerScreen(api, listOf(account), seed, {}, {})
        } }
        ui.waitUntil(10000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3 }
        ui.onNodeWithContentDescription("서식").assertIsDisplayed()
        // New messages initially focus To. Wait for that transition, then move focus
        // to the body before asking the input service to select its contents.
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        val body = ui.onNodeWithText("Studio")
        body.performSemanticsAction(SemanticsActions.RequestFocus)
        body.assertIsFocused()
        val selection = TextRange(0, 6)
        body.performTextInputSelection(selection)
        ui.onNodeWithText("Studio").assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, selection))
        ui.onNodeWithContentDescription("굵게").performSemanticsAction(SemanticsActions.OnClick)
            .assertIsOn()
        ui.onNodeWithContentDescription("추가 서식 도구").performClick()
        ui.onNodeWithText("임시 저장").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10000) { api.saved != null }
        val data = checkNotNull(api.saved)
        assertTrue(data.getBoolean("bodyIsHtml"))
        assertEquals("<strong>Studio</strong>", data.str("body"))
        assertEquals("team@example.invalid", data.getJSONArray("to").getString(0))
    }

    @Test fun templateInsertionUsesSelectionAndKeepsExistingSubject() {
        val api = SampleMailbox()
        val seed = ComposeSeed(subject = "Original subject", text = "Hello")
        ui.setContent { MaterialExpressiveTheme {
            ComposerScreen(api, listOf(account), seed, {}, {})
        } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Hello").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Hello").performTextInputSelection(TextRange(0, 5))
        ui.onNodeWithContentDescription("추가 서식 도구").performClick()
        ui.onNodeWithContentDescription("템플릿 삽입").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10000) { ui.onAllNodesWithText("일정 확인").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Original subject").assertExists()
        ui.onNodeWithText("Hello").assertExists()
        ui.onNode(hasText("일정 확인") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("안녕하세요.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Original subject").assertExists()
        ui.onNodeWithText("Hello", substring = true).assertDoesNotExist()
        ui.onNodeWithText("{{date.", substring = true).assertDoesNotExist()
    }

    @Test fun disabledTemplatePluginCanBeEnabledAndReloaded() {
        val api = object : MailApi {
            override val demo = false
            var active = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                if (method == "PATCH" && path == "/plugins/templates") {
                    active = checkNotNull(body).getBoolean("activated")
                    return json("activated" to active)
                }
                check(method == "GET" && path == "/templates")
                if (!active) throw ApiError(403, json("error" to "Templates plugin is disabled"))
                return JSONArray().put(json("name" to "문의 답변", "id" to "template-1"))
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected attachment")
        }
        ui.setContent { MaterialExpressiveTheme { TemplatesLibrary(api, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("사용 설정").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("사용 설정").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("문의 답변").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("새 템플릿").assertHasClickAction()
        ui.onNodeWithText("사용 설정").assertDoesNotExist()
    }
}
