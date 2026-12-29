package dev.mailflow.m3

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class M3GtdInboxFlowTest {
    @get:Rule val ui = createComposeRule()

    private class CountingApi(private val inner: SampleMailbox) : MailApi by inner {
        var sectionRequests = 0
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (path.startsWith("/gtd/sections")) sectionRequests++
            return inner.request(method, path, body, idempotencyKey)
        }
        override suspend fun download(path: String, output: OutputStream) = inner.download(path, output)
    }

    @Test fun tabsSwitchListsAndQueryChangeReturnsToInbox() {
        val sample = SampleMailbox()
        val api = CountingApi(sample)
        lateinit var mail: Mailbox
        lateinit var state: InboxGtdState
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.request("PATCH", "/plugins/gtd", json("activated" to true))
                api.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
                api.request("POST", "/gtd/classify", json("messageId" to "1", "state" to "todo"))
                api.request("POST", "/gtd/classify", json("messageId" to "2", "state" to "watch"))
                mail.load()
            }
            MaterialExpressiveTheme {
                state = rememberInboxGtd(mail)
                Column(Modifier.fillMaxSize()) {
                    InboxFilters(mail, state, wide = false)
                    if (state.active) InboxGtdContent(state, Modifier.weight(1f))
                    else androidx.compose.material3.Text("normal-list")
                }
            }
        }
        ui.waitUntil(10000) { state.visible && state.sections != null }
        ui.onNodeWithText("받은편지함").assertIsDisplayed()
        ui.onNodeWithText("대기 중").assertIsDisplayed()
        assertFalse(state.active)
        ui.onNodeWithText("normal-list").assertIsDisplayed()
        val requests = api.sectionRequests

        ui.onNodeWithText("할 일").performClick()
        ui.waitUntil(5000) { state.active }
        ui.onNodeWithText(tr("디자인 검토 일정")).assertIsDisplayed()
        assertEquals(requests, api.sectionRequests)

        ui.onNodeWithText("할 일").performClick()
        ui.waitUntil(5000) { !state.active }
        ui.onNodeWithText("normal-list").assertIsDisplayed()

        ui.onNodeWithText("대기 중").performClick()
        ui.waitUntil(5000) { state.active }
        ui.onNodeWithText(tr("촬영 장소와 준비물")).assertIsDisplayed()

        ui.onNodeWithText("받은편지함").performClick()
        ui.waitUntil(5000) { !state.active }
        ui.onNodeWithText("normal-list").assertIsDisplayed()

        ui.onNodeWithText("할 일").performClick()
        ui.waitUntil(5000) { state.active }
        ui.runOnIdle { mail.navigate(MailQuery(search = "zzz")) }
        ui.waitUntil(5000) { !state.active && !state.visible }
        ui.onNodeWithText("normal-list").assertIsDisplayed()
        ui.onNodeWithText("받은편지함").assertDoesNotExist()
        assertEquals(requests, api.sectionRequests)
    }
}
