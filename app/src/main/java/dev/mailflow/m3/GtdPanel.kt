package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class GtdPanelHooks(
    val onOpenMessage: ((JSONObject) -> Unit)? = null,
    val onOpenInbox: (() -> Unit)? = null,
    val onOpenFullList: ((String) -> Unit)? = null,
    val onCollapse: (() -> Unit)? = null,
    val onOpenSettings: (() -> Unit)? = null
)

@Composable
internal fun GtdRowItem(
    row: GtdDisplayRow,
    selected: Boolean,
    variant: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onMenu: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val sidebar = variant == "sidebar"
    val stateForColor = if (row.section == "waiting") row.kind else row.section
    val (stateFg, stateBg) = gtdIndicatorColors(stateForColor, false)
    val days = if (row.section == "waiting") gtdAgingDays(row.agingDate) else null
    val stale = days != null && days > GTD_STALE_DAYS
    val (pillFg, pillBg) = gtdIndicatorColors(row.kind, stale)
    val selectedBg = if (sidebar) scheme.secondaryContainer.copy(alpha = 0.5f) else scheme.surfaceContainerHighest
    val subject = row.message.str("subject").ifBlank { tr("(제목 없음)") }
    val preview = row.message.str("gist").ifBlank { row.message.str("snippet") }.ifBlank { "\u00A0" }
    val sender = row.sender.ifBlank { row.message.sender }
    val horizontalStart = if (sidebar) 12.dp else 14.dp
    val vertical = if (sidebar) 7.dp else 9.dp
    val hoverState = LocalGtdHover.current
    val hoverSource = remember(row.message.id) { MutableInteractionSource() }
    // Only the right-sidebar rows feed the hovered-row GTD shortcuts (t/w/e), matching the web.
    LaunchedEffect(hoverSource, hoverState, row.message.id, sidebar) {
        if (!sidebar) return@LaunchedEffect
        hoverSource.interactions.collect { interaction ->
            when (interaction) {
                is HoverInteraction.Enter -> hoverState?.enter(row.message, row.states)
                is HoverInteraction.Exit -> hoverState?.leave(row.message)
            }
        }
    }
    DisposableEffect(hoverState, row.message.id, sidebar) {
        onDispose { if (sidebar) hoverState?.leave(row.message) }
    }
    Row(
        Modifier.fillMaxWidth()
            .hoverable(hoverSource)
            .background(if (selected) selectedBg else Color.Transparent)
            .height(IntrinsicSize.Min)
    ) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(stateFg))
        Column(
            Modifier.weight(1f)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(start = horizontalStart, end = 4.dp, top = vertical, bottom = vertical)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!sidebar && row.unread) {
                    Box(Modifier.size(7.dp).background(scheme.primary, CircleShape))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    sender,
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = if (sidebar) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    fontWeight = if (row.unread) FontWeight.Bold else if (sidebar) FontWeight.Medium else FontWeight.Normal,
                    color = if (row.unread) scheme.onSurface else scheme.onSurfaceVariant
                )
                if (row.section == "waiting" && days != null) {
                    Spacer(Modifier.width(4.dp))
                    Surface(shape = MaterialTheme.shapes.small, color = pillBg) {
                        Text(
                            gtdAgingLabel(days),
                            Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                .semantics { contentDescription = tr("{1}: 라벨이 있는 가장 오래된 메일의 경과 일수: {2}", gtdNames[row.kind] ?: row.kind, days) },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = pillFg
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    messageDate(row.message.str("date")),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1
                )
                IconButton(onClick = onMenu, enabled = enabled, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.MoreVert, tr("업무 처리"), Modifier.size(18.dp),
                        tint = scheme.onSurfaceVariant)
                }
            }
            Text(
                subject,
                style = if (sidebar) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                fontWeight = if (!sidebar && row.unread) FontWeight.SemiBold else FontWeight.Normal,
                color = if (!sidebar && row.unread) scheme.onSurface else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                preview,
                style = if (sidebar) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Draw over the list so a background load cannot move its rows or change the viewport. */
@Composable
internal fun GtdRefreshOverlay(
    loading: Boolean,
    error: String,
    onRetry: () -> Unit,
    onDismiss: (() -> Unit)?
) {
    if (loading) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (error.isNotBlank()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 2.dp) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                TextButton(onRetry) { Text(tr("다시 시도")) }
                if (onDismiss != null) IconButton(onDismiss) {
                    Icon(Icons.Outlined.Close, tr("닫기"))
                }
            }
        }
    }
}

