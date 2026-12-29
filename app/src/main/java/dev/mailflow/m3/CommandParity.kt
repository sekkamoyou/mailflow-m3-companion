package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.json.JSONObject

internal const val SEQUENCE_TIMEOUT_MS = 1000L
internal val SHIFTED_PUNCTUATION = setOf("?", "#", "!")
private val SHORTCUT_BARE = Regex(
    "(?i)(.|[a-z]{2}|Delete|Backspace|Enter|Tab|Arrow(Up|Down|Left|Right)|Home|End|Page(Up|Down)|Insert|F([1-9]|1[0-2]))"
)
private val SHORTCUT_FULL = Regex(
    "(?i)^(ctrl\\+)?(shift\\+)?(alt\\+)?(.|[a-z]{2}|Delete|Backspace|Enter|Tab|Arrow(Up|Down|Left|Right)|Home|End|Page(Up|Down)|Insert|F([1-9]|1[0-2]))$"
)

internal data class ShortcutConflict(val key: String, val loser: String, val winner: String)
internal data class LabelChoice(val path: String, val label: String)
internal data class PaletteFolder(
    val accountId: String, val path: String, val name: String,
    val where: String, val account: String, val search: String
)
internal data class VisibleMailbox(val query: MailQuery? = null, val page: Page? = null)
internal data class GtdHoverTarget(val message: JSONObject, val states: List<String>)
internal data class PaletteEntry(
    val id: String, val label: String, val detail: String = "",
    val active: Boolean = false, val kind: String, val payload: String = "", val accountId: String = ""
)

// Web shortcutApplicability.js: the actions a detached message window answers to. Actions such
// as archive/delete/toggleRead/unsubscribe/loadRemoteImages act on the main pane only.
internal val WINDOW_SHORTCUT_ACTIONS = setOf(
    "reply", "replyAll", "forward", "replyAllFromSelection", "toggleStar",
    "printMessage", "markUnread", "openLabelPicker", "markSpam", "moveToFolder"
)

internal fun shortcutReplyMode(prefs: JSONObject): String =
    if (prefs.str("replyDefault") == "replyAll") "replyAll" else "reply"

// Web gtdHoveredRow.js HOVER_ACTIONS: only Todo, Watch and Archive (as GTD Done) use the
// hovered GTD sidebar row; other GTD keys stay on the selected/open message.
internal fun gtdHoverAction(name: String): String? = when (name) {
    "gtdTodo" -> "gtdTodo"
    "gtdWatch" -> "gtdWatch"
    "archive" -> "gtdDone"
    else -> null
}

internal fun Mailbox.openSettingsTab(tab: SettingsTabId) {
    lastSettingsTab = tab
    page = Page.SETTINGS
}

internal fun updatedShortcutOverrides(overrides: JSONObject?, name: String, value: Any?): JSONObject {
    val keys = JSONObject(overrides?.toString() ?: "{}")
    if (value == null) keys.remove(name) else keys.put(name, value)
    return keys
}

@androidx.compose.runtime.Stable
internal class GtdHoverState {
    var target by mutableStateOf<GtdHoverTarget?>(null)
    var revision by mutableIntStateOf(0)

    fun enter(message: JSONObject, states: List<String>) {
        target = GtdHoverTarget(message, states)
    }

    fun leave(message: JSONObject) {
        if (target?.message?.id == message.id) target = null
    }
}

internal val LocalGtdHover = staticCompositionLocalOf<GtdHoverState?> { null }
// The main list and the GTD sidebar keep separate hover trackers: web only registers the
// GTD sidebar row as a hover shortcut target (gtdHoveredRow.js).
internal val LocalGtdSidebarHover = staticCompositionLocalOf<GtdHoverState?> { null }

