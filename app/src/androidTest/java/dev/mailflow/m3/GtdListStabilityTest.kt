package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GtdListStabilityTest {
    @get:Rule val ui = createComposeRule()

    private class DelayedApi(val sample: UnifiedInboxApi = UnifiedInboxApi(tasks = true)) : MailApi by sample {
        var sectionsGate: CompletableDeferred<Unit>? = null
        val sectionsStarted = CompletableDeferred<Unit>()
        val inboxStarted = CompletableDeferred<Unit>()
        val inboxFinish = CompletableDeferred<Unit>()
        private var done = false

        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (path.startsWith("/gtd/sections?")) {
                sectionsGate?.let {
                    sectionsStarted.complete(Unit)
                    it.await()
                }
                val rows = JSONArray()
                repeat(40) { index ->
                    rows.put(json("id" to "task-$index", "account_id" to "studio",
                        "subject" to "Task $index", "from_name" to "Studio", "is_read" to true))
                }
                return json("sections" to json("todo" to json("threads" to rows, "total" to rows.length())))
            }
            if (path == "/gtd/done" && method == "POST") {
                done = true
                return json("ok" to true)
            }
            if (done && path.startsWith("/mail/messages?")) {
                inboxStarted.complete(Unit)
                inboxFinish.await()
                return json("messages" to JSONArray(), "total" to 0)
            }
            return sample.request(method, path, body, idempotencyKey)
        }
    }

    private val api = DelayedApi()
    private lateinit var mail: Mailbox

    private fun mount(content: @Composable () -> Unit) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.sample.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.sample.prepare()
                mail.load()
            }
            MaterialExpressiveTheme { content() }
        }
        ui.waitUntil(10000) { !mail.loading && mail.messages.any { it.id == "1" } }
    }

    private fun top(index: Int) = ui.onNodeWithText("Task $index").fetchSemanticsNode().boundsInRoot.top

    @Test fun inboxKeepsAnchorDuringRefreshErrorRetryAndReaderReturn() {
        lateinit var inbox: InboxGtdState
        mount {
            inbox = rememberInboxGtd(mail)
            if (mail.current == null) InboxGtdContent(inbox) else Text("Reading")
        }
        ui.waitUntil(5000) { inbox.sections != null }
        ui.runOnIdle { inbox.select("todo") }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(14)
        val y = top(15)
        val gate = CompletableDeferred<Unit>()
        ui.runOnIdle {
            api.sectionsGate = gate
            inbox.reload()
        }
        ui.waitUntil(5000) { inbox.loading }
        assertEquals(y, top(15), 0.5f)
        gate.completeExceptionally(IllegalStateException("offline"))
        ui.waitUntil(5000) { inbox.error.isNotBlank() }
        assertEquals(y, top(15), 0.5f)
        ui.runOnIdle { api.sectionsGate = null }
        ui.onNodeWithText(tr("다시 시도")).performClick()
        ui.waitUntil(5000) { !inbox.loading && inbox.error.isBlank() }
        assertEquals(y, top(15), 0.5f)

        ui.runOnIdle { mail.open(mail.messages.first { it.id == "1" }) }
        ui.onNodeWithText("Reading").assertIsDisplayed()
        ui.onNodeWithText("Task 15").assertDoesNotExist()
        ui.runOnIdle { mail.closeMessage() }
        assertEquals(y, top(15), 0.5f)
        ui.runOnIdle { assertEquals(14, inbox.listState.firstVisibleItemIndex) }
    }

    @Test fun fullListRefreshDoesNotMoveTheRows() {
        mount { GtdScreen(mail) {} }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Task 0").fetchSemanticsNodes().isNotEmpty() }
        val y = top(0)
        val gate = CompletableDeferred<Unit>()
        ui.runOnIdle { api.sectionsGate = gate }
        ui.onNodeWithContentDescription(tr("목록 새로고침")).performClick()
        ui.onNodeWithContentDescription(tr("목록 새로고침")).assertIsNotEnabled()
        assertEquals(y, top(0), 0.5f)
        gate.complete(Unit)
        ui.onNodeWithContentDescription(tr("목록 새로고침")).assertIsEnabled()
        assertEquals(y, top(0), 0.5f)
    }

    @Test fun desktopPanelRefreshAndDismissKeepSectionAtSameHeight() {
        mount { GtdDesktopPanel(mail) }
        val label = tr("{1} 전환", gtdSectionLabel("todo"))
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
        val header = ui.onNodeWithContentDescription(label)
        val y = header.fetchSemanticsNode().boundsInRoot.top
        val gate = CompletableDeferred<Unit>()
        ui.runOnIdle {
            api.sectionsGate = gate
            GtdOpenTracker.revision++
        }
        ui.waitUntil(5000) { api.sectionsStarted.isCompleted }
        assertEquals(y, header.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        gate.completeExceptionally(IllegalStateException("offline"))
        ui.onNodeWithText(tr("다시 시도")).assertIsDisplayed()
        assertEquals(y, header.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        ui.onNodeWithContentDescription(tr("닫기")).performClick()
        ui.onNodeWithText(tr("다시 시도")).assertDoesNotExist()
        assertEquals(y, header.fetchSemanticsNode().boundsInRoot.top, 0.5f)
    }

    @Test fun doneDoesNotRevealOldInboxRowWhileRefreshIsBlocked() {
        mount {
            mail.messages.firstOrNull { it.id == "1" }?.let { MessageRow(mail, it) }
        }
        val subject = tr("디자인 검토 일정")
        ui.onNodeWithText(subject).assertIsDisplayed()
        ui.runOnIdle {
            val row = mail.messages.first { it.id == "1" }
            mail.scope.launch { gtdCompleteInboxRow(mail, row) }
        }
        ui.waitUntil(5000) { api.inboxStarted.isCompleted }
        ui.mainClock.advanceTimeBy(1800)
        ui.runOnIdle {
            assertTrue(mail.loading)
            assertTrue(GtdInboxDone.contains("1"))
            assertTrue(mail.messages.any { it.id == "1" })
        }
        ui.onNodeWithText(subject).assertDoesNotExist()
        api.inboxFinish.complete(Unit)
        ui.waitUntil(5000) { !mail.loading && !GtdInboxDone.contains("1") }
        ui.runOnIdle { assertTrue(mail.messages.isEmpty()) }
    }
}
