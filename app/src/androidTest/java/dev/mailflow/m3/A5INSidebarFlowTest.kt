package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class A5INSidebarFlowTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox

    private class ScheduledCountsApi(val inner: UnifiedInboxApi) : MailApi by inner {
        var pending = 0
        var attention = 0
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            val result = inner.request(method, path, body, idempotencyKey)
            if (path == "/mail/unread-counts" && result is JSONObject) {
                result.put("scheduled", json("pending" to pending, "attention" to attention))
            }
            return result
        }
    }

    private fun mount(api: ScheduledCountsApi) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.inner.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.inner.prepare()
                api.inner.sample.request("PATCH", "/auth/preferences",
                    json("expandedAccounts" to json("studio" to false, "other" to false)))
                mail.load()
            }
            MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                Box(Modifier.width(360.dp).fillMaxHeight()) {
                    InboxSidebarContent(mail, {})
                }
            }
        }
        ui.waitUntil(10000) { mail.accounts.size == 2 && !mail.loading }
    }

    @Test fun scheduledRowSelectionAndVisibilityFollowCountsAndPage() {
        val inner = UnifiedInboxApi(global = false)
        val api = ScheduledCountsApi(inner)
        mount(api)
        ui.waitUntil(5000) { ui.onAllNodesWithText("스튜디오").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(ui.onAllNodesWithText(tr("예약 메일함")).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(tr("별표편지함")).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(folderName("Snoozed")).fetchSemanticsNodes().isEmpty())

        ui.runOnIdle { mail.page = Page.SCHEDULED }
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("예약 메일함")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("예약 메일함")).assertIsSelected()

        ui.runOnIdle { mail.page = Page.MAIL }
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("예약 메일함")).fetchSemanticsNodes().isEmpty() }

        ui.runOnIdle {
            api.pending = 1
            mail.load()
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("예약 메일함")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("예약 메일함")).assertIsNotSelected()
    }
}