internal fun canonicalShortcutBinding(binding: String?): String? {
    if (binding.isNullOrBlank()) return null
    val parts = binding.lowercase().split('+').toMutableList()
    val bare = parts.removeLastOrNull().orEmpty()
    if (bare.isEmpty() || parts.any { it !in setOf("ctrl", "shift", "alt") }) return null
    return (listOf("ctrl", "shift", "alt").filter { it in parts } + bare).joinToString("+")
}

internal fun shortcutBinding(ctrl: Boolean, shift: Boolean, alt: Boolean, bare: String): String {
    val key = bare.lowercase()
    val modifiers = buildList {
        if (ctrl) add("ctrl")
        if (shift && key !in SHIFTED_PUNCTUATION) add("shift")
        if (alt) add("alt")
    }
    return if (modifiers.isEmpty()) key else modifiers.joinToString("+") + "+" + key
}

/** Blank disables an action; nothing else may smuggle an unparsable binding into preferences. */
internal fun validShortcutBinding(binding: String): Boolean =
    binding.isBlank() || (binding.length <= 32 && SHORTCUT_FULL.matches(binding) && SHORTCUT_BARE.matches(
        binding.split('+').last()
    ))

internal fun shortcutConflicts(overrides: JSONObject?): List<ShortcutConflict> {
    val groups = linkedMapOf<String, MutableList<String>>()
    for (command in commands) {
        val key = canonicalShortcutBinding(command.binding(overrides)) ?: continue
        groups.getOrPut(key) { mutableListOf() }.add(command.name)
    }
    return groups.flatMap { (key, actions) ->
        if (actions.size > 1) actions.dropLast(1).map { ShortcutConflict(key, it, actions.last()) } else emptyList()
    }
}

internal fun shortcutCommandLabel(name: String): String = commands.firstOrNull { it.name == name }?.label ?: name

internal fun adjacentMessageIndex(count: Int, currentIndex: Int, step: Int): Int? {
    if (count <= 0) return null
    if (currentIndex !in 0 until count) return if (step >= 0) 0 else count - 1
    return ((currentIndex + step) % count + count) % count
}

internal fun clampRightSidebarWidth(value: Float, min: Float = 200f, max: Float = 600f, fallback: Float = 296f): Float {
    if (!value.isFinite()) return fallback
    return kotlin.math.round(value.coerceIn(min, max))
}

internal fun rightSidebarFits(available: Float, width: Float): Boolean = available - width - 2f >= 320f

internal fun folderDelimiter(folder: JSONObject): String = folder.str("delimiter").ifBlank { "/" }

private fun paletteFolderName(folder: JSONObject, account: JSONObject): String {
    val path = folder.str("path")
    if (path.equals("INBOX", true)) return folderName("inbox")
    val role = when (folder.str("special_use").lowercase()) {
        "\\inbox" -> "inbox"
        "\\sent" -> "sent"
        "\\drafts" -> "drafts"
        "\\trash" -> "trash"
        "\\junk" -> "spam"
        "\\archive" -> "archive"
        else -> listOf("sent", "drafts", "trash", "spam", "archive").firstOrNull {
            account.optJSONObject("folder_mappings")?.str(it) == path
        }
    }
    if (role != null) when (role) {
        "inbox" -> return folderName("inbox")
        "sent" -> return folderName("role:sent")
        "drafts" -> return folderName("role:drafts")
        "trash" -> return folderName("trash")
        "spam" -> return folderName("spam")
        "archive" -> return folderName("role:archive")
    }
    return folder.str("name")
}

