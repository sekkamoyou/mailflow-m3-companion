@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.mailflow.m3

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun BarIcon(icon: ImageVector, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled) { Icon(icon, label) }
}

@Composable
fun MailScreen(mail: Mailbox, onLock: () -> Unit, onLogout: () -> Unit) {
    InboxInitialLoadRecovery(mail)
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
    var profileMenuOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val paneStore = remember { context.getSharedPreferences("inbox-pane", Context.MODE_PRIVATE) }
    var leftCollapsed by remember { mutableStateOf(paneStore.getBoolean("collapsed", false)) }
    var leftWidth by remember {
        val stored = paneStore.getFloat("width", 0f)
        val pref = mail.prefs.str("sidebarWidth").toIntOrNull()?.toFloat()
        mutableFloatStateOf(
            when {
                pref != null && pref in 160f..400f -> pref
                stored in 160f..400f -> stored
                else -> 280f
            }
        )
    }
    var fixedLeftState by remember { mutableStateOf(false) }
    val drawer = key(fixedLeftState) { rememberDrawerState(DrawerValue.Closed) }
    val dragController = remember { InboxDragController() }
    val scrollMemory = remember { mutableStateMapOf<String, InboxScrollPosition>() }
    val view = mail.query
    LaunchedEffect(mail, view, mail.pageStart) { mail.resetRowParityForQuery() }
    LaunchedEffect(mail.selection) { mail.syncRowSelectionState() }
    val search = remember(mail) { MailSearchState(mail) }
    val gtd = rememberInboxGtd(mail)
    val message = mail.current
    LaunchedEffect(mail.searchRequested) {
        if (mail.searchRequested) {
            mail.searchRequested = false
            search.open(context)
        }
    }
    LaunchedEffect(message?.id, view.account, view.folder, mail.rowSelectionActive()) {
        if (message != null || mail.rowSelectionActive()) search.dismiss()
    }
    LaunchedEffect(view.account, view.folder) { search.dismiss() }
    val scroll = rememberLazyListState()
    val motion = MaterialTheme.motionScheme
    val spatial = motion.defaultSpatialSpec<IntOffset>()
    val effects = motion.fastEffectsSpec<Float>()
    DisposableEffect(mail) { onDispose { mail.markSinglePane(false) } }
    fun setLeftCollapsed(value: Boolean) {
        leftCollapsed = value
        paneStore.edit { putBoolean("collapsed", value) }
    }
    LaunchedEffect(mail.prefs.str("sidebarWidth")) {
        val pref = mail.prefs.str("sidebarWidth").toIntOrNull()
        if (pref != null && pref in 160..400) leftWidth = pref.toFloat()
    }
    LaunchedEffect(view, mail.categorized) {
        val normalized = inboxNormalizedCategory(view, mail.categorized)
        if (normalized != view) mail.navigate(normalized)
    }
    LaunchedEffect(drawer.targetValue) {
        if (drawer.targetValue == DrawerValue.Open) mail.snackbar.currentSnackbarData?.dismiss()
    }
    var previousSearch by rememberSaveable { mutableStateOf(view.search) }
    var lastListKey by rememberSaveable { mutableStateOf(inboxListKey(view, mail.pageStart)) }
    var pendingRestore by remember { mutableStateOf<InboxScrollPosition?>(null) }
    LaunchedEffect(view, mail.pageStart) {
        val listKey = inboxListKey(view, mail.pageStart)
        if (lastListKey == listKey && previousSearch == view.search) return@LaunchedEffect
        lastListKey = listKey
        val cameFromSearch = previousSearch.isNotBlank() && view.search.isBlank()
        if (view.search.isNotBlank()) {
            pendingRestore = null
            scroll.scrollToItem(0)
        } else if (cameFromSearch) {
            val saved = scrollMemory.remove(inboxListKey(view, mail.pageStart))
            if (saved == null) {
                pendingRestore = null
                scroll.scrollToItem(0)
            } else {
                pendingRestore = saved
                if (!mail.loading) {
                    pendingRestore = null
                    scroll.scrollToItem(saved.index, saved.offset)
                }
            }
        } else {
            pendingRestore = null
            scroll.scrollToItem(0)
        }
        previousSearch = view.search
    }
    LaunchedEffect(mail.loading, view, mail.pageStart) {
        val pending = pendingRestore
        if (!mail.loading && pending != null && view.search.isBlank()) {
            pendingRestore = null
            scroll.scrollToItem(pending.index, pending.offset)
        }
    }
    fun back() {
        when {
            drawer.isOpen -> scope.launch { drawer.close() }
            mail.rowSelectionActive() -> mail.endRowSelection()
            message != null -> mail.closeMessage()
            search.editing -> search.dismiss(clear = true)
            gtd.active -> gtd.clear()
            mail.expandedId != null -> mail.collapseThread()
            view.search.isNotBlank() -> mail.closeSearch()
            else -> mail.navigate(inboxNormalizedCategory(MailQuery(), mail.categorized))
        }
    }
    BackHandler(drawer.isOpen || search.editing || gtd.active || mail.rowSelectionActive() || message != null || mail.expandedId != null ||
        !inboxAtRoot(view, mail.categorized)) { back() }
    if (switching) AccountSwitcher(mail, { switching = false }, onLogout)
    MailCommands(mail) {
        if (fixedLeftState) setLeftCollapsed(!leftCollapsed)
        else scope.launch { if (drawer.isOpen) drawer.close() else drawer.open() }
    }
    InboxNavigation(
        fixed = fixedLeftState,
        drawerState = drawer,
        modifier = Modifier.onPreviewKeyEvent { event ->
            !mail.findingText && mail.page == Page.MAIL && mail.composing == null &&
                mail.keyHandler?.invoke(event.nativeKeyEvent) == true
        },
        gesturesEnabled = drawer.isOpen ||
            (message == null && !mail.rowSelectionActive() && !fixedLeftState),
        drawerContent = {
            MailDrawer(mail, onLock, onLogout, { switching = true },
                visible = drawer.isOpen || drawer.targetValue == DrawerValue.Open) { scope.launch { drawer.close() } }
        }
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val shellDesktopBg = maxWidth >= 840.dp && maxHeight >= 480.dp
            Box(Modifier.fillMaxSize().background(
                if (shellDesktopBg) MaterialTheme.colorScheme.surfaceContainerLow
                else MaterialTheme.colorScheme.surface
            )) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val layout = mailLayout(mail.prefs.str("layout"))
                val insets = WindowInsets.safeDrawing
                val density = LocalDensity.current
                val fold = rememberMailFold(maxWidth.value, maxHeight.value,
                    insets.getLeft(density, LocalLayoutDirection.current), insets.getTop(density))
                val split = fold?.split ?: mailSplit(layout, maxWidth.value, maxHeight.value)
                val metrics = shellMetrics(maxWidth.value, maxHeight.value, fold)
                val desktop = metrics.desktop
                val fixedLeft = metrics.fixedLeft
                val rail = metrics.rail
                SideEffect {
                    fixedLeftState = fixedLeft
                    mail.markSinglePane(split == Split.NONE)
                }
                val menuAction: (() -> Unit)? = when {
                    rail -> null
                    fixedLeft -> if (leftCollapsed) ({ setLeftCollapsed(false) }) else null
                    else -> ({ scope.launch { drawer.open() } })
                }
                val rememberScroll: () -> Unit = {
                    val query = mail.query
                    if (query.search.isBlank()) {
                        scrollMemory[inboxListKey(query, mail.pageStart)] =
                            InboxScrollPosition(scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset)
                    }
                }
                val showInboxCompose = !fixedLeft && !rail
                val list: @Composable () -> Unit = {
                    Inbox(
                        mail, scroll, desktop, fixedLeft, showInboxCompose, layout, menuAction, search, gtd,
                        { switching = true }, dragController, rememberScroll
                    )
                }
                val reader: @Composable () -> Unit = {
                    ReaderPane(mail, spatial, effects)
                }
                val singlePane: @Composable () -> Unit = {
                    InboxSinglePaneSidebarHost(layout, desktop) {
                        SinglePane(mail, message, list, spatial, effects)
                    }
                }
                val maxPane = (maxWidth.value - 720f).coerceIn(280f, 400f)
                val colors = MaterialTheme.colorScheme
                Column(Modifier.fillMaxSize()) {
                    if (desktop) ShellMatchHeader(
                        mail, search, rememberScroll,
                        brandWidth = shellHeaderBrandWidth(fixedLeft, leftCollapsed, leftWidth, maxPane).dp,
                        showBrand = fixedLeft && !leftCollapsed,
                        onToggle = if (fixedLeft) ({ setLeftCollapsed(!leftCollapsed) }) else null
                    )
                    if (fixedLeft) {
                        Row(
                            Modifier.fillMaxSize().padding(end = 16.dp, bottom = 16.dp)
                        ) {
                            if (leftCollapsed) {
                                ShellMatchCollapsedSidebar(
                                    mail = mail, page = mail.page,
                                    onCompose = { mail.compose() },
                                    onMail = { mail.page = Page.MAIL; mail.navigate(inboxNormalizedCategory(MailQuery(), mail.categorized)) },
                                    onContacts = { mail.page = Page.CONTACTS },
                                    onSettings = { mail.page = Page.SETTINGS },
                                    onProfile = { switching = true }
                                )
                            } else {
                                val bounded = leftWidth.coerceIn(280f, maxPane)
                                Column(Modifier.width(bounded.dp).fillMaxHeight().background(colors.surfaceContainerLow)) {
                                    ShellMatchFab(
                                        true, tr("메일 쓰기"), { mail.compose() },
                                        Modifier.padding(start = 16.dp, top = 4.dp, bottom = 16.dp)
                                    )
                                    InboxSidebarContent(
                                        mail, close = {},
                                        pinned = true, controller = dragController,
                                        modifier = Modifier.weight(1f).fillMaxWidth()
                                    )
                                    Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 20.dp)) {
                                        ShellMatchProfileRow(mail, onClick = { profileMenuOpen = true })
                                        DropdownMenu(profileMenuOpen, onDismissRequest = { profileMenuOpen = false }) {
                                            InboxUserMenu(mail, { switching = true }, onLock, onLogout) { profileMenuOpen = false }
                                        }
                                    }
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                if (split != Split.NONE) {
                                    MailPanes(layout, split, list, reader)
                                } else {
                                    singlePane()
                                }
                                if (!leftCollapsed) {
                                    val bounded = leftWidth.coerceIn(280f, maxPane)
                                    InboxLeftPaneResizeHandle(
                                        width = bounded, min = 280f, max = maxPane,
                                        onWidth = { leftWidth = it },
                                        onCommit = {
                                            paneStore.edit { putFloat("width", leftWidth) }
                                            mail.savePrefs(json("sidebarWidth" to leftWidth.roundToInt().coerceIn(160, 400).toString()))
                                        },
                                        modifier = Modifier.align(Alignment.CenterStart).offset(x = (-6).dp)
                                    )
                                }
                            }
                        }
                    } else if (split != Split.NONE || rail) {
                        Row(Modifier.fillMaxSize().padding(end = if (rail) 16.dp else 0.dp, bottom = if (rail) 16.dp else 0.dp)) {
                            if (rail) ShellMatchRail(
                                page = mail.page,
                                onMenu = { scope.launch { drawer.open() } },
                                onMail = { mail.page = Page.MAIL; mail.navigate(inboxNormalizedCategory(MailQuery(), mail.categorized)) },
                                onContacts = { mail.page = Page.CONTACTS },
                                onSettings = { mail.page = Page.SETTINGS }
                            )
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                if (split != Split.NONE) MailPanes(layout, split, list, reader, fold)
                                else singlePane()
                            }
                        }
                    } else {
                        singlePane()
                    }
                }
            }
            InboxDragOverlay(dragController)
            if (mail.user.optBoolean("isAdmin") && !drawer.isOpen) {
                Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 84.dp)) {
                    InboxBusinessNoticeOverlay(mail)
                }
            }
            }
        }
    }
}

