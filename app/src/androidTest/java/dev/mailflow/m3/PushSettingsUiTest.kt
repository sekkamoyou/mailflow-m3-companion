package dev.mailflow.m3

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PushSettingsUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun canChooseDirectBeforeGivingPermissionWithoutStartingEitherTransport() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val originalMode = app.alerts.getString("up.mode", null)
        val session = app.alerts.getString("session", null)
        try {
            ui.setContent {
                val scope = rememberCoroutineScope()
                val mail = remember { Mailbox(HttpMailApi("https://push.example.invalid"), json("id" to "test-push-ui"), scope) }
                DisposableEffect(mail) { onDispose { mail.close() } }
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) { PushSettingsSection(mail) }
                }
            }
            for (mode in listOf(PushMode.DIRECT, PushMode.PUSH, PushMode.AUTO)) {
                val option = ui.onNodeWithText(m3PushModeLabel(mode))
                option.performScrollTo().assertIsDisplayed().performClick()
                option.assertIsSelected()
                ui.runOnIdle {
                    assertEquals(mode, PushTransport.mode(app))
                    assertEquals(session, app.alerts.getString("session", null))
                }
            }
        } finally {
            app.alerts.edit { putString("up.mode", originalMode) }
        }
    }
}