@Composable
internal fun GtdDesktopPanel(
    mail: Mailbox,
    modifier: Modifier = Modifier,
    accountScope: String = mail.query.account,
    hooks: GtdPanelHooks = GtdPanelHooks()
) {
    val plugin = mail.pluginActive("gtd")
    val active = plugin && gtdActiveForContext(mail.accounts, accountScope)
    if (!active) return

    val context = LocalContext.current
    val store = remember { context.getSharedPreferences("gtd-panel", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var collapsed by remember(mail) { mutableStateOf(gtdCollapsedParse(store.getString("collapsed", null))) }
    var sections by remember(mail, accountScope) { mutableStateOf<JSONObject?>(null) }
    var loading by remember(mail, accountScope) { mutableStateOf(false) }
    var error by remember(mail, accountScope) { mutableStateOf("") }
    var generation by remember(mail) { mutableIntStateOf(0) }
    var expanded by remember(mail) { mutableStateOf(emptySet<String>()) }
    var opening by remember(mail) { mutableStateOf("") }
    var selected by remember(mail) { mutableStateOf<GtdDisplayRow?>(null) }

    val gtdAccounts = mail.accounts.filter { it.gtdActive && it.optBoolean("enabled", true) }
    val accountsKey = gtdAccounts.joinToString("|") {
        it.id + ":" + it.optJSONObject("gtd_folders")?.toString().orEmpty()
    }

    // Server preference wins once loaded; local storage keeps the choice when offline.
    LaunchedEffect(mail.prefs.optString("gtdCollapsedSections")) {
        val server = mail.prefs.optJSONObject("gtdCollapsedSections") ?: return@LaunchedEffect
        val parsed = gtdCollapsedParse(server.toString())
        collapsed = parsed
        store.edit { putString("collapsed", parsed.toString()) }
    }

    LaunchedEffect(mail, accountScope, accountsKey, mail.gtdRevision, GtdOpenTracker.revision, generation, plugin) {
        if (!plugin || !gtdActiveForContext(mail.accounts, accountScope)) {
            sections = null
            return@LaunchedEffect
        }
        loading = true
        error = ""
        try {
            val fresh = gtdLoadSections(mail.api, accountScope, 50)
            ensureActive()
            sections = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            error = e.userMessage()
        } finally {
            if (isActive) loading = false
        }
    }

    fun toggleSection(key: String) {
        val next = gtdCollapsedToggle(collapsed, key)
        collapsed = next
        store.edit { putString("collapsed", next.toString()) }
        mail.savePrefs(json("gtdCollapsedSections" to next))
    }

    fun openRow(row: GtdDisplayRow) {
        if (opening.isNotEmpty()) return
        opening = row.message.id
        scope.launch {
            try {
                gtdOpenRowFromSurface(mail, row.message, row.states, accountScope, hooks.onOpenMessage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mail.show(gtdErrorText(e))
            } finally {
                opening = ""
            }
        }
    }

    selected?.let { row ->
        key(row.message.id) {
            GtdActions(mail, row.message, row.states, close = {
                selected = null
                generation++
                GtdOpenTracker.revision++
            })
        }
    }

    val display = remember(sections) { sections?.let { gtdDisplaySections(it) }.orEmpty() }
    val loaded = sections != null
    val allClear = loaded && display.all { it.total == 0 && it.rows.isEmpty() }

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    tr("업무 정리"),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (allClear) {
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primaryContainer) {
                        Text(
                            tr("받은 편지함 제로 ✓"),
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                if (hooks.onOpenFullList != null) {
                    IconButton(onClick = { hooks.onOpenFullList.invoke("") }) {
                        Icon(Icons.Outlined.OpenInFull, tr("전체 목록 열기"), Modifier.size(18.dp))
                    }
                }
                if (hooks.onOpenSettings != null) {
                    IconButton(onClick = { hooks.onOpenSettings.invoke() }) {
                        Icon(Icons.Outlined.Settings, tr("업무 정리 설정"), Modifier.size(18.dp))
                    }
                }
                if (hooks.onCollapse != null) {
                    IconButton(onClick = { hooks.onCollapse.invoke() }) {
                        Icon(Icons.Outlined.ChevronRight, tr("오른쪽 사이드바 숨기기"))
                    }
                }
            }
            HorizontalDivider()
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    sections == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (!loading && error.isBlank()) {
                            Text(tr("이 목록에 메일이 없습니다."), Modifier.padding(20.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    allClear -> Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        GtdPet(mail, Modifier, 104.dp)
                        Text(tr("모두 처리됨"), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Text(tr("처리할 항목이 없습니다."), Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        display.forEach { section ->
                            val folded = collapsed.optBoolean(section.key)
                            val state = gtdSectionState(section.key)
                            val stateColor = gtdIndicatorColors(state, false).first
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { toggleSection(section.key) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .semantics { contentDescription = tr("{1} 전환", section.label) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (folded) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore,
                                    null,
                                    Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    section.label.uppercase(),
                                    Modifier.weight(1f).padding(start = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = stateColor
                                )
                            }
                            if (!folded) {
                                val isExpanded = section.key in expanded
                                val preview = gtdPreview(section, isExpanded)
                                preview.rows.forEach { row ->
                                    key(row.message.id) {
                                        GtdRowItem(
                                            row = row,
                                            selected = GtdOpenTracker.selected(row.message, mail.current),
                                            variant = "sidebar",
                                            enabled = opening != row.message.id,
                                            onClick = { openRow(row) },
                                            onMenu = { selected = row }
                                        )
                                    }
                                }
                                if (preview.expandable) {
                                    TextButton(
                                        onClick = {
                                            expanded = if (isExpanded) expanded - section.key else expanded + section.key
                                        },
                                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(gtdPreviewToggleLabel(section, isExpanded),
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                GtdRefreshOverlay(loading, error, onRetry = { generation++ },
                    onDismiss = if (loaded) ({ error = "" }) else null)
            }
        }
    }
}

@Composable
internal fun GtdTabStrip(
    mail: Mailbox,
    sections: JSONObject?,
    activeTab: String?,
    accountScope: String,
    onSelect: (String?) -> Unit
) {
    if (!mail.pluginActive("gtd") || !gtdActiveForContext(mail.accounts, accountScope)) return
    val display = remember(sections) { gtdDisplaySections(sections) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterChip(activeTab == null, { onSelect(null) }, label = { Text(tr("받은편지함")) })
        display.forEach { section ->
            val badge = gtdSectionBadge(section.unread)
            FilterChip(
                selected = activeTab == section.key,
                onClick = { onSelect(if (activeTab == section.key) null else section.key) },
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(section.label)
                        if (badge.isNotEmpty()) {
                            Text(badge, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            )
        }
    }
}

@Composable
internal fun GtdTabListPane(
    mail: Mailbox,
    activeTab: String,
    sections: JSONObject?,
    accountScope: String,
    onSelect: (String?) -> Unit,
    onRefresh: () -> Unit,
    listState: LazyListState = rememberLazyListState()
) {
    val display = remember(sections) { gtdDisplaySections(sections) }
    val section = display.firstOrNull { it.key == activeTab }
    val scope = rememberCoroutineScope()
    var opening by remember(mail) { mutableStateOf("") }
    var selected by remember(mail) { mutableStateOf<GtdDisplayRow?>(null) }

    selected?.let { row ->
        key(row.message.id) {
            GtdActions(mail, row.message, row.states, close = {
                selected = null
                onRefresh()
            })
        }
    }

    if (section == null || section.rows.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
            Text(
                tr("아직 아무것도 없습니다"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(section.rows, key = { it.message.id }) { row ->
            GtdRowItem(
                row = row,
                selected = GtdOpenTracker.selected(row.message, mail.current),
                variant = "list",
                enabled = opening != row.message.id,
                onClick = {
                    if (opening.isNotEmpty()) return@GtdRowItem
                    opening = row.message.id
                    scope.launch {
                        try {
                            gtdOpenRowFromSurface(mail, row.message, row.states, accountScope)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            mail.show(gtdErrorText(e))
                        } finally {
                            opening = ""
                        }
                    }
                },
                onMenu = { selected = row }
            )
        }
    }
}