internal fun paletteFolders(
    accounts: List<JSONObject>, foldersByAccount: Map<String, List<JSONObject>>,
    accountLabel: (JSONObject) -> String = { it.str("name").ifBlank { it.str("email_address") } }
): List<PaletteFolder> {
    val many = accounts.size > 1
    return buildList {
        for (account in accounts) {
            val list = foldersByAccount[account.id] ?: continue
            for (folder in list) {
                val path = folder.str("path")
                if (path.isBlank() || folder.optBoolean("no_select")) continue
                val delimiter = folderDelimiter(folder)
                val parts = path.split(delimiter).filter { it.isNotEmpty() }
                val shown = paletteFolderName(folder, account)
                val name = if (shown == path || shown.isBlank()) parts.lastOrNull() ?: path else shown
                val normalized = parts.joinToString("/")
                val accountName = if (many) accountLabel(account) else ""
                add(PaletteFolder(
                    accountId = account.id, path = path, name = name,
                    where = parts.dropLast(1).joinToString("/"), account = accountName,
                    search = "$name $normalized $accountName".lowercase()
                ))
            }
        }
    }
}

internal fun matchesPaletteQuery(search: String, query: String): Boolean {
    val words = query.lowercase().split(Regex("[\\s/]+")).filter { it.isNotEmpty() }
    return words.isNotEmpty() && words.all { search.contains(it) }
}

// Web CommandPalette.jsx action order: Compose, Inbox, Settings, Themes, theme switches,
// per-account inboxes, then (while searching) up to 50 matching folders.
internal fun paletteEntries(
    accounts: List<JSONObject>, foldersByAccount: Map<String, List<JSONObject>>,
    theme: String, query: String
): List<PaletteEntry> {
    val themeDefs = listOf("system" to tr("시스템"), "light" to tr("라이트"), "dark" to tr("다크"))
    val base = buildList {
        add(PaletteEntry("action:compose", tr("새 메일 작성"), kind = "compose"))
        add(PaletteEntry("action:inbox", tr("받은편지함으로 이동"), kind = "inbox"))
        add(PaletteEntry("action:settings", tr("설정 열기"), kind = "settings"))
        add(PaletteEntry("themes", tr("테마 열기"), kind = "themes"))
        themeDefs.forEach { (key, label) ->
            add(PaletteEntry("theme:$key", tr("{1} 테마로 전환", label),
                active = theme == key, kind = "theme", payload = key))
        }
        accounts.forEach { account ->
            val name = account.str("name").ifBlank { account.str("email_address") }
            add(PaletteEntry("account:" + account.id, tr("{1} — 받은 편지함", name),
                kind = "account", payload = account.id))
        }
    }
    val q = query.trim()
    if (q.isEmpty()) return base
    val matched = base.filter { it.label.contains(q, ignoreCase = true) }.toMutableList()
    paletteFolders(accounts, foldersByAccount)
        .filter { it.path.uppercase() != "INBOX" && matchesPaletteQuery(it.search, q) }
        .take(50)
        .forEach { folder ->
            matched += PaletteEntry(
                id = "folder:" + folder.accountId + ":" + folder.path,
                label = tr("{1}(으)로 이동", folder.name),
                detail = listOf(folder.where, folder.account).filter { it.isNotEmpty() }.joinToString(" · "),
                kind = "folder", payload = folder.path, accountId = folder.accountId
            )
        }
    return matched
}

private val LABEL_SYSTEM_USES = setOf("inbox", "sent", "drafts", "trash", "junk", "archive", "all", "flagged")
private val LABEL_SYSTEM_NAMES = setOf(
    "inbox", "sent", "drafts", "trash", "spam", "junk", "archive", "all mail", "starred", "important"
)

internal fun labelPickerOptions(folders: List<JSONObject>, account: JSONObject?, sourceFolder: String): List<LabelChoice> {
    if (account == null || !account.optBoolean("enabled", true)) return emptyList()
    val mapped = account.optJSONObject("folder_mappings")?.let { mappings ->
        mappings.keys().asSequence().map { mappings.str(it) }.filter { it.isNotBlank() }.toSet()
    }.orEmpty()
    return folders.mapNotNull { folder ->
        val path = folder.str("path")
        if (path.isBlank() || folder.optBoolean("no_select") || path == sourceFolder) return@mapNotNull null
        val use = folder.str("special_use").replace("\\", "").lowercase()
        val name = folder.str("name")
        if (use in LABEL_SYSTEM_USES || name.lowercase() in LABEL_SYSTEM_NAMES || path in mapped) return@mapNotNull null
        LabelChoice(path, name.ifBlank { path })
    }
}

