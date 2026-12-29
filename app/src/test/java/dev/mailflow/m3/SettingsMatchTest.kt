package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class SettingsMatchTest {
    @Test fun tabOrderAndGroupsFollowWebTabsAndGroups() {
        assertEquals(
            listOf(
                SettingsTabId.ACCOUNTS, SettingsTabId.RULES, SettingsTabId.CATEGORIES,
                SettingsTabId.ANTISPAM, SettingsTabId.CLEANUP, SettingsTabId.APPEARANCE,
                SettingsTabId.BEHAVIOR, SettingsTabId.NOTIFICATIONS, SettingsTabId.SHORTCUTS, SettingsTabId.SECURITY,
                SettingsTabId.AI_ACTIONS, SettingsTabId.PROVIDERS, SettingsTabId.INTEGRATIONS, SettingsTabId.PLUGINS,
                SettingsTabId.ADMIN, SettingsTabId.SSO, SettingsTabId.MAIL_SIGN_IN,
                SettingsTabId.WEBHOOKS, SettingsTabId.BACKUP, SettingsTabId.ABOUT
            ),
            visibleSettingsTabs(isAdmin = true, isDemo = false).map { it.tab }
        )
        val groups = settingsTabGroups(isAdmin = true, isDemo = false)
        assertEquals(
            listOf(
                SettingsTabGroup.MAIL, SettingsTabGroup.PREFERENCES,
                SettingsTabGroup.AI_EXTENSIONS, SettingsTabGroup.ADMIN, SettingsTabGroup.ABOUT
            ),
            groups.map { it.first }
        )
        assertEquals(
            listOf("계정", "규칙", "카테고리", "스팸방지", "정리"),
            groups.first { it.first == SettingsTabGroup.MAIL }.second.map { it.title }
        )
        assertTrue(groups.first { it.first == SettingsTabGroup.ABOUT }.second.single().tab == SettingsTabId.ABOUT)
    }

    @Test fun adminAndDemoTabsAreFilteredLikeWebVisibility() {
        val member = visibleSettingsTabs(isAdmin = false, isDemo = false).map { it.tab }
        assertFalse(member.any { it.adminOnly })
        assertFalse(SettingsTabId.ADMIN in member)
        assertTrue(SettingsTabId.AI_ACTIONS in member)
        val admin = visibleSettingsTabs(isAdmin = true, isDemo = false).map { it.tab }
        assertTrue(SettingsTabId.ADMIN in admin)
        val demo = visibleSettingsTabs(isAdmin = true, isDemo = true).map { it.tab }
        assertFalse(SettingsTabId.ADMIN in demo)
        assertFalse(SettingsTabId.AI_ACTIONS in demo)
        assertTrue(SettingsTabId.ACCOUNTS in demo)
    }

    @Test fun movedControlsKeepTheirWebSectionAndExistingAnchors() {
        assertEquals(SettingsTabId.APPEARANCE, settingsTabForAnchor("theme"))
        assertEquals(SettingsTabId.APPEARANCE, settingsTabForAnchor("language"))
        assertEquals(SettingsTabId.APPEARANCE, settingsTabForAnchor("dark-bodies"))
        assertEquals(SettingsTabId.APPEARANCE, settingsTabForAnchor("row-list"))
        assertEquals(SettingsTabId.BEHAVIOR, settingsTabForAnchor("mark-read"))
        assertEquals(SettingsTabId.BEHAVIOR, settingsTabForAnchor("undo-send"))
        assertEquals(SettingsTabId.BEHAVIOR, settingsTabForAnchor("default-sender"))
        assertEquals(SettingsTabId.SECURITY, settingsTabForAnchor("message-privacy"))
        assertEquals(SettingsTabId.SECURITY, settingsTabForAnchor("lock-pin"))
        assertEquals(SettingsTabId.CATEGORIES, settingsTabForAnchor("settings-tags"))
        assertEquals(SettingsTabId.ACCOUNTS, settingsTabForEntry("accounts", SettingsDestination.Page(Page.ACCOUNTS)))
        assertEquals(SettingsTabId.ABOUT, settingsTabForEntry("app-info", SettingsDestination.Anchor("app-info")))
    }

    @Test fun settingsSearchUsesWebStylePhraseAndKeywordMatching() {
        val entries = settingsIndex(isAdmin = true, isDemo = false)
        val theme = matchingSettings(entries, "테마", true).first { it.id == "appearance-theme" }
        assertEquals(SettingsTabId.APPEARANCE, theme.tab)
        assertEquals(tr("설정") + " › " + theme.tab.label, settingsEntryBreadcrumb(theme))
        assertTrue(matchingSettings(entries, "dark mode", true).any { it.id == "appearance-theme" })
        assertTrue(matchingSettings(entries, "webhook", true).any { it.id == "webhooks" })
        assertTrue(matchingSettings(entries, "메일 링크", true).any { it.id == "device-mail-link" })
        assertTrue(matchingSettings(entries, "   ", true).isEmpty())
        assertTrue(settingsQueryMatches("  dark mode ", "테마", listOf("dark", "dark mode"), "설정 › 화면 및 모양"))
        assertFalse(settingsQueryMatches("", "테마", listOf("theme"), "설정 › 화면 및 모양"))
    }

    @Test fun panelDimensionsMatchWebM3Breakpoints() {
        assertEquals(840, SETTINGS_WIDE_BREAKPOINT_DP)
        assertEquals(216, SETTINGS_SIDEBAR_WIDTH_DP)
        assertEquals(740, SETTINGS_PANEL_MAX_WIDTH_DP)
        assertEquals(700, SETTINGS_PANEL_MAX_HEIGHT_DP)
        assertEquals(24, SETTINGS_CONTENT_PADDING_DP)
        assertEquals(16, SETTINGS_MOBILE_PADDING_DP)
    }
}
