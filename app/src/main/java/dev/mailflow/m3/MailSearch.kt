@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

internal const val INBOX_SEARCH_DEBOUNCE_MS = 300L

// Search input stays single-line and bounded; history/dedupe always compares the trimmed
// exact query, never the intermediate debounce values typed on the way there.
internal fun inboxSearchInput(value: String): String = value.replace('\n', ' ').take(500)

internal fun inboxSearchTerm(value: String): String = inboxSearchInput(value).trim()

internal fun inboxCommitRecentSearch(recent: List<String>, term: String): List<String> {
    val clean = inboxSearchTerm(term)
    if (clean.isEmpty()) return recent.take(10)
    return (listOf(clean) + recent.map(::inboxSearchTerm).filter { it.isNotEmpty() })
        .distinct().take(10)
}

internal fun inboxShowsRecentSearches(input: String): Boolean = inboxSearchTerm(input).isEmpty()

internal fun inboxSearchResultsMatch(input: String, activeSearch: String): Boolean {
    val term = inboxSearchTerm(input)
    return term.isNotEmpty() && term == activeSearch.trim()
}

internal fun inboxShouldRunLiveSearch(input: String, activeSearch: String): Boolean {
    val term = inboxSearchTerm(input)
    return term.isNotEmpty() && term != activeSearch.trim()
}

// Live debounce requests keep the previous history; only an explicit submit or opening a
// result/query adds the exact term (once, due to distinct()).
internal fun inboxSearchHistoryResult(previous: List<String>, term: String, commit: Boolean): List<String> =
    if (commit && inboxSearchTerm(term).isNotEmpty()) inboxCommitRecentSearch(previous, term) else previous

@Stable
internal class MailSearchState(private val mail: Mailbox) {
    var editing by mutableStateOf(false)
        private set
    var inputValue by mutableStateOf(TextFieldValue())
        private set
    var input: String
        get() = inputValue.text
        set(value) { inputValue = TextFieldValue(value, TextRange(value.length)) }

    fun edit(next: TextFieldValue) {
        inputValue = next.copy(text = inboxSearchInput(next.text))
    }
    var all by mutableStateOf(false)
    var hints by mutableStateOf(false)
    val waiting get() = editing && inboxSearchTerm(input) != mail.query.search

    fun open(context: android.content.Context) {
        input = mail.query.search
        all = if (input.isNotBlank() && mail.query.canScope) !mail.query.inFolder else inboxSavedSearchAllFolders(context)
        hints = false
        editing = true
    }

    fun dismiss(clear: Boolean = false) {
        editing = false
        hints = false
        if (clear && mail.query.search.isNotBlank()) mail.closeSearch()
    }

    fun search(before: () -> Unit, commit: Boolean, keepEditing: Boolean = false) {
        val term = inboxSearchTerm(input)
        if (term.isEmpty()) {
            if (mail.query.search.isNotBlank()) mail.closeSearch()
            return
        }
        if (mail.query.search != term || (mail.query.canScope && all == mail.query.inFolder)) {
            if (mail.query.search.isBlank()) before()
            val previous = mail.recentSearches
            mail.search(term, all)
            if (mail.query.search == term) mail.recentSearches = inboxSearchHistoryResult(previous, term, commit)
        } else if (commit) mail.recentSearches = inboxCommitRecentSearch(mail.recentSearches, term)
        if (commit && !keepEditing) dismiss()
    }
}

