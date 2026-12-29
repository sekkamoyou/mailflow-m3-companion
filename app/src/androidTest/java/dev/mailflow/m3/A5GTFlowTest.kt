package dev.mailflow.m3

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.OutputStream
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class A5GTFlowTest {
    @get:Rule val ui = createComposeRule()

    private class TodoistFlowApi : MailApi {
        override val demo = false
        var connected = false
        var lastTask: JSONObject? = null
        val calls = mutableListOf<Pair<String, JSONObject?>>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(path to body?.let { JSONObject(it.toString()) })
            return when (path) {
                "/todoist/status" -> json("connected" to connected)
                "/todoist/connect" -> { connected = true; json("ok" to true) }
                "/todoist/disconnect" -> { connected = false; json("ok" to true) }
                "/todoist/projects" -> JSONArray().put(json("id" to "p1", "name" to "Work"))
                "/todoist/labels" -> JSONArray().put(json("name" to "urgent"))
                "/todoist/tasks" -> {
                    lastTask = body?.let { JSONObject(it.toString()) }
                    json("id" to "task1", "url" to "https://app.todoist.com/app/task/task1")
                }
                else -> json()
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun headerBadgesShowStateNamesInsteadOfAgingLabels() {
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.request("PATCH", "/plugins/gtd", json("activated" to true))
                api.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
                api.request("POST", "/gtd/classify", json("messageId" to "2", "state" to "watch"))
                mail.load()
            }
            MaterialExpressiveTheme {
                mail.messages.firstOrNull { it.id == "2" }?.let { GtdMessageHeader(mail, it) }
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(gtdNames.getValue("watch")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(gtdNames.getValue("watch")).assertIsDisplayed()
        assertTrue(ui.onAllNodesWithText("⏱", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun gtdSettingsBlockIsHiddenWhilePluginIsInactive() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("gtd-settings", Context.MODE_PRIVATE).edit().clear().commit()
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                Column(Modifier.fillMaxSize()) { GtdSettingsBlock(mail) }
            }
        }
        ui.onNodeWithText("GTD").assertDoesNotExist()
        ui.runOnIdle {
            mail.scope.launch {
                api.request("PATCH", "/plugins/gtd", json("activated" to true))
                mail.load()
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("GTD").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("GTD").assertIsDisplayed()
        ui.onNodeWithText("이 계정의 GTD 분류").assertDoesNotExist()
    }

    @Test fun gtdActionSheetClassifiesThroughTheClassifyEndpoint() {
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        var closed = 0
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                GtdActions(mail, json("id" to "1", "account_id" to "studio", "subject" to "Design review",
                    "from_email" to "design@example.invalid"), close = { closed++ })
            }
        }
        ui.waitUntil(8000) {
            ui.onAllNodesWithText(gtdNames.getValue("watch")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(gtdNames.getValue("watch")).performScrollTo().performClick()
        ui.waitUntil(8000) { closed == 1 }
        ui.runOnIdle {
            val meta = runCatching {
                kotlinx.coroutines.runBlocking {
                    api.request("POST", "/gtd/metadata", json("accountId" to "studio",
                        "messageIds" to JSONArray().put("1"))) as JSONObject
                }
            }.getOrThrow()
            assertEquals(listOf("watch"), gtdMetadataStates(meta, "1"))
        }
    }

    @Test fun folderFieldsOnlyAppearAfterAccountGtdIsEnabled() {
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.request("PATCH", "/plugins/gtd", json("activated" to true))
                mail.load()
            }
            MaterialExpressiveTheme { GtdSettings(mail) {} }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("이 계정의 GTD 분류").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("폴더 저장").assertDoesNotExist()
        ui.onNodeWithText("이 계정의 GTD 분류").performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("폴더 저장").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("폴더 저장").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertTrue(mail.accounts.single().optBoolean("gtd_enabled")) }
    }

    private fun pressVisible(label: String) {
        ui.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    }

    @Test fun inboxDoneUsesHoverAndMenuAndFinishesAfterTheRowDisappears() {
        val sample = UnifiedInboxApi(tasks = true)
        val started = kotlinx.coroutines.CompletableDeferred<String>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = object : MailApi by sample {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                if (method == "POST" && path == "/gtd/done") {
                    started.complete(requireNotNull(body).id)
                    finish.await()
                    return json("ok" to true)
                }
                return sample.request(method, path, body, idempotencyKey)
            }
        }
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { sample.prepare(); mail.load() }
            MaterialExpressiveTheme {
                mail.messages.firstOrNull { it.id == "1" }?.let { MessageRow(mail, it) }
            }
        }
        val row = ui.onNodeWithText(tr("디자인 검토 일정"))
        val done = tr("완료로 표시")
        ui.waitUntil(10000) { mail.messages.any { it.id == "1" } }
        ui.onNodeWithContentDescription(done).assertDoesNotExist()
        row.performMouseInput { enter(center) }
        ui.onNodeWithContentDescription(done).assertIsDisplayed()
        row.performMouseInput { exit() }
        ui.onNodeWithContentDescription(done).assertDoesNotExist()
        ui.onNodeWithContentDescription(tr("메일 메뉴")).performClick()
        ui.onNodeWithText(done).performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(5000) { started.isCompleted }
        kotlinx.coroutines.runBlocking { assertEquals("1", started.await()) }
        row.assertDoesNotExist()
        assertTrue(GtdInboxDone.contains("1"))
        val before = sample.paths.size
        finish.complete(Unit)
        ui.waitUntil(5000) { sample.paths.drop(before).any { it.startsWith("/mail/messages?") } }
        ui.waitUntil(5000) { !GtdInboxDone.contains("1") }
    }

    @Test fun folderSaveDisplaysServerRejectedStatesAndResetsFields() {
        val sample = SampleMailbox()
        kotlinx.coroutines.runBlocking {
            sample.request("PATCH", "/plugins/gtd", json("activated" to true))
            sample.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
        }
        val api = object : MailApi by sample {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                if (method == "PUT" && path == "/accounts/studio" && body?.has("gtd_folders") == true) {
                    return json(
                        "id" to "studio", "email_address" to "studio@example.invalid",
                        "enabled" to true, "gtd_enabled" to true, "gtd_folders" to JSONObject(),
                        "gtd_folders_rejected" to JSONArray().put("todo")
                    )
                }
                return sample.request(method, path, body, idempotencyKey)
            }
        }
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            MaterialExpressiveTheme { GtdSettings(mail) {} }
        }
        ui.waitUntil(10000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size >= 5 }
        ui.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextReplacement("Work/../Todo")
        pressVisible("폴더 저장")
        val message = tr("일부 폴더 이름이 잘못되어 기본값({1})으로 재설정되었습니다.", tr("할 일"))
        ui.waitUntil(10000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(message).performScrollTo().assertIsDisplayed()
        ui.onAllNodes(hasSetTextAction())[0].assertTextContains("Todo")
    }

    @Test fun gtdInboxRowOpensMessageWithoutLeavingInbox() {
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        lateinit var state: InboxGtdState
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.request("PATCH", "/plugins/gtd", json("activated" to true))
                api.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
                api.request("POST", "/gtd/classify", json("messageId" to "1", "state" to "todo"))
                mail.load()
            }
            MaterialExpressiveTheme {
                state = rememberInboxGtd(mail)
                Column(Modifier.fillMaxSize()) {
                    InboxFilters(mail, state, wide = false)
                    if (state.active) InboxGtdContent(state, Modifier.weight(1f))
                }
            }
        }
        ui.waitUntil(10000) { state.visible && state.sections != null }
        ui.onNodeWithText(gtdNames.getValue("todo")).performClick()
        ui.waitUntil(5000) { state.active }
        ui.waitUntil(8000) { ui.onAllNodesWithText(tr("디자인 검토 일정")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("디자인 검토 일정")).performClick()
        ui.waitUntil(8000) { mail.current?.id == "1" }
        ui.runOnIdle {
            assertEquals("INBOX", mail.query.folder)
            assertEquals(Page.MAIL, mail.page)
        }
    }

    @Test fun todoistTaskCreatesWithChosenProjectLabelPriorityAndDue() {
        val api = TodoistFlowApi().apply { connected = true }
        lateinit var mail: Mailbox
        var openedUrl = ""
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) { openedUrl = uri }
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, json("id" to "u"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                    TodoistTask(
                        mail,
                        json("id" to "m1", "account_id" to "a", "subject" to "Prepare slides",
                            "message_id" to "<m1@x>"),
                        {}
                    )
                }
            }
        }
        ui.waitUntil(8000) { ui.onAllNodesWithText("작업 만들기").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasSetTextAction())[0].assertTextContains("Prepare slides")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("Follow up with design")
        ui.onAllNodes(hasSetTextAction())[2].performTextInput("2027-01-23")
        pressVisible("받은편지함")
        ui.onNodeWithText("Work").performClick()
        pressVisible("urgent")
        pressVisible("우선순위 없음")
        ui.onNodeWithText("높음").performClick()
        pressVisible("작업 만들기")
        ui.waitUntil(8000) {
            ui.onAllNodesWithText("Todoist에서 생성된 작업").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Todoist에서 열기").performScrollTo().performClick()
        ui.waitUntil(5000) { openedUrl.isNotEmpty() }
        assertEquals("https://app.todoist.com/app/task/task1", openedUrl)
        val task = api.lastTask!!
        assertEquals("Prepare slides", task.str("content"))
        assertTrue(task.str("description").startsWith("Follow up with design"))
        assertEquals("p1", task.str("project_id"))
        assertEquals("urgent", task.getJSONArray("labels").getString(0))
        assertEquals(3, task.getInt("priority"))
        assertEquals("2027-01-23", task.str("due_date"))
    }

    @Test fun todoistTaskCancelClosesWithoutCreating() {
        val api = TodoistFlowApi().apply { connected = true }
        lateinit var mail: Mailbox
        var closed = 0
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, json("id" to "u"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                TodoistTask(mail, json("id" to "m2", "subject" to "Do not create"), { closed++ })
            }
        }
        ui.waitUntil(8000) { ui.onAllNodesWithText("작업 만들기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("취소").performScrollTo().performClick()
        ui.waitUntil(5000) { closed == 1 }
        assertTrue(api.calls.none { it.first == "/todoist/tasks" })
    }

    @Test fun todoistSettingsConnectsAndDisconnects() {
        val api = TodoistFlowApi()
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, json("id" to "u"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { TodoistSettings(mail) {} }
        }
        ui.waitUntil(8000) { ui.onAllNodesWithText("개인 API 토큰").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Todoist 설정 → 통합 → 개발자에서 토큰을 찾으세요").assertExists()
        ui.onNode(hasSetTextAction()).performTextInput("secret-token")
        ui.onNodeWithText("연결").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("Todoist 연결됨").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("secret-token", api.calls.last { it.first == "/todoist/connect" }.second?.str("token"))
        ui.onNodeWithText("연결 해제").performClick()
        ui.onNode(hasText("Todoist 연결을 해제할까요?") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("연결 해제") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("개인 API 토큰").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.calls.any { it.first == "/todoist/disconnect" })
        assertFalse(api.connected)
    }
}
