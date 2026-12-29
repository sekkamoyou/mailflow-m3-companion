package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class A5INSearchFlowTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox

    private class SearchApi(val sample: SampleMailbox) : MailApi by sample {
        data class Call(val method: String, val path: String, val body: JSONObject?)
        val calls = CopyOnWriteArrayList<Call>()
        var failures = 0
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Call(method, path, body?.let { JSONObject(it.toString()) }))
            if (path.startsWith("/search?") && failures > 0) {
                failures--
                throw IOException("offline")
            }
            return sample.request(method, path, body, idempotencyKey)
        }
    }

    private fun mountMail(api: SearchApi) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                Box(Modifier.fillMaxSize()) { MailWorkspace(mail, {}, {}) }
            }
        }
        ui.waitUntil(10000) { mail.accounts.isNotEmpty() && !mail.loading && mail.messages.isNotEmpty() }
    }

    @Test fun failedSearchOffersRetryThatRerunsTheSameQuery() {
        val api = SearchApi(SampleMailbox()).apply { failures = 1 }
        mountMail(api)
        ui.runOnIdle { mail.search("디자인") }
        ui.waitUntil(5000) { mail.query.search == "디자인" && mail.error.isNotBlank() && !mail.loading }
        ui.onNodeWithText(tr("검색 실패")).assertIsDisplayed()
        ui.onNodeWithText(tr("검색어 지우기")).assertIsDisplayed()
        ui.onNodeWithText(tr("다시 시도")).performClick()
        ui.waitUntil(5000) {
            mail.messages.any { it.str("subject") == "디자인 검토 일정" } && mail.query.search == "디자인" && !mail.loading
        }
        ui.onNodeWithText("디자인 검토 일정").assertIsDisplayed()
        assertEquals(2, api.calls.count { it.path.startsWith("/search?") })
    }

    @Test fun userMenuSearchAllFoldersUpdatesSavedScopeAndActiveFolderSearch() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        inboxSetSearchAllFolders(app, false)
        try {
            val api = SearchApi(SampleMailbox())
            ui.setContent {
                val scope = rememberCoroutineScope()
                mail = remember { Mailbox(api, api.sample.user, scope) }
                DisposableEffect(mail) { onDispose { mail.close() } }
                LaunchedEffect(mail) { mail.load() }
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.width(360.dp)) { InboxUserMenu(mail, {}, {}, {}, {}) }
                }
            }
            ui.waitUntil(10000) { mail.accounts.isNotEmpty() && !mail.loading }
            ui.runOnIdle { mail.navigate(MailQuery(account = "studio")) }
            ui.waitUntil(5000) { mail.query.account == "studio" && !mail.loading }
            ui.runOnIdle { mail.search("디자인") }
            ui.waitUntil(5000) { mail.query.search == "디자인" && !mail.loading }
            val scoped = api.calls.last { it.path.startsWith("/search?") }
            assertTrue(scoped.path.contains("folder=INBOX"))

            ui.onNodeWithText(tr("모든 폴더 검색")).performClick()
            ui.waitUntil(5000) {
                mail.query.search == "디자인" && !mail.query.inFolder && !mail.loading &&
                    inboxSavedSearchAllFolders(app)
            }
            val expanded = api.calls.last { it.path.startsWith("/search?") }
            assertFalse(expanded.path.contains("folder="))
        } finally {
            inboxSetSearchAllFolders(app, false)
        }
    }
}