@Composable
private fun SinglePane(
    mail: Mailbox,
    message: org.json.JSONObject?,
    list: @Composable () -> Unit,
    spatial: FiniteAnimationSpec<IntOffset>,
    effects: FiniteAnimationSpec<Float>
) {
    AnimatedContent(message, transitionSpec = {
        val direction = if (targetState == null) -1 else 1
        (fadeIn(effects) + slideInHorizontally(spatial) { direction * it / 4 }) togetherWith
            (fadeOut(effects) + slideOutHorizontally(spatial) { -direction * it / 6 })
    }, contentKey = { it?.id }, label = "Message navigation") { selected ->
        if (selected == null) list() else ReaderPane(mail, spatial, effects)
    }
}

@Composable
private fun ReaderPane(
    mail: Mailbox,
    spatial: FiniteAnimationSpec<IntOffset>,
    effects: FiniteAnimationSpec<Float>
) {
    Surface(
        Modifier.fillMaxSize(),
        shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        AnimatedContent(
            mail.current,
            transitionSpec = {
                (fadeIn(effects) + slideInHorizontally(spatial) { it / 12 }) togetherWith fadeOut(effects)
            },
            contentKey = { it?.id }, label = "Reading pane"
        ) { selected ->
            if (selected == null) Box(contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                        Icon(Icons.Outlined.Email, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(tr("읽을 메일을 선택하세요"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else Reader(mail, selected)
        }
    }
}

@Composable
private fun Inbox(
    mail: Mailbox,
    scroll: LazyListState,
    wide: Boolean,
    fixedLeft: Boolean,
    showComposeFab: Boolean,
    layout: String,
    menu: (() -> Unit)?,
    search: MailSearchState,
    gtd: InboxGtdState,
    accounts: () -> Unit,
    dragController: InboxDragController,
    onBeforeSearch: () -> Unit
) {
    val view = mail.query
    val colors = MaterialTheme.colorScheme
    val selecting = mail.rowSelectionActive()
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 400.dp.toPx() }
    val showTop by remember(scroll, threshold) {
        derivedStateOf {
            val items = scroll.layoutInfo.visibleItemsInfo
            val average = if (items.isEmpty()) 0 else items.sumOf { it.size } / items.size
            scroll.firstVisibleItemIndex * average + scroll.firstVisibleItemScrollOffset > threshold
        }
    }
    val motion = MaterialTheme.motionScheme
    val showFab = showComposeFab && !selecting && mail.current == null
    val folderHits = remember(view.search, mail.accounts, mail.folders) {
        inboxFolderSearchResults(view.search, mail.accounts, mail.folders)
    }
    val surface = if (wide) Modifier.clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)) else Modifier
    Box(Modifier.fillMaxSize().then(surface).background(colors.surface)) {
        Column(Modifier.fillMaxSize()) {
            if (selecting) {
                if (mail.selection.isEmpty()) InboxEmptySelectionBar(mail) else SelectionBar(mail)
            } else {
                InboxHeading(mail, wide, layout, menu, accounts, search, gtd, onBeforeSearch)
                if (!search.waiting) InboxFilters(mail, gtd, wide)
                if (!search.waiting) InboxSearchScopeBar(mail)
            }
            if (gtd.active && !search.waiting) {
                InboxGtdContent(gtd, Modifier.weight(1f).fillMaxWidth())
            } else if (search.waiting) {
                Spacer(Modifier.weight(1f))
            } else Column(Modifier.weight(1f)) {
                PullToRefreshBox(
                    isRefreshing = mail.loading && mail.messages.isEmpty(),
                    onRefresh = { if (!mail.loading) mail.refresh(sync = true) },
                    modifier = Modifier.weight(1f)
                ) {
                    LazyColumn(
                        state = scroll, modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = if (wide) 68.dp else 120.dp)
                    ) {
                        // A stable first item lets a live arrival appear when already at the top.
                        item(key = "top") { Spacer(Modifier.height(1.dp)) }
                        if (folderHits.isNotEmpty()) item(key = "folder-results") {
                            InboxFolderSearchResults(mail, folderHits)
                        }
                        if (mail.error.isNotEmpty() && mail.messages.isEmpty()) item {
                            val searching = view.search.isNotBlank()
                            StatusPanel(
                                Icons.Outlined.CloudOff,
                                if (searching) tr("검색 실패") else tr("메일을 불러올 수 없습니다"),
                                mail.error, tr("다시 시도"),
                                secondaryAction = if (searching) tr("검색어 지우기") else "",
                                secondaryClick = { if (searching) mail.closeSearch() }
                            ) { if (searching) mail.refresh() else mail.load() }
                        }
                        if (mail.messages.isEmpty() && !mail.loading && mail.error.isBlank()) item {
                            val empty = inboxEmptyMessage(
                                view, mail.accounts.any { it.optBoolean("enabled", true) }, mail.categorized
                            )
                            if (empty.category != null) {
                                EmptyInboxCategory(empty.category, mail.categoryCounts)
                            } else {
                                val icon = when {
                                    view.search.isNotBlank() || view.unread -> Icons.Outlined.SearchOff
                                    view.folder == "Snoozed" -> Icons.Outlined.Schedule
                                    view.folder == "INBOX" -> Icons.Outlined.Inbox
                                    else -> Icons.Outlined.Folder
                                }
                                StatusPanel(icon, empty.title, empty.detail, empty.action) {
                                    when (empty.actionKind) {
                                        InboxEmptyAction.CLEAR_SEARCH -> mail.closeSearch()
                                        InboxEmptyAction.SHOW_ALL -> mail.navigate(view.copy(unread = false))
                                        InboxEmptyAction.COMPOSE -> mail.compose()
                                        InboxEmptyAction.ACCOUNTS -> mail.page = Page.ACCOUNTS
                                        InboxEmptyAction.NONE -> Unit
                                    }
                                }
                            }
                        }
                        mail.messages.forEach { row ->
                            item(key = inboxRowKey(row, mail.threaded), contentType = "message") {
                                val animate = Modifier.animateItem(
                                    fadeInSpec = motion.defaultEffectsSpec(),
                                    placementSpec = motion.defaultSpatialSpec(),
                                    fadeOutSpec = motion.fastEffectsSpec()
                                )
                                if (fixedLeft) {
                                    Row(Modifier.fillMaxWidth().then(animate), verticalAlignment = Alignment.CenterVertically) {
                                        InboxMessageDragHandle(mail, row, dragController)
                                        Box(Modifier.weight(1f)) { MessageRow(mail, row) }
                                    }
                                } else {
                                    MessageRow(mail, row, animate)
                                }
                            }
                            if (!selecting && row.id == mail.expandedId) {
                                if (mail.inlineMessages.isEmpty()) item(key = "progress") {
                                    if (mail.inlineError.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
                                    else StatusPanel(Icons.Outlined.CloudOff, tr("대화를 열 수 없습니다"), mail.inlineError, tr("다시 시도")) {
                                        mail.expandThread(row)
                                    }
                                }
                                items(mail.inlineMessages, key = { "thread-" + it.id }, contentType = { "reply" }) { reply ->
                                    InlineMessage(mail, reply, Modifier.animateItem())
                                }
                            }
                        }
                        if (!mail.paginated && mail.more) item(key = "load-more") {
                            LaunchedEffect(mail.messages.size, mail.loading) {
                                if (!mail.loading && mail.error.isBlank()) mail.refresh(append = true)
                            }
                            Box(Modifier.fillMaxWidth().padding(12.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                                if (mail.loading) LoadingIndicator(modifier = Modifier.size(40.dp))
                                else TextButton({ mail.refresh(append = true) }) { Text(tr("메일 더 보기")) }
                            }
                        } else if (!mail.paginated && mail.messages.isNotEmpty()) item(key = "end-of-list") {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                Text(tr("더 이상 메시지가 없습니다"), style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                        }
                    }
                    // Keep the viewport and its end anchor identical on refresh.
                    if (mail.mutating || (mail.loading && mail.messages.isNotEmpty())) {
                        LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth())
                    } else if (mail.error.isNotBlank() && mail.messages.isNotEmpty()) {
                        Snackbar(
                            Modifier.align(Alignment.BottomCenter).padding(8.dp),
                            action = { TextButton({ mail.refresh() }) { Text(tr("다시 시도")) } }
                        ) { Text(mail.error, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            if (!gtd.active && !search.waiting) InboxPagination(mail)
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = if (mail.paginated && (mail.more || mail.pageStart > 0)) 62.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AnimatedVisibility(showTop && !gtd.active && !selecting && !search.waiting) {
                FilledTonalIconButton({ scope.launch { scroll.animateScrollToItem(0) } }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.KeyboardArrowUp, tr("맨 위로"))
                }
            }
            AnimatedVisibility(showFab, enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.defaultSpatialSpec()),
                exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec())) {
                ShellMatchFab(false, tr("메일 쓰기"), { mail.compose() })
            }
        }
    }
}

@Composable
internal fun StatusPanel(
    icon: ImageVector, title: String, detail: String, action: String = "",
    secondaryAction: String = "", secondaryClick: () -> Unit = {}, click: () -> Unit = {}
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = MaterialShapes.Cookie12Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(icon, null, Modifier.padding(24.dp).size(40.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action.isNotEmpty() || secondaryAction.isNotEmpty()) Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (action.isNotEmpty()) FilledTonalButton(click) { Text(action) }
            if (secondaryAction.isNotEmpty()) TextButton(secondaryClick) { Text(secondaryAction) }
        }
    }
}

internal fun mobileUnread(
    view: MailQuery, counts: org.json.JSONObject,
    folders: Map<String, List<org.json.JSONObject>>, roles: List<org.json.JSONObject>
): Int {
    fun unread(id: String, path: String) = inboxFolderRow(folders[id].orEmpty(), path)
        ?.optInt("unread_count")?.coerceAtLeast(0) ?: 0
    return when {
        view.search.isNotBlank() || view.folder == "Snoozed" -> 0
        view.roleView -> roles.sumOf { unread(it.str("accountId"), it.str("path")) }
        view.account.isEmpty() -> counts.optInt("total")
        view.folder == "INBOX" -> counts.optJSONObject("byAccount")?.optInt(view.account) ?: 0
        else -> unread(view.account, view.folder)
    }
}

@Composable
private fun InboxHeading(
    mail: Mailbox, desktop: Boolean, layout: String, menu: (() -> Unit)?, accounts: () -> Unit,
    search: MailSearchState, gtd: InboxGtdState, onBeforeSearch: () -> Unit
) {
    val view = mail.query
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var viewSettings by remember { mutableStateOf(false) }
    val orderSummary = inboxOrderSummary(view)
    val count = mobileUnread(view, mail.counts, mail.folders, mail.roleViewFolders)
    val header = if (desktop) inboxHeaderCount(view, mail.accounts, mail.folders, mail.counts, mail.total, mail.categorized) else null
    if (!desktop && search.editing) {
        MailSearchField(mail, search, onBeforeSearch, Modifier.heightIn(min = 64.dp))
    } else BoxWithConstraints(Modifier.fillMaxWidth()) {
        val roomy = maxWidth >= (if (menu != null) 380.dp else 328.dp)
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (!desktop && view.search.isNotBlank()) {
                BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("검색 닫기")) { mail.closeSearch() }
            } else if (menu != null) BarIcon(Icons.Outlined.Menu, tr("탐색 메뉴"), action = menu)
            Column(Modifier.weight(1f).clickable(onClickLabel = tr("계정 전환"), onClick = accounts)
                .heightIn(min = 48.dp).padding(start = if (menu == null) 12.dp else 4.dp),
                verticalArrangement = Arrangement.Center) {
                Text(inboxHeadingTitle(mail, view), style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (orderSummary.isNotBlank()) Text(orderSummary, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (header != null && !gtd.active) Text(header.text,
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = header.description })
            else if (!desktop && count > 0 && !gtd.active) Text(
                if (count > 999) "999+" else count.toString(), style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant)
            if (desktop) BarIcon(Icons.Outlined.Sync, tr("새로고침"), !mail.loading) {
                if (gtd.active) gtd.reload() else mail.refresh(sync = true)
            } else BarIcon(Icons.Outlined.Search, tr("메일 검색")) { search.open(context) }
            if (!gtd.active) {
                val select = { mail.endRowSelection(); mail.startRowSelection() }
                if (roomy) TextButton(select, Modifier.semantics { contentDescription = tr("메일 선택") },
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Icon(Icons.Outlined.Checklist, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("선택"), maxLines = 1)
                } else BarIcon(Icons.Outlined.Checklist, tr("메일 선택"), action = select)
            }
            BarIcon(Icons.Outlined.Tune, tr("보기 옵션")) { viewSettings = true }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
    if (viewSettings) InboxPreferences(mail, layout, gtd.active, accounts) { viewSettings = false }
}

@Composable
private fun InboxPreferences(mail: Mailbox, layout: String, taskTab: Boolean, accounts: () -> Unit, close: () -> Unit) {
    val view = mail.query
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("목록 보기 설정")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!taskTab && view.search.isEmpty() && view.folder != "Snoozed") {
                    Text(tr("정렬"), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("date" to tr("날짜순"), "from" to tr("보낸 사람순"), "subject" to tr("제목순")).forEach { (key, label) ->
                            FilterChip(view.sort == key, { mail.sort(view.copy(sort = key,
                                ascending = if (key == view.sort) view.ascending else key != "date")) }, { Text(label) })
                        }
                    }
                    TextButton({ mail.sort(view.copy(ascending = !view.ascending)) }) {
                        Icon(if (view.ascending) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward, null)
                        Text(if (view.ascending) tr("내림차순으로 변경") else tr("오름차순으로 변경"))
                    }
                    DirectorySwitch(tr("별표 메일 먼저"), view.starredFirst, true) { mail.sort(view.copy(starredFirst = it)) }
                    TextButton({ mail.sort(view.resetOrder()) }, enabled = !view.isDefaultOrder) { Text(tr("정렬 초기화")) }
                    HorizontalDivider()
                }
                if (!taskTab) DirectorySwitch(tr("안 읽음"), view.unread, true) { mail.navigate(view.copy(unread = it)) }
                Text(tr("페이지당 메시지"), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (size in INBOX_PAGE_SIZES) FilterChip(mail.prefs.optInt("pageSize", PAGE_SIZE) == size,
                        { mail.savePrefs(json("pageSize" to size)) }, { Text(tr("{1}개", size)) }, enabled = !mail.updatingPrefs)
                }
                Text(tr("레이아웃"), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, label) in layouts) FilterChip(layout == key,
                        { mail.savePrefs(json("layout" to key)) }, { Text(label) }, enabled = !mail.updatingPrefs)
                }
                HorizontalDivider()
                if (!taskTab) {
                    TextButton({ close(); mail.selectAllRows() }) { Text(tr("전체 선택")) }
                    TextButton({ close(); mail.navigate(MailQuery(view.account, search = "has:attachment")) }) {
                        Text(tr("첨부파일이 있는 메일"))
                    }
                }
                TextButton({ close(); accounts() }) { Text(tr("계정 전환")) }
                TextButton({ close(); mail.page = Page.SETTINGS }) { Text(tr("설정")) }
            }
        },
        dismissButton = { TextButton({ close(); mail.refresh(sync = true) }, enabled = !mail.loading) { Text(tr("새로고침")) } },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
private fun InboxPagination(mail: Mailbox) {
    if (mail.paginated && (mail.more || mail.pageStart > 0)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val range = "${mail.pageStart + 1}–${mail.pageStart + mail.messages.size}"
            Text(range + (mail.total?.let { " / $it" } ?: ""), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            BarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, tr("이전 페이지"), !mail.loading && mail.pageStart > 0) {
                mail.turnPage(false)
            }
            BarIcon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, tr("다음 페이지"), !mail.loading && mail.more) { mail.turnPage(true) }
        }
    }
}

@Composable
private fun InboxNavigation(
    fixed: Boolean, drawerState: DrawerState, modifier: Modifier, gesturesEnabled: Boolean,
    drawerContent: @Composable () -> Unit, content: @Composable () -> Unit
) {
    // A pinned list already contains the sidebar. Avoid a second set of off-screen controls.
    if (fixed) Box(modifier.fillMaxSize()) { content() }
    else ModalNavigationDrawer(drawerContent, modifier, drawerState, gesturesEnabled, content = content)
}

@Composable
private fun MailDrawer(
    mail: Mailbox, lock: () -> Unit, logout: () -> Unit, switch: () -> Unit,
    visible: Boolean, close: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    ModalDrawerSheet(
        modifier = Modifier.width(280.dp).then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        InboxSidebarContent(mail, close, modifier = Modifier.fillMaxWidth().weight(1f))
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            HorizontalDivider()
            ShellMatchProfileRow(mail, onClick = { menu = true }, modifier = Modifier.padding(top = 8.dp))
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                InboxUserMenu(mail, switch, lock, logout) { menu = false; close() }
            }
        }
    }
}
