package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MailboxStabilityTest {
    @get:Rule val ui = createComposeRule()
    private val sample = SampleMailbox()
    private lateinit var mail: Mailbox
    private var pauseList: CompletableDeferred<Unit>? = null
    private var pauseStar: CompletableDeferred<Unit>? = null
    private var tagError = false
    private var withTag = false
    private var tagCalls = 0
    private var starCalls = 0
    private var listCalls = 0
    private val api = object : MailApi by sample {
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "GET" && path.startsWith("/tags/messages?")) {
                tagCalls++
                if (tagError) error("tag request failed")
                return if (!withTag) JSONObject() else json(
                    "1" to JSONArray().put(json("id" to "label", "name" to "Label", "color" to "#008800"))
                )
            }
            if (method == "POST" && path.endsWith("/bulk-star")) {
                starCalls++
                pauseStar?.await()
                error("late star failure")
            }
            if (method == "GET" && path.startsWith("/mail/messages?")) {
                listCalls++
                pauseList?.await()
                val result = sample.request(method, path, body, idempotencyKey) as JSONObject
                val rows = result.getJSONArray("messages")
                if (rows.length() > 1) {
                    repeat(30) { i ->
                        rows.put(JSONObject(rows.getJSONObject(1).toString()).put("id", "extra$i")
                            .put("subject", "Extra $i").put("thread_id", "thread$i"))
                    }
                    result.put("total", rows.length())
                }
                return result
            }
            return sample.request(method, path, body, idempotencyKey)
        }
    }

    private fun start() {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) { MailboxHost(mail, {}, {}) }
        }
        ui.waitUntil(10000) { !mail.loading && mail.messages.isNotEmpty() }
        ui.waitForIdle()
    }

    private fun y(text: String) = ui.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
    private fun scroll(index: Int) = ui.onNode(hasScrollToIndexAction()).performScrollToIndex(index)

    private fun assertStable(text: String) {
        val rows = mail.messages.map { it.id }
        val rest = y(text)
        val calls = listCalls
        val pause = CompletableDeferred<Unit>()
        ui.runOnIdle { pauseList = pause; mail.refresh() }
        ui.waitUntil(5000) { listCalls > calls && mail.loading }
        val loading = y(text)
        pause.complete(Unit)
        ui.waitUntil(5000) { !mail.loading }
        val after = y(text)
        assertEquals(rows, mail.messages.map { it.id })
        assertEquals(listOf(rest, rest), listOf(loading, after))
    }

    @Test fun sameRowsKeepPositionAtTopMiddleAndEnd() {
        start()
        repeat(3) { assertStable(mail.messages.first().subject) }
        scroll(17)
        assertStable(mail.messages[17].subject)
        scroll(mail.messages.size)
        assertStable(mail.messages.last().subject)
    }

    @Test fun failedTagBatchKeepsRowsButSuccessfulRemovalClearsTag() {
        withTag = true
        start()
        ui.waitUntil(5000) { mail.tags["1"]?.size == 1 }
        val text = mail.messages[1].subject
        val top = y(text)
        val calls = tagCalls
        ui.runOnIdle { tagError = true; mail.refreshTags() }
        ui.waitUntil(5000) { tagCalls > calls }
        assertEquals(top, y(text))
        assertEquals("label", mail.tags["1"]?.single()?.id)
        ui.runOnIdle { tagError = false; mail.refreshTags() }
        ui.waitUntil(5000) { tagCalls > calls + 1 }
        assertEquals(top, y(text))
        ui.runOnIdle { withTag = false; mail.refreshTags() }
        ui.waitUntil(5000) { "1" !in mail.tags }
    }

    @Test fun recyclingRowsKeepsSelectionAndRangeAnchor() {
        start()
        ui.runOnIdle { mail.startRowSelection() }
        scroll(23)
        ui.runOnIdle { assertTrue(mail.rowSelectionActive()); mail.selectOnlyRow(mail.messages[1]) }
        scroll(0)
        scroll(23)
        ui.runOnIdle {
            assertEquals(1, rowState(mail).anchorIndex)
            mail.toggleRowSelection(mail.messages[23], range = true)
            assertEquals(mail.messages.subList(1, 24).map { it.id }.toSet(), mail.selection)
        }
    }

    @Test fun failedStarNeverRestoresPreviousFolderWhileOffline() {
        start()
        val request = CompletableDeferred<Unit>()
        ui.runOnIdle {
            pauseStar = request
            mail.flag(listOf(mail.messages.first { !it.starred && !mail.isThreadRow(it) }), "star", true)
        }
        ui.waitUntil(5000) { starCalls == 1 }
        ui.runOnIdle { mail.navigate(MailQuery(account = "studio", folder = "Projects")) }
        ui.waitUntil(5000) { !mail.loading && mail.query.folder == "Projects" }
        ui.runOnIdle {
            assertTrue(mail.messages.isEmpty())
            pauseList = CompletableDeferred()
            request.complete(Unit)
        }
        ui.waitUntil(5000) { mail.snackbar.currentSnackbarData != null }
        ui.runOnIdle {
            assertTrue(mail.messages.isEmpty())
            assertNull(mail.current)
            pauseList?.complete(Unit)
        }
    }

    @Test fun returningFromSettingsAndComposerKeepsTheSameLastRow() {
        start()
        scroll(mail.messages.size)
        val last = mail.messages.last().subject
        val top = y(last)
        ui.runOnIdle { mail.page = Page.SETTINGS }
        ui.onNodeWithContentDescription("설정 검색").assertIsDisplayed()
        ui.runOnIdle { mail.previousPage() }
        assertEquals(top, y(last))
        ui.runOnIdle { mail.compose() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("새 메일").fetchSemanticsNodes().isNotEmpty() }
        val original = mail.composing
        ui.runOnIdle { mail.compose(to = "other@example.invalid") }
        assertSame(original, mail.composing)
        ui.runOnIdle { mail.composing = null }
        assertEquals(top, y(last))
    }
}