internal fun labelCopyTargets(message: JSONObject, thread: List<JSONObject>?, targetPath: String): List<JSONObject> {
    val threadId = message.str("thread_id")
    val count = message.optInt("message_count", Int.MAX_VALUE)
    if (threadId.isBlank() || (message.has("message_count") && count <= 1) || thread == null) return listOf(message)
    val seen = mutableSetOf<String>()
    val targets = thread.filter { row ->
        if (row.str("account_id") != message.str("account_id") || row.str("folder") == targetPath) return@filter false
        val key = row.str("message_id").ifBlank { row.id }
        if (!seen.add(key)) return@filter false
        true
    }
    if (targets.isEmpty()) {
        if (message.str("folder") == targetPath) error(tr("이미 이 폴더에 있는 메일입니다."))
        return listOf(message)
    }
    return targets
}

internal suspend fun copyLabelChoice(api: MailApi, message: JSONObject, targetPath: String): Int {
    val threadId = message.str("thread_id")
    val needsThread = threadId.isNotBlank() &&
        (!message.has("message_count") || message.optInt("message_count", Int.MAX_VALUE) > 1)
    val thread = if (needsThread) {
        val folder = message.str("folder")
        var path = "/mail/thread?id=${encode(threadId)}"
        if (folder.isNotBlank()) path += "&folder=${encode(folder)}"
        val data = api.request("GET", path) as JSONObject
        data.optJSONArray("messages")?.objects().orEmpty()
    } else null
    val targets = labelCopyTargets(message, thread, targetPath)
    for (row in targets) {
        api.request("POST", "/mail/messages/${encode(row.id)}/copy", json("folder" to targetPath))
    }
    return targets.size
}

internal fun gtdPanelApplicable(mail: Mailbox): Boolean =
    mail.pluginActive("gtd") && gtdActiveForContext(mail.accounts, mail.query.account)

private fun prefList(prefs: JSONObject, key: String, account: String): List<String> {
    val array = prefs.optJSONObject(key)?.optJSONArray(account) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.distinct()
}

private val ROOT_SPECIAL_USES = setOf("\\archive", "\\drafts", "\\inbox", "\\junk", "\\sent", "\\trash")

// The folder rows web Sidebar.jsx renders for one expanded account, including INBOX and
// implied ancestors, sorted by saved folderOrder then path, respecting collapsed branches,
// hidden paths and no_select folders.
internal fun visibleFolderShortcutPaths(
    folders: List<JSONObject>, prefs: JSONObject, accountId: String
): List<String> {
    if (folders.isEmpty()) return emptyList()
    val delimiter = folders.firstOrNull { it.str("delimiter").isNotBlank() }?.str("delimiter") ?: "/"
    val map = linkedMapOf<String, JSONObject>()
    folders.forEach { folder ->
        val path = folder.str("path")
        if (path.isNotBlank()) map[path] = JSONObject(folder.toString())
    }
    for (folder in folders) {
        val path = folder.str("path")
        if (path.isBlank()) continue
        val parts = path.split(delimiter).filter { it.isNotEmpty() }
        for (depth in 1 until parts.size) {
            val ancestor = parts.take(depth).joinToString(delimiter)
            if (ancestor !in map) {
                map[ancestor] = json("path" to ancestor, "name" to parts[depth - 1], "delimiter" to delimiter)
            }
        }
    }
    val children = map.keys.associateWith { mutableListOf<String>() }.toMutableMap()
    val roots = mutableListOf<String>()
    for (path in map.keys.sorted()) {
        val folder = map.getValue(path)
        val parent = path.substringBeforeLast(delimiter, "")
        val rootSpecial = folder.str("special_use").lowercase() in ROOT_SPECIAL_USES
        if (!rootSpecial && parent.isNotEmpty() && parent != path && parent in map) children.getValue(parent).add(path)
        else roots.add(path)
    }
    val orderArray = prefs.optJSONObject("folderOrder")?.optJSONArray(accountId)
    val rank = orderArray?.let { array ->
        (0 until array.length()).map { array.optString(it) }.withIndex().associate { it.value to it.index }
    }.orEmpty()
    fun sorted(paths: List<String>): List<String> =
        paths.sortedWith(compareBy({ rank[it] ?: Int.MAX_VALUE }, { it }))
    val collapsed = prefs.optJSONArray("collapsedFolders")?.let { array ->
        (0 until array.length()).map { array.optString(it) }.toSet()
    }.orEmpty()
    val present = map.keys
    val hidden = prefList(prefs, "hiddenFolders", accountId).filter { it in present }.toSet()
    val out = mutableListOf<String>()
    fun visit(path: String) {
        if (path in hidden) return
        val folder = map.getValue(path)
        if (!folder.optBoolean("no_select")) out += path
        if ("$accountId:$path" !in collapsed) sorted(children.getValue(path)).forEach(::visit)
    }
    sorted(roots).forEach(::visit)
    return out
}

