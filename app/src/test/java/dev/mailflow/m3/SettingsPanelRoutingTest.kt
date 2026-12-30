package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class SettingsPanelRoutingTest {
    private val index = settingsIndex(isAdmin = true, isDemo = false)

    @Test fun everySearchPageHasTheSameParentForSearchAndGlobalEntry() {
        val pages = index.filter { it.destination is SettingsDestination.Page }
        assertEquals(74, pages.size)
        val parents = mapOf(
            Page.ACCOUNTS to SettingsTabId.ACCOUNTS, Page.OAUTH to SettingsTabId.ACCOUNTS,
            Page.PROFILE to SettingsTabId.SECURITY, Page.ADMIN to SettingsTabId.ADMIN,
            Page.DIAGNOSTICS to SettingsTabId.ABOUT, Page.FOLDERS to SettingsTabId.CLEANUP,
            Page.RULES to SettingsTabId.RULES, Page.SPAM to SettingsTabId.ANTISPAM,
            Page.CATEGORIES to SettingsTabId.CATEGORIES, Page.WEBHOOKS to SettingsTabId.NOTIFICATIONS,
            Page.NOTIFICATIONS to SettingsTabId.NOTIFICATIONS, Page.AI to SettingsTabId.AI_ACTIONS,
            Page.TEMPLATES to SettingsTabId.PLUGINS, Page.PLUGINS to SettingsTabId.PLUGINS
        )
        val specific = mapOf(
            "profile-edit" to SettingsTabId.ACCOUNTS, "plugins-todoist" to SettingsTabId.INTEGRATIONS,
            "admin-ai" to SettingsTabId.PROVIDERS, "admin-oidc" to SettingsTabId.SSO,
            "admin-oauth" to SettingsTabId.MAIL_SIGN_IN, "admin-backup" to SettingsTabId.BACKUP,
            "webhooks-policy" to SettingsTabId.WEBHOOKS, "admin-about" to SettingsTabId.ABOUT
        )
        assertEquals(parents.keys, pages.map { (it.destination as SettingsDestination.Page).page }.toSet())
        parents.forEach { (page, tab) -> assertEquals(tab, settingsChildTab(page, "")) }
        pages.forEach { entry ->
            val page = (entry.destination as SettingsDestination.Page).page
            val expected = specific[entry.id] ?: parents.getValue(page)
            assertEquals(entry.id, expected, entry.tab)
            assertEquals(entry.id, expected, settingsChildTab(page, entry.id))
        }
    }

    @Test fun searchSelectsTheNestedTabBeforeRequestingItsAnchor() {
        val expected = mapOf(
            "appearance-theme" to SettingsSubTab.THEME,
            "page-size" to SettingsSubTab.LAYOUT,
            "appearance-time-format" to SettingsSubTab.FONTS,
            "lock-pin" to SettingsSubTab.SECURITY,
            "message-privacy" to SettingsSubTab.PRIVACY
        )
        for (entry in index) {
            val destination = entry.destination as? SettingsDestination.Anchor ?: continue
            val nested = settingsSubTabForAnchor(destination.key)
            if (entry.id in expected) assertEquals(entry.id, expected[entry.id], nested)
            assertEquals(entry.id, entry.tab == SettingsTabId.APPEARANCE || entry.tab == SettingsTabId.SECURITY,
                nested != null)
        }
    }

    @Test fun tabLinksPointToTheCorrectEditorAndRemainSubjectToRoleChecks() {
        val tabs = SettingsTabId.entries
        assertEquals(20, tabs.size)
        assertEquals("ai-actions", settingsTabEntry(SettingsTabId.AI_ACTIONS))
        assertEquals("plugins-todoist", settingsTabEntry(SettingsTabId.INTEGRATIONS))
        assertEquals("folders-usage", settingsTabEntry(SettingsTabId.CLEANUP))
        assertNull(settingsTabEntry(SettingsTabId.SHORTCUTS))
        for (tab in tabs) {
            val id = settingsTabEntry(tab) ?: continue
            val entry = index.single { it.id == id }
            assertEquals(tab, entry.tab)
            if (tab.adminOnly) assertFalse(entry.availableTo(json("isAdmin" to false), false))
            if (tab.demoHidden) assertFalse(entry.availableTo(json("isAdmin" to true), true))
        }
        for (admin in listOf(true, false)) {
            for (demo in listOf(true, false)) {
                val visible = visibleSettingsTabs(admin, demo).map { it.tab }
                val user = json("isAdmin" to admin)
                settingsIndex(admin, demo).filter { it.availableTo(user, demo) }.forEach {
                    assertTrue(it.id, it.tab in visible)
                }
            }
        }
    }
}
