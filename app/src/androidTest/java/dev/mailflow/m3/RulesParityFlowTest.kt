package dev.mailflow.m3

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.io.OutputStream
import java.net.URLDecoder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RulesParityFlowTest {
    @get:Rule val ui = createComposeRule()

    private class CleanupFixture : MailApi {
        val writes = mutableListOf<Pair<String, JSONObject>>()
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method != "GET") writes.add(path to (body ?: JSONObject()))
            return when {
                path.startsWith("/mail/mailbox-usage") -> json(
                    "accountId" to "acct", "inboxTotal" to 10, "bulkTotal" to 4, "archiveAvailable" to false,
                    "tier1Senders" to JSONArray(listOf(
                        json("fromEmail" to "a@example.org", "fromName" to "Alpha", "count" to 2),
                        json("fromEmail" to "b@example.org", "fromName" to "", "count" to 2))),
                    "tier2Keywords" to JSONArray(listOf(json("keyword" to "sale", "count" to 1))))
                path.startsWith("/mail/cleanup-preview") -> {
                    val email = URLDecoder.decode(path.substringAfter("fromEmail=").substringBefore("&"), "UTF-8")
                    json("accountId" to "acct", "fromEmail" to email, "count" to 2,
                        "ids" to JSONArray(listOf("$email-1", "$email-2")))
                }
                path == "/mail/messages/bulk-delete" || path == "/mail/messages/bulk-archive" -> {
                    val ids = checkNotNull(body).getJSONArray("ids")
                    val key = if (path.endsWith("archive")) "archived" else "deleted"
                    json("ok" to true, key to ids)
                }
                path == "/accounts/acct/folders" -> JSONArray()
                path.startsWith("/mail/messages") -> json("messages" to JSONArray(), "total" to 0, "has_more" to false)
                path == "/mail/unread-counts" -> JSONObject()
                else -> error("Unexpected request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun bulkCleanupUsesCommonTrashActionOnceAndReportsProgress() {
        val api = CleanupFixture()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "test"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                FolderUsage(mail, json("id" to "acct", "email_address" to "me@example.org")) {}
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("정리 작업").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("전체 10개 중 대량 메일 4개 (40%)").assertIsDisplayed()
        ui.onNodeWithText("이 계정에는 보관 폴더가 없으므로 휴지통으로 이동만 가능합니다.").assertIsDisplayed()
        ui.onNodeWithText("휴지통이 없는 계정은 삭제한 메일을 복구할 수 없습니다.").assertIsDisplayed()
        ui.onNodeWithText("모든 발신자 선택").performClick()
        ui.onNodeWithText("휴지통으로 이동 (2)").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("휴지통으로 이동할까요?").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("휴지통으로 이동") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("메일 4개 중 4개를 처리했습니다.").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle {
            assertEquals(2, api.writes.size)
            assertTrue(api.writes.all { it.first == "/mail/messages/bulk-delete" })
            assertTrue(api.writes.all { it.second.getJSONArray("ids").length() == 2 })
        }
    }

    @Test fun automaticSpamBadgeShowsScoreAndOpensExplanationOnlyWhenNotOverridden() {
        var clicked = 0
        ui.setContent {
            MaterialExpressiveTheme {
                Column {
                    SpamAutoBadge(json("id" to "1", "spam_verdict" to "spam", "spam_score_ml" to 0.98),
                        onClick = { clicked++ })
                    SpamAutoBadge(json("id" to "2", "spam_verdict" to "spam", "spam_score_ml" to 0.98,
                        "spam_user_override" to "spam"), onClick = { clicked++ })
                }
            }
        }
        ui.onNodeWithText("스팸 인덱스 98%").assertIsDisplayed()
        ui.onAllNodesWithText("스팸 인덱스 98%").assertCountEquals(1)
        ui.onNodeWithContentDescription(tr("스팸으로 자동 분류됨 - 자세한 내용을 보려면 클릭하세요.")).performClick()
        ui.runOnIdle { assertEquals(1, clicked) }
    }
}