// Mobile search replaces the toolbar with one row: back button and a focused, outlined
// 48dp field (material-mobile-search in shell.css). The field stays open after submit,
// while clearing keeps it open and focuses the input again.
@Composable
internal fun MailSearchField(mail: Mailbox, state: MailSearchState, before: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val spec = InboxMobileSearchMatchSpec
    val keepOpen = searchMatchKeepsOpenOnCommit(desktop = false)
    val showHints = searchMatchShowsHints(mail.recentSearches.size, mail.query.canScope)
    DisposableEffect(mail) { onDispose { mail.searchFieldFocused = false } }
    LaunchedEffect(state) { focus.requestFocus() }
    LaunchedEffect(state.input) {
        if (state.waiting) {
            delay(INBOX_SEARCH_DEBOUNCE_MS)
            if (state.editing) state.search(before, false)
        }
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = spec.rowHeightDp.dp)
                .padding(horizontal = spec.horizontalPaddingDp.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spec.itemGapDp.dp)
        ) {
            BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("검색 닫기")) { state.dismiss(clear = true) }
            BasicTextField(
                value = state.inputValue,
                onValueChange = state::edit,
                modifier = Modifier.weight(1f).height(spec.fieldHeightDp.dp).focusRequester(focus)
                    .onFocusChanged { mail.searchFieldFocused = it.isFocused }
                    .onPreviewKeyEvent {
                        if (it.key == Key.Escape && it.type == KeyEventType.KeyDown &&
                            searchMatchEscapeDismisses(state.inputValue.composition != null)) {
                            state.dismiss(clear = true)
                            true
                        } else false
                    }
                    .semantics { contentDescription = tr("메일 검색") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { state.search(before, true, keepEditing = keepOpen) }),
                decorationBox = { inner ->
                    Row(
                        Modifier.fillMaxSize()
                            .background(colors.surfaceContainerHigh, CircleShape)
                            .border(spec.outlineWidthDp.dp, colors.primary, CircleShape)
                            .padding(horizontal = spec.fieldTextPaddingDp.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (state.input.isEmpty()) Text(
                                tr("검색…"), color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            inner()
                        }
                        if (showHints) Box {
                            IconButton(onClick = { state.hints = true }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.Tune, tr("검색 조건 추가"))
                            }
                            SearchHintsDropdown(mail, state, before, focus)
                        }
                    }
                }
            )
            if (searchMatchShowsProgress(state.waiting)) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp).semantics { contentDescription = tr("검색 중…") },
                    color = colors.primary, trackColor = colors.secondaryContainer, strokeWidth = 2.dp
                )
            }
            if (searchMatchShowsClear(state.input)) {
                BarIcon(Icons.Outlined.Clear, tr("지우기")) {
                    state.input = ""
                    focus.requestFocus()
                }
            }
        }
    }
}

