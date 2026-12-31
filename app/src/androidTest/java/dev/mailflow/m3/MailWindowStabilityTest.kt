package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test

class MailWindowStabilityTest {
    @get:Rule val ui = createComposeRule()

    @Test fun searchKeepsDesktopChromeUntilTheWindowItselfChangesHeight() {
        val sample = SampleMailbox()
        val height = mutableIntStateOf(640)
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(sample, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.requiredSize(960.dp, height.intValue.dp)
                        .consumeWindowInsets(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                        MailWorkspace(mail, {}, {})
                    }
                }
            }
        }
        ui.waitUntil(10000) { !mail.loading && mail.messages.isNotEmpty() }
        val field = ui.onNode(hasSetTextAction() and hasContentDescription(tr("메일 검색")))
        val refresh = ui.onNodeWithContentDescription(tr("새로고침"))
        refresh.assertExists()
        ui.runOnIdle { mail.searchRequested = true }
        ui.waitUntil(5000) { mail.searchFieldFocused }
        field.assertIsFocused()
        refresh.assertExists()
        ui.onNodeWithText(tr("연락처")).assertExists()

        // A real parent resize should still switch the desktop layout off and back on.
        ui.runOnIdle { height.intValue = 470 }
        refresh.assertDoesNotExist()
        field.assertExists()
        ui.runOnIdle { height.intValue = 640 }
        refresh.assertExists()
        field.assertExists()
    }
}
