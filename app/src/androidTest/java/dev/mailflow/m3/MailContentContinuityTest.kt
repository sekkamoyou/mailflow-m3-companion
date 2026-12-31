package dev.mailflow.m3

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MailContentContinuityTest {
    @get:Rule val ui = createComposeRule()
    private val sample = SampleMailbox()
    private val frame = MailFrameProbe { ui.waitForIdle() }
    private val width = mutableIntStateOf(390)
    private lateinit var mail: Mailbox
    private var metadataGate: CompletableDeferred<Unit>? = null
    private var bodyGate: CompletableDeferred<Unit>? = null
    private var searchGate: CompletableDeferred<Unit>? = null
    private var metaCount = 0
    private var bodyCount = 0
    private val api = object : MailApi by sample {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            return when (path.substringBefore('?')) {
                "/auth/preferences" -> json("aiActions" to JSONArray(), "markReadBehavior" to "manual",
                    "threadedView" to false, "showMessagePreviews" to true)
                "/mail/messages" -> json("total" to 1, "messages" to JSONArray().put(json(
                    "id" to "1", "subject" to "Report", "snippet" to "", "account_id" to "studio",
                    "folder" to "INBOX", "from_email" to "test@example.invalid", "is_read" to true
                )))
                "/mail/message-metadata" -> {
                    metaCount++
                    metadataGate?.await()
                    json("messages" to JSONArray().put(json("id" to "1", "snippet" to "Latest preview",
                        "folder_paths" to JSONArray().put("INBOX").put("Receipts"))))
                }
                "/search" -> {
                    searchGate?.await()
                    json("total" to 0, "messages" to JSONArray())
                }
                "/mail/messages/1/body" -> {
                    bodyCount++
                    bodyGate?.await()
                    json("html" to "<p>Continuity sample</p>")
                }
                else -> sample.request(method, path, body, idempotencyKey)
            }
        }
    }

    private fun start(dp: Int = 390) {
        width.intValue = dp
        ui.setContent {
            frame.root = LocalView.current
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.requiredSize(width.intValue.dp, 840.dp)
                        .consumeWindowInsets(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                        MailWorkspace(mail, {}, {})
                    }
                }
            }
        }
        ui.waitUntil(10000) { mail.messages.firstOrNull()?.str("snippet") == "Latest preview" }
        ui.waitForIdle()
    }

    @Test fun refreshKeepsPreviewAndLabelWhileMetadataIsInFlight() {
        start()
        val preview = ui.onNodeWithText("Latest preview", useUnmergedTree = true)
        val label = ui.onNodeWithText("Receipts", useUnmergedTree = true)
        val before = listOf(preview, label).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        val gate = CompletableDeferred<Unit>()
        ui.runOnIdle { metadataGate = gate; mail.refresh() }
        ui.waitUntil(5000) { metaCount >= 2 && !mail.loading }
        assertEquals(before, listOf(preview, label).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot })
        gate.complete(Unit)
        ui.waitForIdle()
        assertEquals(before, listOf(preview, label).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot })
    }

    @Test fun searchKeepsRowsButHidesStaleActionsUntilArrival() {
        start()
        val before = mail.messages
        val gate = CompletableDeferred<Unit>()
        ui.onNodeWithText("Report").assertIsDisplayed()
        ui.runOnIdle { searchGate = gate; mail.search("unknown") }
        ui.onNodeWithContentDescription(tr("검색 중…")).assertIsDisplayed()
        ui.onNodeWithText("Report").assertDoesNotExist()
        ui.runOnIdle { assertSame(before, mail.messages) }
        gate.complete(Unit)
        ui.waitUntil(5000) { mail.query.search == "unknown" && !mail.loading }
        ui.onNodeWithContentDescription(tr("검색 중…")).assertDoesNotExist()
        ui.runOnIdle { assertTrue(mail.messages.isEmpty()) }
    }

    private fun browser(): WebView = ui.runOnIdle {
        (frame.root.rootView as ViewGroup).descendants.filterIsInstance<WebView>().single { it.isShown }
    }

    @Test fun reloadAndChangingSidebarHostKeepTheRenderedDocument() {
        start(1280)
        ui.runOnIdle { mail.open(mail.messages.single()) }
        frame.assertInDocument("Continuity sample")
        val initial = browser()
        val gate = CompletableDeferred<Unit>()
        ui.runOnIdle { bodyGate = gate; mail.load() }
        ui.waitUntil(5000) { bodyCount >= 2 }
        assertSame(initial, browser())
        gate.complete(Unit)
        ui.waitForIdle()
        assertSame(initial, browser())
        var detachments = 0
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { detachments++ }
        }
        ui.runOnIdle { initial.addOnAttachStateChangeListener(listener) }
        for (dp in listOf(980, 1280)) {
            ui.runOnIdle { width.intValue = dp }
            frame.assertInDocument("Continuity sample")
            assertSame(initial, browser())
        }
        ui.runOnIdle {
            initial.removeOnAttachStateChangeListener(listener)
            assertEquals(0, detachments)
        }
        for (dp in listOf(390, 980)) {
            ui.runOnIdle { width.intValue = dp }
            frame.assertInDocument("Continuity sample")
            assertSame(initial, browser())
        }
    }
}