@Composable
private fun DesktopMailSearchField(mail: Mailbox, state: MailSearchState, before: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    DisposableEffect(mail) { onDispose { mail.searchFieldFocused = false } }
    LaunchedEffect(state) { focus.requestFocus() }
    LaunchedEffect(state.input) {
        if (state.waiting) {
            delay(INBOX_SEARCH_DEBOUNCE_MS)
            if (state.editing) state.search(before, false)
        }
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("검색 닫기")) { state.dismiss(clear = true) }
            BasicTextField(
                value = state.input,
                onValueChange = { state.input = inboxSearchInput(it) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus)
                    .onFocusChanged { mail.searchFieldFocused = it.isFocused }
                    .onPreviewKeyEvent {
                        if (it.key == Key.Escape && it.type == KeyEventType.KeyDown) {
                            state.dismiss(clear = true)
                            true
                        } else false
                    }.semantics { contentDescription = tr("메일 검색") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { state.search(before, true) }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (state.input.isEmpty()) Text(tr("메일 검색"), color = colors.onSurfaceVariant)
                        inner()
                    }
                }
            )
            if (state.input.isNotEmpty()) BarIcon(Icons.Outlined.Clear, tr("지우기")) {
                state.input = ""
                focus.requestFocus()
            }
            Box {
                BarIcon(Icons.Outlined.Tune, tr("검색 조건 추가")) { state.hints = true }
                SearchHintsDropdown(mail, state, before, focus)
            }
            BarIcon(Icons.Outlined.Search, tr("검색 실행"), state.input.isNotBlank()) { state.search(before, true) }
        }
        if (state.waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun SearchHintsDropdown(
    mail: Mailbox, state: MailSearchState, before: () -> Unit, focus: FocusRequester
) {
    val context = LocalContext.current
    DropdownMenu(state.hints, { state.hints = false }) {
        if (mail.query.canScope) {
            DropdownMenuItem(text = { Text(tr("모든 폴더 검색")) },
                trailingIcon = { Switch(checked = state.all, onCheckedChange = null) },
                onClick = {
                    state.all = !state.all
                    inboxSetSearchAllFolders(context, state.all)
                    state.search(before, false)
                    state.hints = false
                })
        }
        if (inboxShowsRecentSearches(state.input) && mail.recentSearches.isNotEmpty()) {
            DropdownMenuItem(text = { Text(tr("최근 검색")) },
                trailingIcon = { Text(tr("모두 지우기")) },
                onClick = { mail.recentSearches = emptyList() })
            mail.recentSearches.forEach { term ->
                DropdownMenuItem(text = { Text(term, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Outlined.History, null) },
                    onClick = { state.input = term; state.search(before, true) })
            }
            HorizontalDivider()
        }
        inboxSearchHints().forEach { hint ->
            DropdownMenuItem(text = { Text(hint.label) }, trailingIcon = { Text(hint.token) },
                onClick = {
                    state.input = inboxSearchInput(listOf(inboxSearchTerm(state.input), hint.insert)
                        .filter(String::isNotBlank).joinToString(" "))
                    state.hints = false
                    focus.requestFocus()
                })
        }
        Text(tr("연산자를 키워드와 결합합니다. 예: from:amazon \"청구서\" -광고"),
            Modifier.widthIn(max = 264.dp).padding(16.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun GlobalMailSearch(
    mail: Mailbox, state: MailSearchState, before: () -> Unit,
    brandWidth: androidx.compose.ui.unit.Dp, toggle: (() -> Unit)?, accounts: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(brandWidth), verticalAlignment = Alignment.CenterVertically) {
            if (toggle != null) {
                BarIcon(Icons.Outlined.Menu, tr("왼쪽 사이드바 숨기기 또는 표시"), action = toggle)
                if (brandWidth > 160.dp) {
                    MailFlowMark()
                    Text(mail.appearance.name.ifBlank { mail.instanceName }, Modifier.padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Surface(Modifier.widthIn(max = 720.dp).fillMaxWidth(), shape = CircleShape,
                color = colors.surfaceContainerHighest) {
                if (state.editing) DesktopMailSearchField(mail, state, before)
                else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (mail.query.search.isNotBlank()) {
                        BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("검색 닫기")) { mail.closeSearch() }
                    }
                    Row(Modifier.weight(1f).clickable { state.open(context) }
                        .semantics { contentDescription = tr("메일 검색") }.heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Search, null)
                        Spacer(Modifier.width(12.dp))
                        Text(mail.query.search.ifBlank { tr("메일 검색") }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        IconButton(onClick = accounts, modifier = Modifier.semantics { contentDescription = tr("계정 전환") }) {
            ProfileBadge(mail)
        }
        Spacer(Modifier.width(16.dp))
    }
}

@Composable
internal fun ProfileBadge(mail: Mailbox) {
    val selected = mail.accounts.find { it.id == mail.query.account }
    val label = selected?.str("name") ?: mail.user.str("displayName").ifBlank { mail.user.str("username") }
    Surface(Modifier.size(34.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
        Box(contentAlignment = Alignment.Center) {
            val image = if (selected == null) rememberProfilePhoto(mail.user.str("avatar")) else null
            if (image != null) androidx.compose.foundation.Image(image, null, Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else Text(initial(label), style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
fun AccountSwitcher(mail: Mailbox, close: () -> Unit, logout: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                ProfileBadge(mail)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(mail.user.str("displayName").ifBlank { mail.user.str("username") }, style = MaterialTheme.typography.titleMedium)
                    Text((mail.api as? HttpMailApi)?.origin ?: tr("체험 모드 · 실제 메일은 전송되지 않습니다."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BarIcon(Icons.Outlined.Close, tr("계정 전환 닫기"), action = close)
            }
            Spacer(Modifier.height(16.dp))
            val enabledAccounts = mail.accounts.filter { it.optBoolean("enabled", true) }
            if (unifiedInboxVisible(enabledAccounts.size)) NavigationDrawerItem(
                label = { Text(tr("모든 받은편지함")) }, selected = mail.query.account == "",
                icon = { Icon(Icons.Outlined.AllInbox, null) }, onClick = { close(); mail.navigate(MailQuery()) }
            )
            enabledAccounts.forEach { acc ->
                val alert = inboxAccountAlert(acc)
                NavigationDrawerItem(selected = mail.query.account == acc.id,
                    label = {
                        Column {
                            Text(acc.str("name"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (alert != null) tr(alert.labelKey) else acc.str("email_address"),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (alert != null) MaterialTheme.colorScheme.error else Color.Unspecified
                            )
                        }
                    }, icon = { AccountMark(acc, 32.dp) },
                    badge = { inboxAccountUnreadBadge(mail.counts, acc.id)?.let { Text(it.text) } },
                    onClick = { close(); mail.getFolders(acc.id); mail.navigate(MailQuery(acc.id)) })
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            val entries = buildList {
                add(Triple(Page.ACCOUNTS, tr("이메일 계정 관리"), Icons.Outlined.ManageAccounts))
                if (!mail.api.demo) {
                    add(Triple(Page.OAUTH, tr("Google 및 Microsoft 연결"), Icons.Outlined.Add))
                    add(Triple(Page.PROFILE, tr("프로필과 보안"), Icons.Outlined.Shield))
                }
                add(Triple(Page.SETTINGS, tr("설정"), Icons.Outlined.Settings))
            }
            entries.forEach { (page, label, icon) ->
                NavigationDrawerItem({ Text(label) }, false, { close(); mail.page = page }, icon = { Icon(icon, null) })
            }
            NavigationDrawerItem({ Text(if (mail.api.demo) tr("체험 모드 종료") else tr("로그아웃")) }, false,
                { close(); logout() }, icon = { Icon(Icons.AutoMirrored.Outlined.Logout, null) })
        }
    }
}
