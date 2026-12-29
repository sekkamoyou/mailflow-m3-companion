package dev.mailflow.m3

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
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
            return@LaunchedEffect
        }
        val key = gtdInboxRequestKey(context.scope, accountsKey, mail.gtdRevision,
            GtdOpenTracker.revision, state.generation)
        if (key == state.requestKey && state.sections != null) return@LaunchedEffect
        if (state.loadedScope != context.scope) {
            state.loadedScope = context.scope
            state.sections = null
            state.requestKey = ""
            state.error = ""
        }
        state.requestKey = key
        state.loading = true
        state.error = ""
        try {
            state.sections = gtdLoadSections(mail.api, context.scope, 50)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.userMessage()
            state.requestKey = ""
        } finally {
            state.loading = false
        }
    }
    return state
}

@Composable
internal fun InboxGtdTabs(state: InboxGtdState) {
    if (!state.visible) return
    val mail = state.mail
    val selected = state.selected
    val display = remember(state.sections) { gtdDisplaySections(state.sections) }
    val inboxUnread = gtdInboxAccountUnread(mail.counts, mail.query.account)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { state.clear() },
            label = {
                GtdTabLabel(tr("받은편지함"), gtdSectionBadge(inboxUnread))
            }
        )
        display.forEach { section ->
            FilterChip(
                selected = selected == section.key,
                onClick = { state.select(section.key) },
                label = { GtdTabLabel(section.label, gtdSectionBadge(section.unread)) }
            )
        }
    }
}

@Composable
private fun GtdTabLabel(label: String, badge: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, maxLines = 1)
        if (badge.isNotEmpty()) {
            Text(badge, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun InboxGtdContent(state: InboxGtdState, modifier: Modifier = Modifier) {
    if (!state.active) return
    val mail = state.mail
    val tab = state.selected ?: return
    Column(modifier.fillMaxSize()) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.error.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    state.error,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton({ state.reload() }) { Text(tr("다시 시도")) }
            }
        }
        if (state.sections != null) {
            GtdTabListPane(
                mail = mail,
                activeTab = tab,
                sections = state.sections,
                accountScope = state.accountScope,
                onSelect = { chosen -> if (chosen == null) state.clear() else state.select(chosen) },
                onRefresh = { state.reload() }
            )
        } else if (!state.loading && state.error.isBlank()) {
            Box(Modifier.fillMaxWidth().weight(1f))
        }
    }
}
