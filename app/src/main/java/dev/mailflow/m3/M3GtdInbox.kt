package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONObject

// Inbox GTD pill strip and tab list, matching MessageList.jsx / GtdTabList.jsx.
// Shown in INBOX without a search when the GTD plugin and the selected account
// (or at least one unified-inbox account) have GTD enabled. Selecting a section
// replaces the normal message list; selecting it again or changing the query
// returns to the normal list.

internal data class InboxGtdContext(val visible: Boolean, val scope: String)

internal fun inboxGtdContext(
    pluginActive: Boolean,
    accounts: List<JSONObject>,
    account: String,
    folder: String,
    search: String
): InboxGtdContext {
    if (!pluginActive || folder != "INBOX" || search.isNotBlank()) return InboxGtdContext(false, "")
    if (!gtdActiveForContext(accounts, account)) return InboxGtdContext(false, "")
    return InboxGtdContext(true, gtdScopeFor(accounts, account))
}

internal fun gtdInboxAccountUnread(counts: JSONObject, account: String): Int =
    if (account.isBlank()) counts.optInt("total", 0).coerceAtLeast(0)
    else (counts.optJSONObject("byAccount")?.optInt(account, 0) ?: 0).coerceAtLeast(0)

internal fun gtdInboxAccountsKey(accounts: List<JSONObject>): String = accounts.joinToString("|") { account ->
    listOf(
        account.id,
        account.optBoolean("enabled", true).toString(),
        account.optBoolean("gtd_enabled").toString(),
        account.optBoolean("include_in_unified_inbox", true).toString(),
        account.optJSONObject("gtd_folders")?.toString().orEmpty()
    ).joinToString(":")
}

internal fun gtdInboxRequestKey(
    scope: String,
    accountsKey: String,
    revision: Int,
    openRevision: Int,
    generation: Int
): String = listOf(scope, accountsKey, revision.toString(), openRevision.toString(), generation.toString()).joinToString("|")

internal class InboxGtdState internal constructor(internal val mail: Mailbox) {
    // The reader replaces the list on a single pane. Its position belongs to the
    // selected tab, whose lifetime spans both panes of that transition.
    var listState = LazyListState()
        private set
    var selected by mutableStateOf<String?>(null)
        private set
    var sections by mutableStateOf<JSONObject?>(null)
        internal set
    var loading by mutableStateOf(false)
        internal set
    var error by mutableStateOf("")
        internal set
    internal var requestKey by mutableStateOf("")
    internal var loadedScope by mutableStateOf("")
    var generation by mutableIntStateOf(0)
        private set

    val visible: Boolean
        get() {
            val query = mail.query
            return inboxGtdContext(mail.pluginActive("gtd"), mail.accounts,
                query.account, query.folder, query.search).visible
        }

    val active: Boolean get() = visible && selected != null

    val accountScope: String
        get() {
            val query = mail.query
            return inboxGtdContext(mail.pluginActive("gtd"), mail.accounts,
                query.account, query.folder, query.search).scope
        }

    fun select(key: String) {
        if (key != selected) listState = LazyListState()
        selected = if (selected == key) null else key
    }

    /** Return to the normal inbox list (Inbox pill, back action, or query change). */
    fun clear() {
        selected = null
    }

    fun reload() {
        requestKey = ""
        generation++
    }
}

@Composable
internal fun rememberInboxGtd(mail: Mailbox): InboxGtdState {
    val state = remember(mail) { InboxGtdState(mail) }
    val query = mail.query
    val context = inboxGtdContext(
        mail.pluginActive("gtd"), mail.accounts, query.account, query.folder, query.search
    )

    // Search, folder, account, or filter changes fall back to the normal list.
    LaunchedEffect(mail, query.account, query.folder, query.search, query.category, query.unread, context.visible) {
        state.clear()
    }

    val accountsKey = gtdInboxAccountsKey(mail.accounts)
    LaunchedEffect(
        state, context.visible, context.scope, accountsKey,
        mail.gtdRevision, GtdOpenTracker.revision, state.generation
    ) {
        if (!context.visible) {
            state.clear()
            state.loading = false
            return@LaunchedEffect
        }
        val key = gtdInboxRequestKey(context.scope, accountsKey, mail.gtdRevision,
            GtdOpenTracker.revision, state.generation)
        if (key == state.requestKey && state.sections != null) {
            state.loading = false
            return@LaunchedEffect
        }
        if (state.loadedScope != context.scope) {
            state.loadedScope = context.scope
            state.sections = null
            state.requestKey = ""
            state.error = ""
        }
        state.loading = true
        state.error = ""
        try {
            val sections = gtdLoadSections(mail.api, context.scope, 50)
            ensureActive()
            state.sections = sections
            state.requestKey = key
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            state.error = e.userMessage()
            state.requestKey = ""
        } finally {
            if (isActive) state.loading = false
        }
    }
    return state
}

@Composable
internal fun InboxGtdContent(state: InboxGtdState, modifier: Modifier = Modifier) {
    if (!state.active) return
    val mail = state.mail
    val tab = state.selected ?: return
    Box(modifier.fillMaxSize()) {
        if (state.sections != null) {
            GtdTabListPane(
                mail = mail,
                activeTab = tab,
                sections = state.sections,
                accountScope = state.accountScope,
                onSelect = { chosen -> if (chosen == null) state.clear() else state.select(chosen) },
                onRefresh = { state.reload() },
                listState = state.listState
            )
        }
        GtdRefreshOverlay(state.loading, state.error, state::reload,
            onDismiss = if (state.sections != null) ({ state.error = "" }) else null)
    }
}
