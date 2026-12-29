package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class InboxCategoryCount(val total: Int?, val unread: Int) {
    val totalLabel get() = total?.let { if (it > 9999) "9999+" else it.toString() }
    val badge get() = gtdSectionBadge(unread)
}

internal fun inboxCategoryCount(data: JSONObject, key: String): InboxCategoryCount {
    // The server omits categories with no messages. An absent totals map is not a zero count.
    val totals = data.optJSONObject("totals")?.takeIf { it.length() > 0 }
    return InboxCategoryCount(totals?.optInt(key)?.coerceAtLeast(0),
        data.optJSONObject("counts")?.optInt(key)?.coerceAtLeast(0) ?: 0)
}

internal fun otherCategoriesHaveMail(data: JSONObject, selected: String): Boolean? {
    val totals = data.optJSONObject("totals") ?: return null
    return categories.keys.any { it != selected && totals.optInt(it) > 0 }
}

@Composable
internal fun EmptyInboxCategory(key: String, counts: JSONObject) {
    val detail = when (otherCategoriesHaveMail(counts, key)) {
        true -> tr("다른 카테고리에는 메일이 있습니다.")
        false -> tr("받은편지함이 비어 있습니다.")
        null -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 60.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(tr("{1}에 메일이 없습니다", categories.getValue(key)),
            style = MaterialTheme.typography.titleMedium, fontSize = 15.sp, textAlign = TextAlign.Center)
        detail?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium, fontSize = 13.sp, textAlign = TextAlign.Center) }
    }
}

@Composable
internal fun InboxFilters(mail: Mailbox, gtd: InboxGtdState, wide: Boolean) {
    val view = mail.query
    if (view.folder != "INBOX" || view.search.isNotBlank() || (!mail.categorized && !gtd.visible)) return
    val active = inboxCategorySelection(view, mail.categorized)
    val scroll = key(view.account) { rememberScrollState() }
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 120.dp.toPx() }
    val colors = MaterialTheme.colorScheme
    val previous = wide && scroll.canScrollBackward
    val next = wide && scroll.canScrollForward
    Box(Modifier.fillMaxWidth().background(colors.surfaceContainerLowest)) {
        Row(
            // Keep the buttons outside the scroll viewport so that scrolling to a tab
            // always reveals its touch target, including for keyboard and TalkBack users.
            Modifier.fillMaxWidth()
                .padding(start = if (previous) 48.dp else 0.dp, end = if (next) 48.dp else 0.dp)
                .pointerInput(scroll, wide) {
                    if (!wide) return@pointerInput
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type != PointerEventType.Scroll || event.keyboardModifiers.isCtrlPressed) continue
                            val change = event.changes.firstOrNull() ?: continue
                            val delta = change.scrollDelta
                            if (!change.isConsumed && delta.x == 0f && delta.y != 0f &&
                                scroll.dispatchRawDelta(delta.y * 48.dp.toPx()) != 0f) change.consume()
                        }
                    }
                }.horizontalScroll(scroll).padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (mail.categorized) {
                categories.forEach { (key, label) ->
                    InboxPill(label, !gtd.active && active == key, inboxCategoryCount(mail.categoryCounts, key)) {
                        gtd.clear()
                        if (view.category != key) mail.navigate(view.copy(category = key))
                    }
                }
            }
            if (gtd.visible) {
                val inbox = gtdInboxAccountUnread(mail.counts, view.account)
                InboxPill(tr("받은편지함"), false, InboxCategoryCount(null, inbox),
                    emphasizeBadge = !gtd.active) { gtd.clear() }
                val sections = remember(gtd.sections, AppLanguage.code) { gtdDisplaySections(gtd.sections) }
                sections.forEach { section ->
                    InboxPill(section.label, gtd.selected == section.key, InboxCategoryCount(null, section.unread),
                        task = section.key) { gtd.select(section.key) }
                }
            }
        }
        if (previous) {
            IconButton({ scope.launch { scroll.animateScrollBy(-step) } },
                Modifier.align(Alignment.CenterStart).background(colors.surfaceContainerLowest)) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, tr("이전 분류"))
            }
        }
        if (next) {
            IconButton({ scope.launch { scroll.animateScrollBy(step) } },
                Modifier.align(Alignment.CenterEnd).background(colors.surfaceContainerLowest)) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, tr("다음 분류"))
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@Composable
private fun InboxPill(
    label: String, selected: Boolean, count: InboxCategoryCount,
    task: String? = null, emphasizeBadge: Boolean = selected, click: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = if (task != null) RoundedCornerShape(8.dp) else CircleShape
    val state = count.total?.let { tr("전체 {1}개, 안 읽음 {2}개", it, count.unread) }
        ?: if (count.unread > 0) tr("안 읽음 {1}", count.unread) else null
    // Match the 40dp visible button and leave a full 48dp touch and accessibility target.
    Box(Modifier.heightIn(min = 48.dp).widthIn(min = 64.dp).clip(shape)
        .selectable(selected, role = Role.Tab, onClick = click)
        .semantics { if (state != null) stateDescription = state }, contentAlignment = Alignment.Center) {
        Row(Modifier.heightIn(min = 40.dp).widthIn(min = 64.dp)
            .background(if (selected) colors.secondaryContainer else Color.Transparent, shape)
            .then(if (task != null) Modifier.border(1.dp, colors.outline, shape) else Modifier)
            .padding(horizontal = if (task != null) 16.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
        ) {
            Text(label, color = if (selected) colors.onSecondaryContainer else colors.primary,
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp, maxLines = 1)
            count.totalLabel?.let {
                Text(it, Modifier.clearAndSetSemantics {}, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall, fontSize = 10.sp, letterSpacing = 0.sp)
            }
            if (count.unread > 0) {
                val badge = when {
                    !emphasizeBadge -> colors.onSurfaceVariant
                    task != null -> gtdIndicatorColors(gtdSectionState(task), false).first
                    else -> colors.primary
                }
                Text(count.badge, Modifier.clearAndSetSemantics {}.background(badge, CircleShape)
                    .widthIn(min = 16.dp).padding(horizontal = 5.dp, vertical = 1.dp),
                    color = if (emphasizeBadge) colors.onPrimary else colors.surface,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                    lineHeight = 12.sp, letterSpacing = 0.sp, textAlign = TextAlign.Center)
            }
        }
    }
}
