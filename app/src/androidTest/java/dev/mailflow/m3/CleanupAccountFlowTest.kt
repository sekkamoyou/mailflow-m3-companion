package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CleanupAccountFlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun changingAccountClearsOldReportAndDoesNotWriteMessages() {
        val fixture = UnifiedInboxApi()
        val reads = CopyOnWriteArrayList<String>()
        val writes = CopyOnWriteArrayList<String>()
        val api = object : MailApi by fixture {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                if (method != "GET" && path.startsWith("/mail/")) writes.add(path)
                if (path.startsWith("/mail/mailbox-usage?")) {
                    val account = path.substringAfter("accountId=")
                    reads.add(account)
                    return json("accountId" to account, "inboxTotal" to 10, "bulkTotal" to 4,
                        "archiveAvailable" to true, "tier1Senders" to JSONArray().put(
                            json("fromEmail" to "$account@example.org", "count" to 4)))
                }
                return fixture.request(method, path, body, idempotencyKey)
            }
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, fixture.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { fixture.prepare(); mail.load() }
            if (mail.accounts.size == 2) MaterialTheme {
                CompositionLocalProvider(LocalSettingsEntry provides "folders-usage") { FolderScreen(mail) {} }
            }
        }
        ui.waitUntil(8000) { ui.onNodeWithText("계정 선택").isDisplayed() && reads.isNotEmpty() }
        ui.onNodeWithText("계정 선택").performClick()
        ui.onNodeWithText("demo@example.invalid").performClick()
        ui.waitUntil(8000) { reads.size >= 2 }
        ui.runOnIdle {
            assertEquals(listOf("studio", "other"), reads.toList())
            assertTrue(writes.isEmpty())
        }
        ui.onNodeWithText("studio@example.org").assertDoesNotExist()
    }
}
