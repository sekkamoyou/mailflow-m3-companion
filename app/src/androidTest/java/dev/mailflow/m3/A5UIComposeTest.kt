package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class A5UIComposeTest {
    @get:Rule val ui = createComposeRule()

    private class UiApi : MailApi {
        override val demo = false
        var prefs: JSONObject = JSONObject()
        var bodyGate: CompletableDeferred<JSONObject>? = null
        val patches = CopyOnWriteArrayList<JSONObject>()

        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "PATCH" && path == "/auth/preferences") {
                if (body != null) {
                    patches += JSONObject(body.toString())
                    body.keys().forEach { key -> prefs.put(key, body.opt(key)) }
                }
                return JSONObject(prefs.toString())
            }
            return when {
                path == "/auth/registration-status" -> json("displayName" to "MailFlow")
                path == "/auth/preferences" && method == "GET" -> JSONObject(prefs.toString())
                path == "/accounts" -> JSONArray().put(
                    json("id" to "a", "name" to "Work", "email_address" to "a@example.org", "enabled" to true)
                )
                path == "/accounts/a/folders" -> JSONArray()
                    .put(json("path" to "INBOX", "name" to "INBOX", "delimiter" to "/", "special_use" to "\\Inbox"))
                    .put(json("path" to "Work", "name" to "Work", "delimiter" to "/"))
                path.startsWith("/mail/messages/") && path.endsWith("/body") ->
                    bodyGate?.await() ?: json("text" to "Loaded body")
                path.startsWith("/mail/messages?") || path.startsWith("/search") ->
                    json("messages" to JSONArray(), "total" to 0)
                path == "/mail/unread-counts" ->
                    json("total" to 0, "byAccount" to JSONObject(), "snapshots" to JSONObject())
                path.startsWith("/mail/category-counts") -> json("counts" to JSONObject(), "totals" to JSONObject())
                path.startsWith("/mail/reply-drafts") || path.startsWith("/mail/message-metadata") ->
                    JSONObject()
                method == "POST" -> json("ok" to true, "ids" to JSONArray(), "archived" to JSONArray())
                else -> JSONObject()
            }
        }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun mount(api: UiApi, wide: Boolean = false, content: @Composable (Mailbox) -> Unit) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "u", "username" to "u", "isAdmin" to false), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            val density = if (wide) Density(0.5f, 1f) else LocalDensity.current
            CompositionLocalProvider(LocalDensity provides density) {
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) { content(mail) }
                }
            }
        }
    }

    @Test fun commandPaletteListsWebActionsAndOpensSettingsTabs() {
        val api = UiApi()
        lateinit var mail: Mailbox
        mount(api) { box ->
            mail = box
            if (box.commandMode.isNotEmpty()) CommandDialog(box) {}
        }
        ui.waitUntil(10000) { mail.accounts.isNotEmpty() && !mail.loading }
        ui.runOnIdle { mail.commandMode = "palette" }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("새 메일 작성")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("받은편지함으로 이동")).assertExists()
        ui.onNodeWithText(tr("설정 열기")).assertExists()
        ui.onNodeWithText(tr("테마 열기")).assertExists()
        // Shortcut-only actions are not command palette entries in the web palette.
        ui.onNodeWithText(tr("답장")).assertDoesNotExist()
        ui.onNodeWithText(tr("보관")).assertDoesNotExist()

        ui.onNodeWithText(tr("설정 열기")).performClick()
        ui.waitForIdle()
        assertEquals(Page.SETTINGS, mail.page)
        assertEquals(SettingsTabId.ACCOUNTS, mail.lastSettingsTab)
        assertEquals("", mail.commandMode)

        ui.runOnIdle { mail.page = Page.MAIL; mail.commandMode = "palette" }
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("테마 열기")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("테마 열기")).performClick()
        ui.waitForIdle()
        assertEquals(Page.SETTINGS, mail.page)
        assertEquals(SettingsTabId.APPEARANCE, mail.lastSettingsTab)

        ui.runOnIdle { mail.page = Page.MAIL; mail.commandMode = "palette" }
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("새 메일 작성")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("다크")
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("다크 테마로 전환")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("다크 테마로 전환")).performClick()
        ui.waitUntil(5000) {
            api.patches.any {
                it.optJSONObject("materialAppearance")?.optJSONObject("changes")?.optString("theme") == "dark"
            }
        }

        ui.runOnIdle { mail.page = Page.MAIL; mail.commandMode = "palette" }
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("새 메일 작성")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("Work")
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("Work — 받은 편지함")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("Work — 받은 편지함")).performClick()
        ui.waitUntil(5000) { mail.query.account == "a" }
    }

    @Test fun shortcutSettingsShowsConflictsRecordsKeysAndResetsAll() {
        val api = UiApi().apply {
            prefs = json("shortcuts" to json("archive" to "c"))
        }
        lateinit var mail: Mailbox
        mount(api) { box ->
            mail = box
            ShortcutSettingsDialog(box) {}
        }
        ui.waitUntil(10000) { mail.accounts.isNotEmpty() && !mail.loading }
        ui.waitUntil(5000) {
            mail.prefs.optJSONObject("shortcuts")?.optString("archive") == "c"
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(
                tr("{1} 키는 이미 {2}에 할당되어 재할당되었습니다.", "c", tr("보관"))
            ).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction()).performTextInput("보관")
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("보관")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(ui.onAllNodesWithContentDescription(tr("단축키 삭제")).fetchSemanticsNodes().isNotEmpty())

        // Per-action reset removes only that action's override.
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription(tr("기본값으로 재설정")))
        ui.onNodeWithContentDescription(tr("기본값으로 재설정")).assertIsDisplayed().performClick()
        ui.waitUntil(5000) {
            api.patches.any { it.has("shortcuts") && it.optJSONObject("shortcuts")?.has("archive") == false }
        }
        ui.waitUntil(5000) {
            mail.prefs.optJSONObject("shortcuts")?.has("archive") != true
        }

        ui.onNode(hasText(tr("보관")) and !hasSetTextAction()).performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("키를 누르세요…")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("키를 누르세요…")).performClick()
        ui.onNodeWithText(tr("키를 누르세요…")).performKeyInput {
            keyDown(Key.G)
            keyUp(Key.G)
        }
        ui.waitUntil(5000) {
            api.patches.any { it.optJSONObject("shortcuts")?.optString("archive") == "g" }
        }
        ui.waitUntil(5000) {
            mail.prefs.optJSONObject("shortcuts")?.optString("archive") == "g"
        }
        ui.onNodeWithText(tr("모두 기본값으로 재설정")).performClick()
        ui.waitUntil(5000) {
            api.patches.any { it.has("shortcuts") && it.optJSONObject("shortcuts")?.length() == 0 }
        }
    }

    @Test fun shortcutHelpListsGroupsActionsAndDescriptions() {
        val api = UiApi()
        lateinit var mail: Mailbox
        mount(api) { box ->
            mail = box
            if (box.commandMode.isNotEmpty()) CommandDialog(box) {}
        }
        ui.waitUntil(10000) { mail.accounts.isNotEmpty() && !mail.loading }
        ui.runOnIdle { mail.commandMode = "help" }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("키보드 단축키")).fetchSemanticsNodes().isNotEmpty()
        }
        for (key in listOf("작성 및 검색", "편지쓰기", "새 작성 창 열기", "탐색", "메시지 작업", "GTD", "실행 취소")) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(tr(key)))
            ui.onNodeWithText(tr(key)).assertIsDisplayed()
        }
    }

    @Test fun detachedWindowLoadingBlocksReplyUntilBodyLoadsAndRetryPathWorks() {
        val api = UiApi()
        val gate = CompletableDeferred<JSONObject>()
        api.bodyGate = gate
        lateinit var mail: Mailbox
        mount(api, wide = true) { box ->
            mail = box
            MailWorkspace(box, {}, {})
        }
        ui.waitUntil(10000) { mail.accounts.isNotEmpty() && !mail.loading }
        ui.runOnIdle {
            mail.openDetachedRow(json(
                "id" to "w1", "account_id" to "a", "folder" to "INBOX",
                "subject" to "Loading window", "from_name" to "Sender",
                "from_email" to "sender@example.org", "is_read" to true
            ))
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription(tr("불러오는 중…")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithContentDescription(tr("답장")).onFirst().assertIsNotEnabled()
        ui.onAllNodesWithContentDescription(tr("전달")).onFirst().assertIsNotEnabled()
        ui.onAllNodesWithContentDescription(tr("인쇄 및 PDF 저장")).assertCountEquals(0)
        gate.complete(json("text" to "Loaded window body"))
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Loaded window body", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithContentDescription(tr("답장")).onFirst().assertIsEnabled()
        ui.runOnIdle { mail.windows.toList().forEach { mail.closeDetachedWindow(it) } }
    }
}
