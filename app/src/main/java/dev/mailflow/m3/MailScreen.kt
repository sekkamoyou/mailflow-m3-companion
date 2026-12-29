@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.mailflow.m3

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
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
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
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
                else -> 300f
            }
        )
    }
    var fixedLeftState by remember { mutableStateOf(false) }
    val dragController = remember { InboxDragController() }
    val scrollMemory = remember { mutableStateMapOf<String, InboxScrollPosition>() }
    val view = mail.query
    val message = mail.current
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
    var previousSearch by remember { mutableStateOf(view.search) }
    var pendingRestore by remember { mutableStateOf<InboxScrollPosition?>(null) }
    LaunchedEffect(view, mail.pageStart) {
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
            mail.expandedId != null -> mail.collapseThread()
            view.search.isNotBlank() -> mail.closeSearch()
            else -> mail.navigate(inboxNormalizedCategory(MailQuery(), mail.categorized))
        }
    }
    BackHandler(drawer.isOpen || mail.rowSelectionActive() || message != null || mail.expandedId != null ||
        !inboxAtRoot(view, mail.categorized)) { back() }
    if (switching) AccountSwitcher(mail, { switching = false }, onLogout)
    MailCommands(mail) {
        if (fixedLeftState) setLeftCollapsed(!leftCollapsed)
        else scope.launch { if (drawer.isOpen) drawer.close() else drawer.open() }
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        modifier = Modifier.onPreviewKeyEvent { event ->
            // A collapsed SearchBar may retain keyboard focus after its full-screen dialog closes.
            !mail.findingText && mail.page == Page.MAIL && mail.composing == null &&
                mail.keyHandler?.invoke(event.nativeKeyEvent) == true
        },
        gesturesEnabled = drawer.isOpen ||
            (message == null && !mail.rowSelectionActive() && !fixedLeftState),
        drawerContent = {
            MailDrawer(mail, onLock, onLogout) { scope.launch { drawer.close() } }
        }
    ) {
        Box(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val layout = mailLayout(mail.prefs.str("layout"))
                val split = mailSplit(layout, maxWidth.value, maxHeight.value)
                val fixedLeft = maxWidth >= 960.dp && maxHeight >= 480.dp
                SideEffect {
                    fixedLeftState = fixedLeft
                    mail.markSinglePane(split == Split.NONE)
                }
                val rail = !fixedLeft && maxWidth >= 840.dp && maxHeight >= 480.dp && split != Split.NONE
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
                        mail, scroll, split != Split.NONE, fixedLeft, showInboxCompose, layout, menuAction,
                        { switching = true }, dragController, rememberScroll
                    )
                }
                val reader: @Composable () -> Unit = {
                    ReaderPane(mail, spatial, effects)
                }
                val maxPane = (maxWidth.value - 720f).coerceIn(280f, 400f)
                if (fixedLeft) {
                    Row(
                        Modifier.fillMaxSize()
                            .padding(end = if (split != Split.NONE) 12.dp else 0.dp, bottom = 8.dp)
                    ) {
                        if (leftCollapsed) {
                            InboxCollapsedLeftRail(
                                onExpand = { setLeftCollapsed(false) },
                                onCompose = { mail.compose() },
                                onSettings = { mail.page = Page.SETTINGS }
                            )
                        } else {
                            val bounded = leftWidth.coerceIn(280f, maxPane)
                            Surface(
                                Modifier.width(bounded.dp).fillMaxHeight(),
                                shape = MaterialTheme.shapes.extraLarge,
                                color = MaterialTheme.colorScheme.surfaceContainer
                            ) {
                                Column(Modifier.fillMaxSize()) {
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        InboxSidebarContent(
                                            mail, close = {}, onLock = onLock, onLogout = onLogout,
                                            onCollapse = { setLeftCollapsed(true) },
                                            controller = dragController,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    Box(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        ExtendedFloatingActionButton(
                                            onClick = { mail.compose() },
                                            expanded = true,
                                            icon = { Icon(Icons.Outlined.Edit, tr("메일 쓰기")) },
                                            text = { Text(tr("편지쓰기")) },
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                            }
                            InboxLeftPaneResizeHandle(
                                width = bounded, min = 280f, max = maxPane,
                                onWidth = { leftWidth = it },
                                onCommit = {
                                    paneStore.edit { putFloat("width", leftWidth) }
                                    mail.savePrefs(json("sidebarWidth" to leftWidth.roundToInt().coerceIn(160, 400).toString()))
                                }
                            )
                        }
                        if (split != Split.NONE) {
                            MailPanes(layout, split, list, reader)
                        } else {
                            SinglePane(mail, message, list, spatial, effects)
                        }
                    }
                } else if (split != Split.NONE) {
                    Row(Modifier.fillMaxSize().padding(end = if (rail) 12.dp else 0.dp, bottom = 8.dp)) {
                        if (rail) NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            windowInsets = WindowInsets(0),
                            header = {
                                BarIcon(Icons.Outlined.Menu, tr("메뉴 열기")) { scope.launch { drawer.open() } }
                                Spacer(Modifier.height(4.dp))
                                FloatingActionButton({ mail.compose() }, containerColor = MaterialTheme.colorScheme.primary) {
                                    Icon(Icons.Outlined.Edit, tr("메일 쓰기"))
                                }
                                Spacer(Modifier.height(20.dp))
                            }
                        ) {
                            val scheduled = scheduledSidebarCounts(mail)
                            val pending = scheduled?.pending ?: 0
                            val attention = scheduled?.attention ?: 0
                            for ((page, icon, title) in listOf(
                                Triple(Page.MAIL, Icons.Outlined.Mail, tr("메일")),
                                Triple(Page.SCHEDULED, Icons.Outlined.Schedule, tr("예약")),
                                Triple(Page.CONTACTS, Icons.Outlined.Contacts, tr("연락처")),
                                Triple(Page.SETTINGS, Icons.Outlined.Settings, tr("설정"))
                            )) {
                                NavigationRailItem(selected = page == Page.MAIL, onClick = {
                                    if (page == Page.MAIL) mail.navigate(inboxNormalizedCategory(MailQuery(), mail.categorized)) else mail.page = page
                                }, icon = {
                                    if (page == Page.SCHEDULED && (pending > 0 || attention > 0)) {
                                        BadgedBox(badge = {
                                            Badge(
                                                containerColor = if (attention > 0) MaterialTheme.colorScheme.error
                                                else MaterialTheme.colorScheme.primary
                                            ) {
                                                Text(
                                                    if (attention > 0) (if (attention > 99) "99+" else attention.toString())
                                                    else if (pending > 99) "99+" else pending.toString()
                                                )
                                            }
                                        }) { Icon(icon, null) }
                                    } else Icon(icon, null)
                                }, label = { Text(title) })
                            }
                        }
                        MailPanes(layout, split, list, reader)
                    }
                } else {
                    SinglePane(mail, message, list, spatial, effects)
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
        Modifier.fillMaxSize().padding(top = 8.dp),
        shape = MaterialTheme.shapes.extraLarge,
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
                StatusPanel(Icons.Outlined.Drafts, tr("읽을 메일을 선택하세요"), "")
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
    accounts: () -> Unit,
    dragController: InboxDragController,
    onBeforeSearch: () -> Unit
) {
    val view = mail.query
    val colors = MaterialTheme.colorScheme
    val selecting = mail.rowSelectionActive()
    val atTop by remember { derivedStateOf { scroll.firstVisibleItemIndex == 0 } }
    val motion = MaterialTheme.motionScheme
    val showFab = showComposeFab && !selecting && mail.current == null
    Box(Modifier.fillMaxSize()) {
        Column {
            AnimatedContent(selecting, transitionSpec = {
                (fadeIn(motion.defaultEffectsSpec()) + slideInVertically(motion.defaultSpatialSpec()) { -it / 3 }) togetherWith
                    fadeOut(motion.fastEffectsSpec())
            }, label = "Selection tools") { selected ->
                if (selected) Box(Modifier.heightIn(min = 72.dp), contentAlignment = Alignment.Center) {
                    if (mail.selection.isEmpty()) InboxEmptySelectionBar(mail) else SelectionBar(mail)
                } else MailSearch(mail, menu, accounts, onBeforeSearch)
            }
            val rounded = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Column(Modifier.weight(1f).clip(rounded).background(colors.surface)) {
                if (!selecting) {
                    InboxHeading(mail, wide || fixedLeft, layout)
                    InboxSearchScopeBar(mail)
                }
                if (mail.mutating || (mail.loading && mail.messages.isNotEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth())
                PullToRefreshBox(
                    isRefreshing = mail.loading && mail.messages.isEmpty(),
                    onRefresh = { if (!mail.loading) mail.refresh(sync = true) },
                    modifier = Modifier.weight(1f)
                ) {
                    LazyColumn(
                        state = scroll, modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = if (wide) 12.dp else 96.dp)
                    ) {
                        // A stable first item lets a live arrival appear when already at the top.
                        item(key = "top") { Spacer(Modifier.height(1.dp)) }
                        if (mail.error.isNotEmpty()) item {
                            StatusPanel(Icons.Outlined.CloudOff, tr("메일을 불러올 수 없습니다"), mail.error, tr("다시 시도")) { mail.load() }
                        }
                        if (mail.messages.isEmpty() && !mail.loading && mail.error.isBlank()) item {
                            when {
                                mail.accounts.none { it.optBoolean("enabled", true) } ->
                                    StatusPanel(Icons.Outlined.AddCircleOutline, tr("이메일 계정을 연결하세요"),
                                        tr("계정을 연결하면 이곳에서 메일을 주고받을 수 있습니다."), tr("이메일 계정")) { mail.page = Page.ACCOUNTS }
                                view.search.isNotEmpty() || view.unread || view.category.isNotEmpty() ->
                                    StatusPanel(Icons.Outlined.SearchOff, tr("조건에 맞는 메일이 없습니다"),
                                        tr("다른 검색어나 필터를 사용해 보세요."), tr("필터 지우기")) {
                                        mail.navigate(MailQuery(view.account, view.folder))
                                    }
                                else -> StatusPanel(Icons.Outlined.Inbox, tr("편지함이 비어 있습니다"), tr("아래로 당겨 새 메일을 확인하세요."))
                            }
                        }
                        mail.messages.forEach { row ->
                            item(key = row.id, contentType = "message") {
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
                        if (!mail.paginated && mail.more && mail.error.isBlank()) item {
                            LaunchedEffect(mail.messages.size, mail.loading) {
                                if (!mail.loading) mail.refresh(append = true)
                            }
                            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                if (mail.loading) LoadingIndicator() else TextButton({ mail.refresh(append = true) }) { Text(tr("메일 더 보기")) }
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(showFab, Modifier.align(Alignment.BottomEnd).padding(16.dp),
            enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.defaultSpatialSpec()),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec())) {
            ExtendedFloatingActionButton(
                onClick = { mail.compose() }, expanded = atTop,
                icon = { Icon(Icons.Outlined.Edit, tr("메일 쓰기")) }, text = { Text(tr("편지쓰기")) },
                containerColor = colors.primary, contentColor = colors.onPrimary
            )
        }
    }
}

@Composable
internal fun StatusPanel(icon: ImageVector, title: String, detail: String, action: String = "", click: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = MaterialShapes.Cookie12Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(icon, null, Modifier.padding(24.dp).size(40.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action.isNotEmpty()) FilledTonalButton(click) { Text(action) }
    }
}

@Composable
private fun InboxHeading(mail: Mailbox, wide: Boolean, layout: String) {
    var sorting by remember { mutableStateOf(false) }
    var viewSettings by remember { mutableStateOf(false) }
    val view = mail.query
    val account = mail.accounts.find { it.id == view.account }
    val colors = MaterialTheme.colorScheme
    val count = if (account == null) mail.counts.optInt("total") else mail.counts.optJSONObject("byAccount")?.optInt(account.id) ?: 0
    val headerCount = inboxHeaderCount(view, mail.accounts, mail.folders, mail.counts, mail.total, mail.categorized)
    val orderSummary = inboxOrderSummary(view)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 20.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (view.search.isNotBlank()) tr("검색 결과") else view.title, Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (wide && headerCount != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        headerCount.text,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (headerCount.unknown || headerCount.stale) colors.onSurfaceVariant else colors.onSurface,
                        modifier = Modifier.semantics { contentDescription = headerCount.description }
                    )
                } else if (count > 0 && view.folder == "INBOX" && view.search.isEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Badge(containerColor = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
                        Text(if (count > 999) "999+" else count.toString())
                    }
                }
            }
            if (orderSummary.isNotBlank()) {
                Text(orderSummary, style = MaterialTheme.typography.labelSmall,
                    color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (account != null) Text(account.str("email_address"), style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton({ mail.navigate(view.copy(unread = !view.unread)) }) {
            if (view.unread) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp))
            Text(tr("안 읽음"))
        }
        BarIcon(Icons.Outlined.SelectAll, tr("메일 선택")) {
            mail.endRowSelection()
            mail.startRowSelection()
        }
        Box {
            BarIcon(Icons.Outlined.Tune, tr("보기 옵션")) { sorting = true }
            DropdownMenu(sorting, { sorting = false }) {
                DropdownMenuItem(text = { Text(tr("전체 선택")) }, enabled = mail.messages.isNotEmpty(),
                    leadingIcon = { Icon(Icons.Outlined.SelectAll, null) },
                    onClick = { sorting = false; mail.selectAllRows() })
                if (view.search.isEmpty() && view.folder != "Snoozed") {
                    listOf("date" to tr("날짜순"), "from" to tr("보낸 사람순"), "subject" to tr("제목순")).forEach { (key, label) ->
                        DropdownMenuItem(text = { Text(label) }, trailingIcon = {
                            if (view.sort == key) Icon(Icons.Outlined.Check, null)
                        }, onClick = { sorting = false; mail.sort(view.copy(sort = key, ascending = if (key == view.sort) view.ascending else key != "date")) })
                    }
                    DropdownMenuItem(text = { Text(if (view.ascending) tr("내림차순으로 변경") else tr("오름차순으로 변경")) },
                        onClick = { sorting = false; mail.sort(view.copy(ascending = !view.ascending)) })
                    DropdownMenuItem(text = { Text(tr("별표 메일 먼저")) },
                        trailingIcon = { if (view.starredFirst) Icon(Icons.Outlined.Check, null) },
                        onClick = { sorting = false; mail.sort(view.copy(starredFirst = !view.starredFirst)) })
                    DropdownMenuItem(text = { Text(tr("정렬 초기화")) }, enabled = !view.isDefaultOrder,
                        leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                        onClick = { sorting = false; mail.sort(view.resetOrder()) })
                    HorizontalDivider()
                }
                DropdownMenuItem(text = { Text(tr("목록 보기 설정")) }, leadingIcon = { Icon(Icons.Outlined.Tune, null) },
                    onClick = { sorting = false; viewSettings = true })
                DropdownMenuItem(text = { Text(tr("첨부파일이 있는 메일")) }, leadingIcon = { Icon(Icons.Outlined.AttachFile, null) },
                    onClick = { sorting = false; mail.navigate(MailQuery(view.account, search = "has:attachment")) })
                DropdownMenuItem(text = { Text(tr("새로고침")) }, leadingIcon = { Icon(Icons.Outlined.Sync, null) },
                    onClick = { sorting = false; mail.refresh(sync = true) })
                DropdownMenuItem(text = { Text(tr("설정")) }, leadingIcon = { Icon(Icons.Outlined.Settings, null) },
                    onClick = { sorting = false; mail.page = Page.SETTINGS })
            }
        }
    }
    if (viewSettings) {
        AlertDialog(
            onDismissRequest = { viewSettings = false },
            title = { Text(tr("목록 보기 설정")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tr("페이지당 메시지"), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val currentSize = mail.prefs.optInt("pageSize", PAGE_SIZE).coerceIn(10, INBOX_MAX_PAGE_SIZE)
                        for (size in INBOX_PAGE_SIZES) {
                            FilterChip(currentSize == size, {
                                if (!mail.updatingPrefs) mail.savePrefs(json("pageSize" to size))
                            }, { Text(tr("{1}개", size)) }, enabled = !mail.updatingPrefs)
                        }
                    }
                    Text(tr("레이아웃"), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((key, label) in layouts) {
                            FilterChip(layout == key, {
                                if (!mail.updatingPrefs) mail.savePrefs(json("layout" to key))
                            }, { Text(label) }, enabled = !mail.updatingPrefs)
                        }
                    }
                    Text(tr("정렬"), style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(view.unread, {
                            viewSettings = false
                            mail.navigate(view.copy(unread = !view.unread))
                        }, { Text(tr("안 읽음")) })
                        FilterChip(view.starredFirst, {
                            if (view.search.isEmpty() && view.folder != "Snoozed") {
                                viewSettings = false
                                mail.sort(view.copy(starredFirst = !view.starredFirst))
                            }
                        }, { Text(tr("별표 메일 먼저")) }, enabled = view.search.isEmpty() && view.folder != "Snoozed")
                        TextButton({
                            if (view.search.isEmpty() && view.folder != "Snoozed") {
                                viewSettings = false
                                mail.sort(view.resetOrder())
                            }
                        }, enabled = !view.isDefaultOrder && view.search.isEmpty() && view.folder != "Snoozed") {
                            Text(tr("정렬 초기화"))
                        }
                    }
                }
            },
            confirmButton = { TextButton({ viewSettings = false }) { Text(tr("닫기")) } }
        )
    }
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
    if (mail.categorized && view.folder == "INBOX" && view.search.isEmpty()) {
        val activeCategory = inboxCategorySelection(view, true)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            categories.forEach { (key, label) ->
                val unread = mail.categoryCounts.optJSONObject("counts")?.optInt(key) ?: 0
                val total = mail.categoryCounts.optJSONObject("totals")?.optInt(key) ?: 0
                FilterChip(activeCategory == key, { mail.navigate(view.copy(category = key)) },
                    label = { Text(label) },
                    trailingIcon = if (total == 0 && unread == 0) null else { {
                        Text(if (unread > 0) unread.toString() else total.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.semantics { contentDescription = tr("전체 {1}개, 안 읽음 {2}개", total, unread) })
                    } })
            }
        }
    }
}

@Composable
private fun MailDrawer(mail: Mailbox, lock: () -> Unit, logout: () -> Unit, close: () -> Unit) {
    ModalDrawerSheet {
        InboxSidebarContent(mail, close, lock, logout)
    }
}
