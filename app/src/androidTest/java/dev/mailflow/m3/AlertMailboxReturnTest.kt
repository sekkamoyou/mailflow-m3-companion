package dev.mailflow.m3

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AlertMailboxReturnTest {
    @get:Rule val ui = createComposeRule()
    private val sample = SampleMailbox()
    private val frame = MailFrameProbe { ui.waitForIdle() }
    private var alertBody = json("text" to "From notification")
    private val messageId = "12345678-1234-4123-8123-123456789abc"
    private lateinit var mail: Mailbox
    private lateinit var context: Context
    private var listCalls = 0
    private var pause: CompletableDeferred<Unit>? = null
    private var requested = false
    private val api = object : MailApi by sample {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (path == "/accounts") return JSONArray().put(json(
                "id" to "studio", "name" to "Studio", "email_address" to "studio@example.invalid"
            )).put(json("id" to "second", "name" to "Second", "email_address" to "second@example.invalid"))
            if (path.startsWith("/mail/messages?") || path.startsWith("/search?")) listCalls++
            if (path == "/mail/messages/$messageId") {
                requested = true
                pause?.await()
                return json("id" to messageId, "account_id" to "second", "folder" to "INBOX",
                    "subject" to "Alert message", "from_email" to "sender@example.invalid", "is_read" to true)
            }
            if (path.startsWith("/mail/messages/$messageId/body")) return alertBody
            return sample.request(method, path, body, idempotencyKey)
        }
    }

    private fun start() {
        ui.setContent {
            frame.root = LocalView.current
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            val app = LocalContext.current.applicationContext
            context = remember {
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this
                    override fun getSharedPreferences(name: String, mode: Int) =
                        super.getSharedPreferences("test-alert-return-$name", mode)
                }.also { it.alerts.edit().putString("session", "test").apply() }
            }
            CompositionLocalProvider(LocalContext provides context) { NotificationBinding(mail) }
            MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) { MailboxHost(mail, {}, {}) }
        }
        ui.waitUntil(10000) { !mail.loading && mail.messages.isNotEmpty() }
        ui.waitForIdle()
    }

    @After fun cleanup() {
        MailNotifications.tapped = null
        if (::context.isInitialized) context.alerts.edit().clear().apply()
    }

    private fun tap(reply: Boolean = false) {
        ui.runOnIdle {
            MailNotifications.accept(context, Intent(OPEN_ALERT).putExtra("session", "test")
                .putExtra("id", messageId).putExtra("reply", reply))
        }
    }

    @Test fun backFromAlertRestoresUnifiedInboxAndItsScrollPosition() {
        start()
        val view = mail.query
        assertTrue(view.account.isEmpty())
        val ids = mail.messages.map { it.id }
        val calls = listCalls
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(ids.lastIndex)
        val last = mail.messages.last().subject
        val top = ui.onNodeWithText(last).fetchSemanticsNode().boundsInRoot.top
        tap()
        ui.waitUntil(5000) { mail.current?.id == messageId && mail.body != null }
        ui.onNodeWithContentDescription("목록으로").performClick()
        ui.runOnIdle {
            assertNull(mail.current)
            assertEquals(view, mail.query)
            assertEquals(ids, mail.messages.map { it.id })
            assertEquals(calls, listCalls)
        }
        assertEquals(top, ui.onNodeWithText(last).fetchSemanticsNode().boundsInRoot.top)
    }

    @Test fun systemBackFromWideHtmlAlertReturnsToAnotherAccountsUnreadList() {
        alertBody = json("html" to """<div style="width:100%;overflow:hidden">
            <table style="width:1440px;min-width:1440px;table-layout:fixed;border-collapse:collapse">
            <tr><td style="background:#d54719;height:118px">Order</td>
            <td style="background:#047878">Total</td></tr></table></div>""")
        start()
        ui.runOnIdle { mail.navigate(MailQuery(account = "studio", unread = true)) }
        ui.waitUntil(5000) { !mail.loading && mail.messages.isNotEmpty() }
        ui.waitForIdle()
        val view = mail.query
        val ids = mail.messages.map { it.id }
        val first = mail.messages.first().subject
        assertEquals("studio", view.account)
        assertTrue(view.unread)
        tap()
        ui.waitUntil(5000) { mail.current?.id == messageId && mail.body != null }
        frame.assertPixels("both columns in the available reader pane") { image, area ->
            val left = image.colorBounds(area, 0xd54719)
            val right = image.colorBounds(area, 0x047878)
            left.width() > .46 * area.width() && right.width() > .46 * area.width()
        }
        androidx.test.espresso.Espresso.pressBack()
        ui.waitUntil(5000) { mail.current == null }
        ui.onNodeWithText(first).assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(view, mail.query)
            assertEquals(ids, mail.messages.map { it.id })
        }
    }

    @Test fun lateAlertCannotReplaceTheFolderChosenByTheUser() {
        start()
        val gate = CompletableDeferred<Unit>()
        pause = gate
        tap()
        ui.waitUntil(5000) { requested }
        val userView = MailQuery(account = "studio", folder = "Projects")
        ui.runOnIdle {
            mail.navigate(userView)
            gate.complete(Unit)
        }
        ui.waitUntil(5000) { MailNotifications.tapped == null }
        ui.runOnIdle {
            assertEquals(userView, mail.query)
            assertNull(mail.current)
            assertNull(mail.composing)
        }
    }

    @Test fun replyAlertIsDiscardedIfTheSessionChangesDuringLookup() {
        start()
        val gate = CompletableDeferred<Unit>()
        pause = gate
        val original = mail.query
        tap(reply = true)
        ui.waitUntil(5000) { requested }
        ui.runOnIdle {
            context.alerts.edit().putString("session", "replacement").apply()
            gate.complete(Unit)
        }
        ui.waitUntil(5000) { MailNotifications.tapped == null }
        ui.runOnIdle {
            assertNull(mail.composing)
            assertNull(mail.current)
            assertEquals(original, mail.query)
        }
    }
}
