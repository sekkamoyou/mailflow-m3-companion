package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsHostTest {
    @get:Rule val ui = createComposeRule()

    @Test fun allTabsKeepTheSettingsNavigationWhileMountingTheirRealDestinations() {
        val sample = SampleMailbox()
        val api = object : MailApi by sample { override val demo = false }
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember {
                Mailbox(api, JSONObject(sample.user.toString()).put("isAdmin", true), scope)
                    .apply { page = Page.SETTINGS }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            val width = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
            CompositionLocalProvider(LocalDensity provides Density(width / 1100f, 1f)) {
                MaterialTheme { MailboxHost(mail, {}, {}) }
            }
        }
        val index = settingsIndex(isAdmin = true, isDemo = false)
        val tabs = visibleSettingsTabs(isAdmin = true, isDemo = false)
        assertEquals(20, tabs.size)
        for (section in tabs) {
            val tab = section.tab
            val target = settingsTabEntry(tab)?.let { id -> index.single { it.id == id } }
            val expected = (target?.destination as? SettingsDestination.Page)?.page ?: Page.SETTINGS
            // Security also has a selected subtab with the same title. Scope the
            // assertion to the sidebar rather than matching either by position.
            val sibling = if (tab == SettingsTabId.ACCOUNTS) SettingsTabId.RULES else SettingsTabId.ACCOUNTS
            val control = ui.onNode(hasText(tab.label) and hasClickAction() and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and
                hasAnySibling(hasText(sibling.label)))
            control.performScrollTo().performClick()
            ui.waitForIdle()
            ui.runOnIdle {
                assertEquals(tab.id, expected, mail.page)
                assertEquals(tab.id, tab, mail.lastSettingsTab)
                if (target != null) assertEquals(tab.id, target.id, mail.initialSettingsEntry(expected))
            }
            control.assertIsSelected().assertIsDisplayed()
            ui.onNodeWithContentDescription("설정 검색").assertIsDisplayed()
            // Enter each editor independently. Nested back/discard behavior has a separate test.
            if (expected != Page.SETTINGS) ui.runOnIdle { mail.previousPage() }
        }
    }
}