// Web Sidebar.jsx visible rows: unified inbox (2+ enabled accounts), Snoozed when it has
// something or is open, Scheduled when pending/attention or open, Favorites, then each enabled
// account header and (when expanded) its folder tree. Ctrl+1..9 indexes this list live.
internal fun mailboxShortcutTargets(
    accounts: List<JSONObject>, folders: Map<String, List<JSONObject>>, prefs: JSONObject,
    queryAccount: String, queryFolder: String = "INBOX", querySearch: String = "",
    page: Page = Page.MAIL, snoozedCount: Int = 0, scheduled: ScheduledCounts? = null,
    sidebarCollapsed: Boolean = false
): List<VisibleMailbox> {
    val enabled = accounts.filter { it.optBoolean("enabled", true) }
    val query = MailQuery(queryAccount, queryFolder, querySearch)
    return buildList {
        if (unifiedInboxVisible(enabled.size)) {
            val view = unifiedInboxSelectedView(query)
            add(VisibleMailbox(query = MailQuery(folder = view)))
        }
        if (snoozedCount > 0 || (queryAccount.isBlank() && queryFolder == "Snoozed")) {
            add(VisibleMailbox(query = MailQuery(folder = "Snoozed")))
        }
        val pending = scheduled?.pending ?: 0
        val attention = scheduled?.attention ?: 0
        if (pending > 0 || attention > 0 || page == Page.SCHEDULED) {
            add(VisibleMailbox(page = Page.SCHEDULED))
        }
        if (!sidebarCollapsed) {
            val enabledIds = enabled.map { it.id }.toSet()
            prefs.optJSONArray("favoriteFolders")?.objects().orEmpty()
                .filter { it.str("accountId") in enabledIds && it.str("path").isNotEmpty() }
                .forEach { add(VisibleMailbox(query = MailQuery(it.str("accountId"), it.str("path")))) }
        }
        for (account in enabled) {
            val id = account.id
            add(VisibleMailbox(query = MailQuery(id)))
            val expanded = unifiedAccountOpen(prefs, id, queryAccount, enabled.size == 1)
            if (!expanded || sidebarCollapsed) continue
            for (path in visibleFolderShortcutPaths(folders[id].orEmpty(), prefs, id)) {
                add(VisibleMailbox(query = MailQuery(id, path)))
            }
        }
    }
}

internal fun Mailbox.visibleMailboxTargets(): List<VisibleMailbox> =
    mailboxShortcutTargets(
        accounts, folders, prefs, query.account, query.folder, query.search,
        page, counts.optInt("snoozed"), scheduledSidebarCounts(this)
    )
