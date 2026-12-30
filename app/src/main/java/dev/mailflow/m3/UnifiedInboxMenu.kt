package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal const val UNIFIED_INBOX_VIEW = "INBOX"
internal const val UNIFIED_INBOX_MENU_DESCRIPTION =
    "모든 계정의 받은편지함, 보낸편지함, 임시 보관함 또는 보관함 보기"

internal val UNIFIED_INBOX_VIEWS = listOf(
    UNIFIED_INBOX_VIEW, "role:sent", "role:drafts", "role:archive"
)

internal fun unifiedInboxVisible(enabledAccountCount: Int): Boolean = enabledAccountCount >= 2

internal fun unifiedInboxSelectedView(query: MailQuery): String =
    if (query.account.isEmpty() && query.folder in UNIFIED_INBOX_VIEWS) query.folder else UNIFIED_INBOX_VIEW

internal fun unifiedInboxActive(query: MailQuery, page: Page): Boolean =
    page == Page.MAIL && query.account.isEmpty() && query.folder != "Snoozed"

internal fun unifiedInboxTitle(view: String): String = MailQuery(folder = view).title

internal fun unifiedInboxQuery(view: String): MailQuery = MailQuery(folder = view)

internal fun unifiedInboxBadge(view: String, unread: Int): Int =
    if (view == UNIFIED_INBOX_VIEW) unread.coerceAtLeast(0) else 0

internal fun unifiedInboxBadgeText(count: Int): String = if (count > 999) "999+" else count.toString()

internal fun unifiedAccountOpen(
    prefs: JSONObject, accountId: String, queryAccount: String, singleActiveAccount: Boolean
): Boolean {
    val states = prefs.optJSONObject("expandedAccounts")
    if (states != null && states.has(accountId)) return states.optBoolean(accountId, false)
    return queryAccount == accountId || singleActiveAccount
}

internal fun unifiedInboxIcon(view: String): ImageVector = when (view) {
    "role:sent" -> Icons.AutoMirrored.Outlined.Send
    "role:drafts" -> Icons.Outlined.Edit
    "role:archive" -> Icons.Outlined.Archive
    else -> Icons.Outlined.Inbox
}

// Matches web UnifiedNavItem: the row opens the view it names, while the icon button at the end
// switches the row between All Inboxes, All Sent, All Drafts and All Archive. The button is a
// sibling of the selectable row, so the two targets never overlap and stay separate for TalkBack.
@Composable
internal fun UnifiedInboxNavItem(
    view: String,
    isSelected: Boolean,
    unread: Int,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    stale: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    var menuOpen by remember(view) { mutableStateOf(false) }
    val label = unifiedInboxTitle(view)
    val badge = unifiedInboxBadge(view, unread)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(if (isSelected) colors.secondaryContainer else Color.Transparent),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .selectable(
                        selected = isSelected,
                        role = Role.Button,
                        onClick = { onSelect(view) }
                    )
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val tint = if (isSelected) colors.onSecondaryContainer else colors.onSurfaceVariant
                Icon(unifiedInboxIcon(view), null, Modifier.size(24.dp), tint = tint)
                Text(
                    label, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                    color = if (isSelected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (badge > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.primary,
                        contentColor = colors.onPrimary,
                        modifier = Modifier.semantics { contentDescription = if (stale) tr("오래된 안 읽음 {1}", badge) else tr("안 읽음 {1}", badge) }
                    ) {
                        Text(
                            (if (stale) "~" else "") + unifiedInboxBadgeText(badge),
                            Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            IconButton(
                onClick = { menuOpen = !menuOpen },
                modifier = Modifier.size(48.dp).semantics {
                    contentDescription = tr(UNIFIED_INBOX_MENU_DESCRIPTION)
                }
            ) {
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(24.dp),
                    tint = if (isSelected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            modifier = Modifier.width(maxWidth)
        ) {
            UNIFIED_INBOX_VIEWS.forEach { target ->
                DropdownMenuItem(
                    text = {
                        Text(
                            unifiedInboxTitle(target),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(unifiedInboxIcon(target), null, Modifier.size(20.dp))
                    },
                    trailingIcon = if (target == view) {
                        { Icon(Icons.Outlined.Check, null, Modifier.size(20.dp)) }
                    } else null,
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        selected = target == view
                    },
                    onClick = {
                        menuOpen = false
                        onSelect(target)
                    }
                )
            }
        }
    }
}
