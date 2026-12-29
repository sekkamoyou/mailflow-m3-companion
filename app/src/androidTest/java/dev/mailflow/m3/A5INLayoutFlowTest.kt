package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class A5INLayoutFlowTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox

    private fun mount(inner: UnifiedInboxApi, width: Int, height: Int) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(inner, inner.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                inner.prepare()
                inner.sample.request("PATCH", "/auth/preferences", json("layout" to "list"))
                mail.load()
            }
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.requiredSize(width.dp, height.dp)) {
                        MailWorkspace(mail, {}, {})
                    }
                }
            }
        }
        ui.waitUntil(10000) { mail.accounts.size == 2 && !mail.loading && mail.messages.isNotEmpty() }
    }

    @Test fun listLayoutShowsGtdRightSidebarBesideTheFullWidthList() {
        val inner = UnifiedInboxApi(global = false, tasks = true)
        mount(inner, 1400, 900)
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("업무 정리")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText(tr("업무 정리"))[0].assertExists()
        ui.onNodeWithContentDescription(tr("오른쪽 패널 너비 조절")).assertExists()
        ui.onAllNodesWithText("디자인 검토 일정")[0].assertExists()
        assertTrue(mail.prefs.str("layout") == "list")
    }

    @Test fun narrowListLayoutDoesNotShowTheRightSidebar() {
        val inner = UnifiedInboxApi(global = false, tasks = true)
        mount(inner, 390, 800)
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("디자인 검토 일정").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(ui.onAllNodesWithText(tr("업무 정리")).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithContentDescription(tr("오른쪽 패널 너비 조절")).fetchSemanticsNodes().isEmpty())
    }
}
