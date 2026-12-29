@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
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

@Composable
fun MailSearch(mail: Mailbox, menu: (() -> Unit)?, accounts: () -> Unit, onBeforeSearch: () -> Unit = {}) {
    val context = LocalContext.current
    val view = mail.query
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(view.search) }
    var all by remember { mutableStateOf(inboxSavedSearchAllFolders(context)) }
    var operatorsExpanded by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    fun open() {
        input = mail.query.search
        all = if (mail.query.search.isNotBlank() && mail.query.canScope) {
            !mail.query.inFolder
        } else inboxSavedSearchAllFolders(context)
        operatorsExpanded = false
        expanded = true
    }

    LaunchedEffect(mail.searchRequested) {
        if (mail.searchRequested) {
            mail.searchRequested = false
            open()
        }
    }

    // Reset hidden state after closing so an unrelated account/session never reopens with
    // a stale query, while an active search keeps its exact committed/opened term.
    LaunchedEffect(view.search, expanded) {
        if (!expanded) input = if (view.search.isBlank()) "" else view.search
    }

    fun applySearch(raw: String, scopeAll: Boolean, commitHistory: Boolean) {
        val term = inboxSearchTerm(raw)
        if (term.isEmpty()) return
        val previous = mail.recentSearches
        if (mail.query.canScope) inboxSetSearchAllFolders(context, scopeAll)
        if (mail.query.search.isBlank()) onBeforeSearch()
        mail.inboxSearch(term, scopeAll)
        if (mail.query.search.trim() == term) {
            mail.recentSearches = inboxSearchHistoryResult(previous, term, commitHistory)
        }
    }

    fun execute(value: String) {
        val term = inboxSearchTerm(value)
        if (term.isEmpty()) return
        input = term
        expanded = false
        applySearch(term, all, commitHistory = true)
    }

    fun chooseScope(value: Boolean) {
        if (all == value) return
        all = value
        inboxSetSearchAllFolders(context, value)
        val active = mail.query.search.trim()
        val current = inboxSearchTerm(input)
        if (active.isNotEmpty() && current == active) {
            applySearch(active, value, commitHistory = false)
        }
    }

    fun insertHint(hint: InboxSearchHint) {
        val prefix = inboxSearchTerm(input)
        input = inboxSearchInput(if (prefix.isEmpty()) hint.insert else "$prefix ${hint.insert}")
        operatorsExpanded = false
        runCatching { focus.requestFocus() }
    }

    fun openResult(row: JSONObject) {
        val term = inboxSearchTerm(input)
        if (term.isNotEmpty() && inboxSearchResultsMatch(input, mail.query.search)) {
            mail.recentSearches = inboxCommitRecentSearch(mail.recentSearches, term)
        }
        expanded = false
        mail.openRow(row)
    }

    // Deliberately not an editable SearchBar: returning to the list must never focus a text field
    // and pop the IME on API 26 without a tap. This collapsed bar is only clickable/accessible.
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainerHighest
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                view.search.isNotBlank() ->
                    BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("검색 닫기")) { mail.closeSearch() }
                menu != null -> BarIcon(Icons.Outlined.Menu, tr("탐색 메뉴"), action = menu)
                else -> Spacer(Modifier.width(12.dp))
            }
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = ::open)
                    .semantics { contentDescription = tr("메일 검색") }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (view.search.isBlank()) tr("메일 검색") else view.search,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (view.search.isBlank()) colors.onSurfaceVariant else colors.onSurface
                    )
                }
            }
            IconButton(
                onClick = accounts,
                modifier = Modifier.semantics { contentDescription = tr("계정 전환") }
            ) { ProfileBadge(mail) }
        }
    }

    if (!expanded) return

    Dialog(
        onDismissRequest = { expanded = false },
        properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            dismissOnBackPress = true, dismissOnClickOutside = false
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = colors.surface) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                            expanded = false
                            true
                        } else false
                    }
            ) {
                // Full-screen M3 search surface: one borderless tonal search bar, no nested
                // outlined field frame or extra card. The editable field lives only in this Dialog.
                Surface(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = colors.surfaceContainerHigh
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("뒤로")) { expanded = false }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = inboxSearchInput(it) },
                            modifier = Modifier.weight(1f).focusRequester(focus),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { execute(input) }),
                            decorationBox = { inner ->
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.Search, null, Modifier.size(20.dp),
                                        tint = colors.onSurfaceVariant)
                                    Spacer(Modifier.width(8.dp))
                                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                        if (input.isEmpty()) Text(
                                            tr("메일 검색"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = colors.onSurfaceVariant
                                        )
                                        inner()
                                    }
                                    if (input.isNotEmpty()) IconButton({
                                        input = ""
                                        runCatching { focus.requestFocus() }
                                    }) {
                                        Icon(Icons.Outlined.Close, tr("지우기"))
                                    }
                                    IconButton({ execute(input) }, enabled = inboxSearchTerm(input).isNotEmpty()) {
                                        Icon(Icons.Outlined.Search, tr("검색 실행"))
                                    }
                                }
                            }
                        )
                    }
                }

                val term = inboxSearchTerm(input)
                val queryMatches = inboxSearchResultsMatch(input, mail.query.search)
                val activeQuery = mail.query
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (activeQuery.canScope) {
                        FilterChip(!all, { chooseScope(false) }, {
                            Text(folderName(activeQuery.folder), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        })
                        FilterChip(all, { chooseScope(true) }, { Text(tr("모든 폴더")) })
                    }
                    for ((op, label) in listOf(
                        "is:unread" to tr("안 읽음"), "is:starred" to tr("별표"),
                        "has:attachment" to tr("첨부파일")
                    )) {
                        AssistChip({
                            val prefix = inboxSearchTerm(input)
                            input = inboxSearchInput(if (prefix.isEmpty()) op else "$prefix $op")
                            runCatching { focus.requestFocus() }
                        }, { Text(label) })
                    }
                }

                if (inboxShowsRecentSearches(input)) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        if (mail.recentSearches.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(tr("최근 검색"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                TextButton({ mail.recentSearches = emptyList() }) { Text(tr("모두 지우기")) }
                            }
                            mail.recentSearches.forEach { recent ->
                                TextButton({ execute(recent) }, Modifier.fillMaxWidth()) {
                                    Icon(Icons.Outlined.History, null)
                                    Spacer(Modifier.width(16.dp))
                                    Text(recent, Modifier.weight(1f), overflow = TextOverflow.Ellipsis, maxLines = 1)
                                }
                            }
                        }
                        Text(
                            tr("검색 조건 추가"), Modifier.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.titleSmall
                        )
                        for (hint in inboxSearchHints()) {
                            TextButton({ insertHint(hint) }, Modifier.fillMaxWidth()) {
                                Text(hint.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(hint.token, color = colors.onSurfaceVariant)
                            }
                        }
                        Text(
                            tr("연산자를 키워드와 결합합니다. 예: from:amazon \"청구서\" -광고"),
                            Modifier.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (queryMatches && mail.messages.isNotEmpty()) tr("검색 결과") else tr("메일 검색"),
                            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        TextButton({ operatorsExpanded = !operatorsExpanded }) { Text(tr("검색 조건 추가")) }
                    }
                    if (operatorsExpanded) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 168.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp)
                        ) {
                            for (hint in inboxSearchHints()) {
                                TextButton({ insertHint(hint) }, Modifier.fillMaxWidth()) {
                                    Text(hint.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(hint.token, color = colors.onSurfaceVariant)
                                }
                            }
                            Text(
                                tr("연산자를 키워드와 결합합니다. 예: from:amazon \"청구서\" -광고"),
                                Modifier.padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                    if (mail.loading || !queryMatches) LinearProgressIndicator(Modifier.fillMaxWidth())
                    when {
                        queryMatches && mail.error.isNotBlank() ->
                            StatusPanel(Icons.Outlined.CloudOff, tr("메일을 불러올 수 없습니다"),
                                mail.error, tr("다시 시도")) { mail.refresh() }
                        !queryMatches -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(tr("검색 중…"), style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant)
                        }
                        mail.messages.isEmpty() && !mail.loading ->
                            StatusPanel(Icons.Outlined.SearchOff, tr("조건에 맞는 메일이 없습니다"),
                                tr("다른 검색어나 필터를 사용해 보세요."), tr("필터 지우기")) {
                                input = ""
                                runCatching { focus.requestFocus() }
                            }
                        else -> LazyColumn(
                            Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
                        ) {
                            items(mail.messages, key = { it.id }) { row ->
                                InboxSearchResultRow(mail, row) { openResult(row) }
                            }
                            if (mail.paginated && (mail.more || mail.pageStart > 0)) item(key = "search-pager") {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val range = "${mail.pageStart + 1}–${mail.pageStart + mail.messages.size}"
                                    Text(range + (mail.total?.let { " / $it" } ?: ""), Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelLarge)
                                    BarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, tr("이전 페이지"),
                                        !mail.loading && mail.pageStart > 0) { mail.turnPage(false) }
                                    BarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, tr("다음 페이지"),
                                        !mail.loading && mail.more) { mail.turnPage(true) }
                                }
                            }
                            if (!mail.paginated && mail.more && mail.error.isBlank()) item(key = "search-more") {
                                LaunchedEffect(mail.messages.size, mail.loading) {
                                    if (!mail.loading) mail.refresh(append = true)
                                }
                                Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                    if (mail.loading) LinearProgressIndicator(Modifier.width(48.dp))
                                    else TextButton({ mail.refresh(append = true) }) { Text(tr("메일 더 보기")) }
                                }
                            }
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            runCatching { focus.requestFocus() }
        }
        // Typed queries refresh after a 300 ms pause, exactly like the web search effect.
        // Intermediate values never enter recent history.
        LaunchedEffect(Unit) {
            snapshotFlow { inboxSearchTerm(input) }.distinctUntilChanged().collectLatest { value ->
                if (value.isEmpty()) {
                    if (mail.query.search.isNotBlank()) {
                        delay(INBOX_SEARCH_DEBOUNCE_MS)
                        if (inboxSearchTerm(input).isEmpty() && mail.query.search.isNotBlank()) {
                            mail.closeSearch()
                        }
                    }
                    return@collectLatest
                }
                if (!inboxShouldRunLiveSearch(value, mail.query.search)) return@collectLatest
                delay(INBOX_SEARCH_DEBOUNCE_MS)
                if (inboxSearchTerm(input) == value &&
                    inboxShouldRunLiveSearch(value, mail.query.search)
                ) {
                    applySearch(value, all, commitHistory = false)
                }
            }
        }
    }
}

