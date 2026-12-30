package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class RowMenuFlowTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox
    private val requests = CopyOnWriteArrayList<Pair<String, List<String>>>()

    private fun start(inline: Boolean = false, gtd: Boolean = false) {
        val sample = SampleMailbox()
        val api = object : MailApi by sample {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                if (method == "POST" && path.substringAfterLast('/') in setOf("bulk-star", "bulk-read", "bulk-archive")) {
                    val ids = requireNotNull(body).getJSONArray("ids")
                    requests.add(path.substringAfterLast('/') to (0 until ids.length()).map(ids::getString))
                }
                val result = sample.request(method, path, body, idempotencyKey)
                if (path == "/accounts" && method == "GET") {
                    val accounts = result as JSONArray
                    accounts.getJSONObject(0).put("categorization_enabled", true)
                    accounts.put(json("id" to "other", "name" to "other", "enabled" to true,
                        "email_address" to "other@example.invalid", "categorization_enabled" to false))
                }
                if (method == "GET" && path.startsWith("/mail/messages?")) {
                    val rows = (result as JSONObject).getJSONArray("messages")
                    rows.objects().first { it.id == "2" }.put("account_id", "other")
                    repeat(32) { index ->
                        rows.put(JSONObject(rows.getJSONObject(1).toString()).put("id", "extra$index")
                            .put("subject", "Extra $index").put("thread_id", "t$index"))
                    }
                    result.put("total", rows.length())
                }
                return result
            }
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                if (inline) sample.request("PATCH", "/auth/preferences", json("conversationMode" to "list"))
                if (gtd) {
                    sample.request("PATCH", "/plugins/gtd", json("activated" to true))
                    sample.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
                }
                mail.load()
            }
            MaterialExpressiveTheme { MailWorkspace(mail, {}, {}) }
        }
        ui.waitUntil(10000) { !mail.loading && mail.accounts.size == 2 && mail.messages.size > 32 }
        ui.waitForIdle()
    }

    private fun item(text: String) = ui.onNode(hasText(tr(text)) and hasAnyAncestor(isPopup()))
    private fun open(id: String) {
        val subject = mail.messages.first { it.id == id }.subject
        ui.onNodeWithText(subject).performMouseInput { rightClick() }
        ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun checkedRowStarAndReadOnlyPostTheClickedId() {
        start()
        ui.runOnIdle {
            mail.selectOnlyRow(mail.messages.first { it.id == "2" })
            mail.toggleRowSelection(mail.messages.first { it.id == "3" })
        }
        open("2")
        item("별표 삭제").performScrollTo().performClick()
        ui.waitUntil(5000) { requests.isNotEmpty() }
        assertEquals("bulk-star" to listOf("2"), requests.single())
        ui.runOnIdle { assertEquals(setOf("2", "3"), mail.selection) }
        open("3")
        item("안 읽음으로 표시").performScrollTo().performClick()
        ui.waitUntil(5000) { requests.size == 2 }
        assertEquals("bulk-read" to listOf("3"), requests.last())
    }

    @Test fun unifiedMenuUsesRowAccountAndRestoresParentAfterSubmenus() {
        start()
        assertEquals("", mail.query.account)
        open("1")
        item("분류 변경").performScrollTo().performClick()
        item("뉴스레터").assertExists()
        item("뒤로").performClick()
        item("분류 변경").assertIsDisplayed()
        item("메일 검색").performScrollTo().performClick()
        item("같은 제목의 메일 찾기").assertExists()
        item("뒤로").performClick()
        item("이동").performScrollTo().performClick()
        ui.onNode(hasText(tr("취소")) and hasAnyAncestor(isDialog())).performClick()
        item("이동").assertIsDisplayed()
        ui.runOnIdle { mail.startRowSelection(); mail.selectOnlyRow(mail.messages.first()) }
        ui.onNode(isPopup()).assertDoesNotExist()
        open("2")
        item("분류 변경").assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    @Test fun scrollingDoesNotResetEmptySelectionOrShiftAnchor() {
        start()
        val list = ui.onNode(hasScrollToIndexAction())
        ui.runOnIdle { mail.startRowSelection() }
        list.performScrollToIndex(23)
        ui.runOnIdle {
            assertTrue(mail.rowSelectionActive())
            assertTrue(mail.selection.isEmpty())
            mail.selectOnlyRow(mail.messages[23])
        }
        list.performScrollToIndex(0)
        ui.runOnIdle { assertEquals(23, rowState(mail).anchorIndex) }
    }

    @Test fun leavingMailDisposesTheSourceMenuAndRuleKeepsItsDisplayName() {
        start()
        val row = mail.messages.first()
        open(row.id)
        item("발신자 기준 규칙 만들기").performScrollTo().performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(Page.RULES, mail.page)
            assertEquals(row.str("from_email"), mail.ruleSender)
            assertEquals(row.str("from_name"), GtdRulePrefill.nameFor(mail.ruleSender))
        }
    }

    @Test fun archiveOnlyRemovesTheClickedMailButDeleteConfirmsTheCheckedSet() {
        start()
        ui.runOnIdle {
            mail.selectOnlyRow(mail.messages.first { it.id == "2" })
            mail.toggleRowSelection(mail.messages.first { it.id == "3" })
        }
        open("3")
        item("삭제").performScrollTo().performClick()
        ui.onNode(hasText(tr("메일 {1}개를 {2}할까요?", 2, tr("삭제"))) and hasAnyAncestor(isDialog())).assertExists()
        ui.onNode(hasText(tr("취소")) and hasAnyAncestor(isDialog())).performClick()
        open("3")
        item("보관").performScrollTo().performClick()
        ui.waitUntil(5000) { mail.messages.none { it.id == "3" } && mail.snackbar.currentSnackbarData != null }
        ui.runOnIdle {
            assertTrue(mail.messages.any { it.id == "2" })
            mail.snackbar.currentSnackbarData?.dismiss()
        }
        ui.waitUntil(5000) { requests.isNotEmpty() }
        assertEquals("bulk-archive" to listOf("3"), requests.single())
    }

    @Test fun inlineLongPressAndParentCollapseNeverRetargetTheMenu() {
        start(inline = true)
        ui.onNodeWithContentDescription(tr("대화 펼치기")).performClick()
        val subject = tr("시안 검토 요청")
        ui.waitUntil(5000) { ui.onAllNodesWithText(subject).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(subject).performTouchInput { longClick() }
        item(subject).assertIsDisplayed()
        item("선택").assertDoesNotExist()
        ui.runOnIdle { mail.collapseThread() }
        ui.onNode(isPopup()).assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    @Test fun gtdClassificationUsesClickedAccountAndRemovalCanBeCancelled() {
        start(gtd = true)
        open("1")
        item("업무 정리").performScrollTo().performClick()
        item("할 일").performScrollTo().performClick()
        ui.waitUntil(5000) { !mail.loading && mail.gtdIndex.labels["1"] == listOf("todo") }
        open("1")
        item("업무 정리").performScrollTo().performClick()
        item(tr("{1}에서 제거", tr("할 일"))).performScrollTo().performClick()
        ui.onNode(hasText(tr("취소")) and hasAnyAncestor(isDialog())).performClick()
        item("뒤로").performClick()
        ui.runOnIdle {
            assertEquals(listOf("todo"), mail.gtdIndex.labels["1"])
            mail.selectOnlyRow(mail.messages.first())
        }
        open("2")
        item("업무 정리").assertDoesNotExist()
    }
}
