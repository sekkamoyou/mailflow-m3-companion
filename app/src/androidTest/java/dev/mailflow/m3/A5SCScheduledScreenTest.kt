package dev.mailflow.m3

import android.view.KeyEvent
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

class A5SCScheduledScreenTest {
    @get:Rule val ui = createComposeRule()

    private class ScheduleApi(
        private val rows: List<JSONObject>,
        private val failFirst: Boolean = false
    ) : MailApi {
        override val demo = false
        val requests = AtomicInteger(0)
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "GET" && path == "/mail/scheduled") {
                if (failFirst && requests.incrementAndGet() == 1) {
                    throw ApiError(500, json("error" to "first load failed"))
                }
                if (!failFirst) requests.incrementAndGet()
                return json("messages" to JSONArray().apply { rows.forEach { put(it) } }, "moreSent" to false)
            }
            if (method == "GET" && path == "/mail/unread-counts") {
                return json("total" to 0, "byAccount" to JSONObject(), "snapshots" to JSONObject(), "complete" to true)
            }
            return JSONObject()
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download $path")
    }

    private fun row(id: String, status: String, subject: String, account: String = "acct") = json(
        "id" to id, "accountId" to account, "status" to status,
        "sendAt" to "2099-10-26T07:00:00Z", "timeZone" to "UTC", "version" to 1,
        "attempts" to 0, "sentLate" to false,
        "summary" to json("subject" to subject, "to" to JSONArray(), "ccCount" to 0, "bccCount" to 0,
            "snippet" to "", "attachmentCount" to 0),
        "result" to JSONObject.NULL
    )

    @Test fun sendingRowHidesTheEmptyActionMenuWhileScheduledRowsFromEveryAccountKeepIt() {
        val api = ScheduleApi(listOf(
            row("s1", "sending", "Sending row"),
            row("s2", "scheduled", "Scheduled row"),
            row("s3", "scheduled", "Other account row", account = "acct2")
        ))
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "u"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { ScheduledScreen(mail, {}) }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("Scheduled row").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText("Sending row").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText("Other account row").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, ui.onAllNodesWithContentDescription("추가 작업").fetchSemanticsNodes().size)
    }

    @Test fun refreshClearsAFirstLoadErrorAndFetchesAgain() {
        val api = ScheduleApi(emptyList(), failFirst = true)
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "u"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { ScheduledScreen(mail, {}) }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("first load failed").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("새로고침").performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("예약한 메일이 없습니다").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, api.requests.get())
    }

    private fun key(code: Int, meta: Int, repeat: Int = 0) =
        KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, repeat, meta)

    @Test fun composerSendAndScheduleShortcutsMatchTheWebKeyRules() {
        val ctrlEnter = key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        val metaEnter = key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_META_ON)
        val ctrlShiftEnter = key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        assertTrue(isComposerSendShortcut(ctrlEnter))
        assertTrue(isComposerSendShortcut(metaEnter))
        assertFalse(isScheduleSendShortcut(ctrlEnter))
        assertTrue(isScheduleSendShortcut(ctrlShiftEnter))
        assertFalse(isScheduleSendShortcut(key(KeyEvent.KEYCODE_ENTER,
            KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON or KeyEvent.META_SHIFT_ON)))
        assertFalse(isScheduleSendShortcut(key(KeyEvent.KEYCODE_ENTER,
            KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON or KeyEvent.META_ALT_ON)))
        assertFalse(isScheduleSendShortcut(key(KeyEvent.KEYCODE_ENTER,
            KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON, repeat = 1)))
    }
}
