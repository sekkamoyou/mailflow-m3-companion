@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// M3 mobile ComposeModal layout rules, kept as pure helpers so narrow/wide behaviour can be
// unit tested without a device. The web mobile header drops secondary actions into a sheet on
// narrow phones while keeping Send and the title readable.
internal const val M3_COMPOSE_QUICK_ACTIONS_MIN_WIDTH = 380f
internal const val M3_COMPOSE_REPLY_TABS_MAX_WIDTH = 840f
internal const val M3_COMPOSE_TOOLBAR_COMPACT_MAX_WIDTH = 1120f
internal const val M3_COMPOSE_SEND_LABEL_MIN_WIDTH = 420f

internal fun m3ComposeHeaderShowsQuickActions(widthDp: Float): Boolean =
    widthDp.isFinite() && widthDp >= M3_COMPOSE_QUICK_ACTIONS_MIN_WIDTH

internal fun m3ComposeUsesReplyTabs(widthDp: Float, windowed: Boolean): Boolean =
    !windowed && (!widthDp.isFinite() || widthDp < M3_COMPOSE_REPLY_TABS_MAX_WIDTH)

// RichToolbar uses a 1120px container breakpoint. Smaller embedded editors
// (signatures, templates and quotes) retain their own 600dp breakpoint.
internal fun m3ComposeToolbarIsCompact(widthDp: Float, composeHeader: Boolean = true): Boolean =
    !widthDp.isFinite() || widthDp < (if (composeHeader) M3_COMPOSE_TOOLBAR_COMPACT_MAX_WIDTH else 600f)

internal fun m3ComposeShowsSendLabel(widthDp: Float): Boolean =
    widthDp.isFinite() && widthDp >= M3_COMPOSE_SEND_LABEL_MIN_WIDTH

internal enum class M3CopyField { CC, BCC }

// Mirrors the web mobile Cc/Bcc menu: each field opens on demand instead of a single toggle
// that always reveals both fields at once.
internal data class M3ComposeCopies(val showCc: Boolean = false, val showBcc: Boolean = false) {
    fun open(field: M3CopyField): M3ComposeCopies = when (field) {
        M3CopyField.CC -> copy(showCc = true)
        M3CopyField.BCC -> copy(showBcc = true)
    }

    fun reveal(cc: Boolean, bcc: Boolean): M3ComposeCopies =
        copy(showCc = showCc || cc, showBcc = showBcc || bcc)

    val menuItems: List<M3CopyField>
        get() = listOfNotNull(
            M3CopyField.CC.takeUnless { showCc },
            M3CopyField.BCC.takeUnless { showBcc }
        )
}

internal data class M3SenderGroup(val account: Sender, val choices: List<Sender>)

internal fun groupComposeSenders(options: List<Sender>): List<M3SenderGroup> {
    val groups = linkedMapOf<String, MutableList<Sender>>()
    for (option in options) groups.getOrPut(option.id) { mutableListOf() }.add(option)
    return groups.values.map { list -> M3SenderGroup(list.first(), list.toList()) }
}

internal fun m3ComposeSenderHeading(group: M3SenderGroup): String? {
    if (group.choices.size <= 1) return null
    val account = group.account.account
    return account.str("name").ifBlank { account.str("sender_name") }
        .ifBlank { account.str("email_address") }.trim().takeIf { it.isNotEmpty() }
}

// Compact phone formatting toolbar: the primary row keeps the most frequent tools (Bold,
// Italic, Link, Table) plus a More button that reveals the rest of the web mobile row.
internal val M3_COMPOSE_PRIMARY_TOOLS = listOf("bold", "italic", "link", "table")
internal val M3_COMPOSE_MORE_TOOLS = listOf(
    "underline", "strike", "styles", "heading", "ltr", "rtl", "quote", "code", "codeblock", "rule",
    "emoji", "image", "paste", "source", "bullet", "ordered", "outdent", "indent", "clear", "undo", "redo"
)

internal fun m3ComposeVisibleToolKeys(compact: Boolean, showMore: Boolean): Set<String> =
    if (!compact || showMore) (M3_COMPOSE_PRIMARY_TOOLS + M3_COMPOSE_MORE_TOOLS).toSet()
    else M3_COMPOSE_PRIMARY_TOOLS.toSet()

@Composable
internal fun M3ComposeActionSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        )
    ) {
        Text(
            title,
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            style = MaterialTheme.typography.titleLarge
        )
        HorizontalDivider()
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            content = content
        )
    }
}

@Composable
internal fun M3ComposeSheetAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    val trailing: (@Composable () -> Unit)? = if (selected) {
        { Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary) }
    } else null
    ListItem(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        headlineContent = { Text(label) },
        leadingContent = {
            Icon(
                icon, null,
                tint = when {
                    danger -> MaterialTheme.colorScheme.error
                    selected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

private fun priorityChoices() = listOf(
    Triple("high", tr("높음"), Icons.Outlined.PriorityHigh),
    Triple("normal", tr("보통"), Icons.Outlined.Flag),
    Triple("low", tr("낮음"), Icons.Outlined.ArrowDownward)
)

@Composable
internal fun ComposePriorityMenu(
    selected: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
        for ((key, label, icon) in priorityChoices()) {
            DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = { Icon(icon, null) },
                trailingIcon = { if (selected == key) Icon(Icons.Outlined.Check, null) },
                enabled = enabled,
                onClick = { onPick(key) }
            )
        }
    }
}

@Composable
internal fun M3ComposePrioritySheet(
    selected: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    M3ComposeActionSheet(tr("중요도"), onDismiss) {
        for ((key, label, icon) in priorityChoices()) {
            M3ComposeSheetAction(icon, label, enabled = enabled, selected = selected == key) { onPick(key) }
        }
        M3ComposeSheetAction(Icons.Outlined.Close, tr("취소")) { onDismiss() }
    }
}

@Composable
internal fun M3ComposeSenderMenu(
    expanded: Boolean,
    options: List<Sender>,
    selected: Sender?,
    onDismiss: () -> Unit,
    onSelect: (Sender) -> Unit
) {
    DropdownMenu(expanded, onDismiss) {
        for (group in groupComposeSenders(options)) {
            m3ComposeSenderHeading(group)?.let { heading ->
                Text(
                    heading,
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
            }
            for (sender in group.choices) {
                DropdownMenuItem(
                    text = { Text(sender.label) },
                    trailingIcon = {
                        if (selected?.selector == sender.selector) {
                            Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    },
                    onClick = { onSelect(sender) }
                )
            }
        }
    }
}

@Composable
internal fun M3ComposeCcBccMenu(
    expanded: Boolean,
    copies: M3ComposeCopies,
    onDismiss: () -> Unit,
    onOpen: (M3CopyField) -> Unit
) {
    DropdownMenu(expanded, onDismiss) {
        for (field in copies.menuItems) {
            DropdownMenuItem(
                text = { Text(if (field == M3CopyField.CC) tr("참조") else tr("숨은참조")) },
                onClick = { onOpen(field) }
            )
        }
    }
}

@Composable
internal fun M3ComposeReplyTabs(replyAll: Boolean, enabled: Boolean, onSelect: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (all in listOf(false, true)) {
            val selected = replyAll == all
            TextButton(
                onClick = { if (!selected) onSelect(all) },
                enabled = enabled,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Icon(
                    if (all) Icons.AutoMirrored.Outlined.ReplyAll else Icons.AutoMirrored.Outlined.Reply,
                    null, Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (all) tr("전체 답장") else tr("답장"),
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
        }
    }
}
