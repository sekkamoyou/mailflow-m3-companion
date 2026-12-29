package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5NTNotificationSettingsFlowTest {
    @get:Rule val ui = createComposeRule()

    private val api = object : MailApi {
        override val demo = false
        override suspend fun request(
            method: String,
            path: String,
            body: JSONObject?,
            idempotencyKey: String?
        ): Any = when {
            method == "GET" && path == "/auth/preferences" -> JSONObject()
            else -> error("Unexpected notification settings request: $method $path")
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun mount(entry: String) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "nt-user"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            CompositionLocalProvider(LocalSettingsEntry provides entry) {
                MaterialExpressiveTheme {
                    // A short viewport guarantees the lower sections start off-screen.
                    Box(Modifier.size(360.dp, 420.dp)) {
                        NotificationSettings(mail) {}
                    }
                }
            }
        }
    }

    private fun waitUntilDisplayed(text: String) {
        ui.waitUntil(5000) {
            val nodes = ui.onAllNodesWithText(text).fetchSemanticsNodes()
            nodes.isNotEmpty() && runCatching {
                ui.onAllNodesWithText(text)[0].assertIsDisplayed()
            }.isSuccess
        }
        ui.onAllNodesWithText(text)[0].assertIsDisplayed()
    }

    @Test fun notificationSoundSearchEntryScrollsWithoutStartingOrChangingAlerts() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val beforeOwner = app.alerts.getString("owner", null)
        val beforeSession = app.alerts.getString("session", null)
        val beforeMode = app.alerts.getString("up.mode", null)
        mount("notifications-sound")
        waitUntilDisplayed(tr("알림음"))
        ui.runOnIdle {
            assertEquals(beforeOwner, app.alerts.getString("owner", null))
            assertEquals(beforeSession, app.alerts.getString("session", null))
            assertEquals(beforeMode, app.alerts.getString("up.mode", null))
        }
    }

    @Test fun prioritySearchEntryScrollsToPrioritySectionWithoutOpeningPermission() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val beforeOwner = app.alerts.getString("owner", null)
        mount("notifications-priorities")
        waitUntilDisplayed(tr("분류별 중요도"))
        ui.runOnIdle { assertEquals(beforeOwner, app.alerts.getString("owner", null)) }
    }
}