@Composable
private fun InboxSearchResultRow(mail: Mailbox, row: JSONObject, onOpen: (JSONObject) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val unread = !row.read
    val showPreviews = mail.prefs.optBoolean("showMessagePreviews", true)
    val sender = row.str("from_name").ifBlank { row.str("from_email") }.ifBlank { tr("알 수 없는 발신자") }
    val subject = row.str("subject").ifBlank { tr("(제목 없음)") }
    val snippet = row.str("snippet")
    Surface(
        onClick = { onOpen(row) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        shape = MaterialTheme.shapes.medium,
        color = colors.surface
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    sender, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium
                )
                Text(
                    messageDate(row.str("date"), clock = mail.prefs.str("timeFormat")),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant
                )
            }
            Text(
                subject, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal
            )
            if (showPreviews && snippet.isNotBlank()) Text(
                snippet.replace('\n', ' '), Modifier.fillMaxWidth(), maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ProfileBadge(mail: Mailbox) {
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
            NavigationDrawerItem(label = { Text(tr("모든 받은편지함")) }, selected = mail.query.account == "",
                icon = { Icon(Icons.Outlined.AllInbox, null) }, onClick = { close(); mail.navigate(MailQuery()) })
            mail.accounts.filter { it.optBoolean("enabled", true) }.forEach { acc ->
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
                    badge = { mail.counts.optJSONObject("byAccount")?.optInt(acc.id)?.takeIf { it > 0 }?.let { Text(it.toString()) } },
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
