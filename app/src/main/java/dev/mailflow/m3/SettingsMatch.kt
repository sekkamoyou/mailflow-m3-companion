package dev.mailflow.m3

import java.util.Locale

// Structure and dimensions mirrored from the web M3 Settings panel
// (frontend-material AdminPanel.jsx TAB_GROUPS/TABS + shell.css/mobile layout).
internal enum class SettingsTabGroup(val labelKey: String, val shownAsHeading: Boolean = true) {
    MAIL("메일"),
    PREFERENCES("환경설정"),
    AI_EXTENSIONS("AI 및 확장"),
    ADMIN("관리"),
    ABOUT("정보", shownAsHeading = false);

    val label get() = tr(labelKey)
}

internal enum class SettingsTabId(
    val id: String,
    val group: SettingsTabGroup,
    val labelKey: String,
    val adminOnly: Boolean = false,
    val demoHidden: Boolean = false,
    val beta: Boolean = false
) {
    ACCOUNTS("accounts", SettingsTabGroup.MAIL, "계정"),
    RULES("rules", SettingsTabGroup.MAIL, "규칙"),
    CATEGORIES("categories", SettingsTabGroup.MAIL, "카테고리"),
    ANTISPAM("antispam", SettingsTabGroup.MAIL, "스팸방지"),
    CLEANUP("cleanup", SettingsTabGroup.MAIL, "정리", beta = true),
    APPEARANCE("appearance", SettingsTabGroup.PREFERENCES, "화면 및 모양"),
    BEHAVIOR("behavior", SettingsTabGroup.PREFERENCES, "동작"),
    NOTIFICATIONS("notifications", SettingsTabGroup.PREFERENCES, "알림"),
    SHORTCUTS("shortcuts", SettingsTabGroup.PREFERENCES, "키보드 단축키"),
    SECURITY("security", SettingsTabGroup.PREFERENCES, "보안"),
    AI_ACTIONS("ai-actions", SettingsTabGroup.AI_EXTENSIONS, "AI 액션", demoHidden = true),
    PROVIDERS("ai", SettingsTabGroup.AI_EXTENSIONS, "AI 제공업체", adminOnly = true, demoHidden = true),
    INTEGRATIONS("integrations", SettingsTabGroup.AI_EXTENSIONS, "통합", demoHidden = true),
    PLUGINS("plugins", SettingsTabGroup.AI_EXTENSIONS, "플러그인", beta = true),
    ADMIN("users", SettingsTabGroup.ADMIN, "사용자", adminOnly = true, demoHidden = true),
    SSO("sso", SettingsTabGroup.ADMIN, "통합 로그인", adminOnly = true, demoHidden = true),
    MAIL_SIGN_IN("mail-signin", SettingsTabGroup.ADMIN, "메일 계정 로그인", adminOnly = true, demoHidden = true),
    WEBHOOKS("webhooks", SettingsTabGroup.ADMIN, "서버 웹훅 정책", adminOnly = true, demoHidden = true),
    BACKUP("backup", SettingsTabGroup.ADMIN, "백업 및 복원", adminOnly = true, demoHidden = true),
    ABOUT("about", SettingsTabGroup.ABOUT, "정보");

    val label get() = tr(labelKey)
}

internal data class SettingsTabSection(
    val tab: SettingsTabId,
    val group: SettingsTabGroup,
    val title: String,
    val beta: Boolean = false
)

internal const val SETTINGS_WIDE_BREAKPOINT_DP = 840
internal const val SETTINGS_SIDEBAR_WIDTH_DP = 216
internal const val SETTINGS_PANEL_MAX_WIDTH_DP = 740
internal const val SETTINGS_PANEL_MAX_HEIGHT_DP = 700
internal const val SETTINGS_CONTENT_PADDING_DP = 24
internal const val SETTINGS_MOBILE_PADDING_DP = 16

// Web order is the TABS array, which is also the mobile chip order.
internal val settingsTabOrder: List<SettingsTabId> = SettingsTabId.entries

internal fun settingsTabSpec(tab: SettingsTabId, isAdmin: Boolean, isDemo: Boolean): SettingsTabSection? {
    if (tab.adminOnly && !isAdmin) return null
    if (tab.demoHidden && isDemo) return null
    return SettingsTabSection(tab, tab.group, tab.label, tab.beta)
}

internal fun visibleSettingsTabs(isAdmin: Boolean, isDemo: Boolean): List<SettingsTabSection> =
    settingsTabOrder.mapNotNull { settingsTabSpec(it, isAdmin, isDemo) }

// Desktop sidebar keeps the web TAB_GROUPS order and omits empty groups.
internal fun settingsTabGroups(isAdmin: Boolean, isDemo: Boolean): List<Pair<SettingsTabGroup, List<SettingsTabSection>>> {
    val tabs = visibleSettingsTabs(isAdmin, isDemo)
    return SettingsTabGroup.entries.mapNotNull { group ->
        val members = tabs.filter { it.group == group }
        if (members.isEmpty()) null else group to members
    }
}

// Search results activate their tab before the matching control is brought into view.
internal fun settingsTabForAnchor(key: String): SettingsTabId = when (key) {
    "default-sender", "reply-default", "plaintext", "autosave", "auto-open-reply", "undo-send",
    "swipe-left", "swipe-right", "mark-read", "after-remove", "sync-interval", "folder-sync-interval" -> SettingsTabId.BEHAVIOR
    "categorization", "gtd-settings", "settings-tags" -> SettingsTabId.CATEGORIES
    "open-browser", "device-mail-link" -> SettingsTabId.INTEGRATIONS
    "shortcuts" -> SettingsTabId.SHORTCUTS
    "app-info" -> SettingsTabId.ABOUT
    else -> settingsSubTabForAnchor(key)?.parent ?: SettingsTabId.ACCOUNTS
}

internal enum class SettingsSubTab(val parent: SettingsTabId) {
    THEME(SettingsTabId.APPEARANCE),
    LAYOUT(SettingsTabId.APPEARANCE),
    FONTS(SettingsTabId.APPEARANCE),
    SECURITY(SettingsTabId.SECURITY),
    PRIVACY(SettingsTabId.SECURITY)
}

internal fun settingsSubTabForAnchor(key: String): SettingsSubTab? = when (key) {
    "language", "font-size", "time-format" -> SettingsSubTab.FONTS
    "theme", "wallpaper", "palette", "custom-color", "appearance-sync", "dark-bodies" -> SettingsSubTab.THEME
    "row-list", "sender-favicons", "gravatar", "conversation", "layout", "page-size",
    "scroll-mode", "message-previews", "sender-avatars" -> SettingsSubTab.LAYOUT
    "session-days", "lock-pin", "auto-lock" -> SettingsSubTab.SECURITY
    "message-privacy" -> SettingsSubTab.PRIVACY
    else -> null
}

internal fun settingsTabForEntry(id: String, destination: SettingsDestination): SettingsTabId = when (destination) {
    is SettingsDestination.Anchor -> settingsTabForAnchor(destination.key)
    is SettingsDestination.Page -> settingsChildTab(destination.page, id) ?: SettingsTabId.ACCOUNTS
}

// Tab clicks use the same permission-checked destinations as search. Tabs with
// native controls (e.g. category enablement) start on their own controls.
internal fun settingsTabEntry(tab: SettingsTabId): String? = when (tab) {
    SettingsTabId.ACCOUNTS -> "accounts"
    SettingsTabId.RULES -> "rules"
    SettingsTabId.ANTISPAM -> "spam"
    SettingsTabId.CLEANUP -> "folders-usage"
    SettingsTabId.NOTIFICATIONS -> "notifications"
    SettingsTabId.AI_ACTIONS -> "ai-actions"
    SettingsTabId.INTEGRATIONS -> "plugins-todoist"
    SettingsTabId.PLUGINS -> "plugins"
    SettingsTabId.ADMIN -> "admin-users"
    SettingsTabId.PROVIDERS -> "admin-ai"
    SettingsTabId.SSO -> "admin-oidc"
    SettingsTabId.MAIL_SIGN_IN -> "admin-oauth"
    SettingsTabId.WEBHOOKS -> "webhooks-policy"
    SettingsTabId.BACKUP -> "admin-backup"
    SettingsTabId.APPEARANCE, SettingsTabId.BEHAVIOR, SettingsTabId.CATEGORIES,
    SettingsTabId.SHORTCUTS, SettingsTabId.SECURITY, SettingsTabId.ABOUT -> null
}

// External entry points such as the user menu do not always carry a search id.
internal fun settingsChildTab(page: Page, entry: String): SettingsTabId? = when (page) {
    Page.ACCOUNTS, Page.OAUTH -> SettingsTabId.ACCOUNTS
    Page.PROFILE -> if (entry == "profile-edit") SettingsTabId.ACCOUNTS else SettingsTabId.SECURITY
    Page.ADMIN -> when (entry) {
        "admin-ai" -> SettingsTabId.PROVIDERS
        "admin-oidc" -> SettingsTabId.SSO
        "admin-oauth" -> SettingsTabId.MAIL_SIGN_IN
        "webhooks-policy" -> SettingsTabId.WEBHOOKS
        "admin-backup" -> SettingsTabId.BACKUP
        "admin-about" -> SettingsTabId.ABOUT
        else -> SettingsTabId.ADMIN
    }
    Page.DIAGNOSTICS -> SettingsTabId.ABOUT
    Page.FOLDERS -> SettingsTabId.CLEANUP
    Page.RULES -> SettingsTabId.RULES
    Page.SPAM -> SettingsTabId.ANTISPAM
    Page.CATEGORIES -> SettingsTabId.CATEGORIES
    Page.WEBHOOKS, Page.NOTIFICATIONS -> SettingsTabId.NOTIFICATIONS
    Page.PLUGINS -> if (entry == "plugins-todoist") SettingsTabId.INTEGRATIONS else SettingsTabId.PLUGINS
    Page.TEMPLATES, Page.GTD -> SettingsTabId.PLUGINS
    Page.AI -> SettingsTabId.AI_ACTIONS
    Page.MAIL, Page.SETTINGS, Page.SCHEDULED, Page.CONTACTS -> null
}

internal fun settingsEntryBreadcrumb(entry: SettingsEntry): String =
    "${tr("설정")} › ${entry.tab.label}"

// Whole-phrase matching like the web panel (label or keyword contains the query), while
// keeping multi-word queries usable by also accepting all-term matches.
internal fun settingsQueryMatches(query: String, label: String, keywords: List<String>, breadcrumb: String): Boolean {
    val normalized = query.trim().lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return false
    val haystack = buildString {
        append(label).append(' ')
        keywords.forEach { append(it).append(' ') }
        append(breadcrumb)
    }.lowercase(Locale.ROOT)
    if (normalized in haystack) return true
    val terms = normalized.split(Regex("\\s+")).filter { it.isNotEmpty() }
    return terms.size > 1 && terms.all { it in haystack }
}
