@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.ScheduleSend
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal const val SHELL_DESKTOP_WIDTH = 840f
internal const val SHELL_FIXED_WIDTH = 1200f
internal const val SHELL_MIN_HEIGHT = 480f
internal const val SHELL_DRAWER_WIDTH = 280f
internal const val SHELL_RAIL_WIDTH = 80f

internal data class ShellMetrics(
    val desktop: Boolean,
    val fixedLeft: Boolean,
    val rail: Boolean
)

// Web MailApp: a separating hinge takes precedence; otherwise 840dp starts the desktop
// header/rail and 1200dp pins the folder sidebar.
internal fun shellMetrics(width: Float, height: Float, fold: PaneBoundary?): ShellMetrics {
    val desktop = fold == null && width >= SHELL_DESKTOP_WIDTH && height >= SHELL_MIN_HEIGHT
    val fixedLeft = desktop && width >= SHELL_FIXED_WIDTH
    return ShellMetrics(desktop, fixedLeft, desktop && !fixedLeft)
}

internal fun shellHeaderBrandWidth(fixedLeft: Boolean, collapsed: Boolean, sidebarWidth: Float, maxPane: Float): Float =
    if (fixedLeft && !collapsed) sidebarWidth.coerceIn(SHELL_DRAWER_WIDTH, maxPane) else SHELL_RAIL_WIDTH

internal fun shellAccountColor(value: String): Color? {
    val hex = value.trim()
    if (hex.length != 7 || !hex.startsWith('#')) return null
    val rgb = hex.substring(1).toIntOrNull(16) ?: return null
    return Color(rgb or 0xff000000.toInt())
}

@Composable
internal fun ShellMatchAccountMark(account: JSONObject, size: Dp = 8.dp) {
    val icon = account.str("icon")
    if (icon.isNotBlank()) {
        Text(icon, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        return
    }
    val color = shellAccountColor(account.str("color")) ?: MaterialTheme.colorScheme.primary
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

@Composable
internal fun ShellMatchNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, Modifier.size(24.dp),
            tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
            color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ShellMatchRailItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().height(64.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier.width(56.dp).height(32.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (selected) colors.secondaryContainer else Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(24.dp),
                    tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
            Text(label, style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                maxLines = 1)
        }
    }
}

@Composable
internal fun ShellMatchFab(
    extended: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    if (extended) {
        Surface(
            onClick = onClick,
            modifier = modifier.height(56.dp).semantics { contentDescription = label },
            shape = RoundedCornerShape(16.dp),
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            shadowElevation = 0.dp
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.DriveFileRenameOutline, null, Modifier.size(24.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    } else {
        Surface(
            onClick = onClick,
            modifier = modifier.size(56.dp).semantics { contentDescription = label },
            shape = RoundedCornerShape(16.dp),
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            shadowElevation = 6.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.DriveFileRenameOutline, null, Modifier.size(24.dp))
            }
        }
    }
}

@Composable
internal fun ShellMatchHeader(
    mail: Mailbox,
    state: MailSearchState,
    before: () -> Unit,
    brandWidth: Dp,
    showBrand: Boolean,
    onToggle: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().height(80.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.width(brandWidth).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onToggle != null) {
                IconButton(onClick = onToggle, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Menu, tr("왼쪽 사이드바 숨기기 또는 표시"), Modifier.size(24.dp),
                        tint = colors.onSurface)
                }
            }
            if (showBrand && brandWidth > 160.dp) {
                Spacer(Modifier.width(8.dp))
                MailFlowMark(Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    mail.appearance.name.ifBlank { mail.instanceName },
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Surface(
                if (state.editing) Modifier.widthIn(max = 720.dp).fillMaxWidth().heightIn(min = 56.dp)
                else Modifier.widthIn(max = 720.dp).fillMaxWidth().height(56.dp),
                shape = CircleShape,
                color = colors.surfaceContainerHigh
            ) {
                if (state.editing) {
                    MailSearchField(mail, state, before)
                } else {
                    Row(
                        Modifier.fillMaxSize().clickable { state.open(context) }
                            .semantics { contentDescription = tr("메일 검색") }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Search, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            mail.query.search.ifBlank { tr("검색…") },
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (mail.query.search.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ShellMatchProfileAvatar(mail: Mailbox, size: Dp = 26.dp) {
    val selected = mail.accounts.find { it.id == mail.query.account }
    val label = selected?.str("name") ?: mail.user.str("displayName").ifBlank { mail.user.str("username") }
    val image = if (selected == null) rememberProfilePhoto(mail.user.str("avatar")) else null
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center) {
        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(initial(label), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
internal fun ShellMatchProfileRow(
    mail: Mailbox, onClick: () -> Unit, modifier: Modifier = Modifier, expanded: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val name = mail.user.str("displayName").ifBlank { mail.user.str("username") }
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClickLabel = tr("계정 전환"), onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ShellMatchProfileAvatar(mail, 26.dp)
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, tr("계정 전환"), Modifier.size(24.dp),
            tint = colors.onSurfaceVariant)
    }
}

@Composable
internal fun ShellMatchRail(
    page: Page,
    onMenu: () -> Unit,
    onMail: () -> Unit,
    onContacts: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.width(SHELL_RAIL_WIDTH.dp).fillMaxHeight().background(colors.surfaceContainerLow),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(4.dp))
        IconButton(onClick = onMenu, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Outlined.Menu, tr("탐색 메뉴"), Modifier.size(24.dp), tint = colors.onSurface)
        }
        Spacer(Modifier.height(4.dp))
        ShellMatchRailItem(tr("메일"), Icons.Outlined.Mail, page == Page.MAIL, onClick = onMail)
        ShellMatchRailItem(tr("연락처"), Icons.Outlined.Contacts, page == Page.CONTACTS, onClick = onContacts)
        ShellMatchRailItem(tr("설정"), Icons.Outlined.Settings, page == Page.SETTINGS, onClick = onSettings)
    }
}

@Composable
private fun SidebarRailDestination(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    badge: String = "",
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(56.dp, 48.dp).clip(RoundedCornerShape(24.dp))
            .background(if (active) colors.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label; selected = active },
        contentAlignment = Alignment.Center
    ) {
        content()
        if (badge.isNotEmpty()) {
            Surface(
                Modifier.align(Alignment.TopEnd),
                shape = RoundedCornerShape(10.dp),
                color = colors.primary, contentColor = colors.onPrimary
            ) {
                Text(badge, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun ShellMatchCollapsedSidebar(
    mail: Mailbox,
    page: Page,
    onCompose: () -> Unit,
    onMail: () -> Unit,
    onContacts: () -> Unit,
    onSettings: () -> Unit,
    onProfile: () -> Unit,
    onLock: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.width(SHELL_RAIL_WIDTH.dp).fillMaxHeight().background(colors.surfaceContainerLow),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(4.dp))
        ShellMatchFab(false, tr("메일 쓰기"), onCompose)
        Spacer(Modifier.height(8.dp))
        Column(Modifier.width(56.dp).weight(1f).verticalScroll(rememberScrollState())) {
            ShellMatchRailItem(tr("메일"), Icons.Outlined.Mail, page == Page.MAIL, onClick = onMail)
            ShellMatchRailItem(tr("연락처"), Icons.Outlined.Contacts, page == Page.CONTACTS, onClick = onContacts)
            ShellMatchRailItem(tr("설정"), Icons.Outlined.Settings, page == Page.SETTINGS, onClick = onSettings)

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            val accounts = mail.accounts.filter { it.optBoolean("enabled", true) }
            val query = mail.query
            if (unifiedInboxVisible(accounts.size)) {
                val view = unifiedInboxSelectedView(query)
                val unread = unifiedInboxBadge(view, mail.counts.optInt("total"))
                val stale = !mail.counts.optBoolean("complete", true)
                SidebarRailDestination(
                    unifiedInboxTitle(view), unifiedInboxActive(query, page),
                    onClick = { mail.navigate(unifiedInboxQuery(view)) },
                    badge = if (unread > 0) (if (stale) "~" else "") + unifiedInboxBadgeText(unread) else ""
                ) { Icon(unifiedInboxIcon(view), null) }
            }
            val snoozed = query.account.isEmpty() && query.folder == "Snoozed"
            if (mail.counts.optInt("snoozed") > 0 || snoozed) {
                SidebarRailDestination(
                    folderName("Snoozed"), page == Page.MAIL && snoozed,
                    onClick = { mail.navigate(MailQuery(folder = "Snoozed")) }
                ) { Icon(Icons.Outlined.Schedule, null) }
            }
            val scheduled = scheduledSidebarCounts(mail)
            val pending = scheduled?.pending ?: 0
            val attention = scheduled?.attention ?: 0
            if (pending > 0 || attention > 0 || page == Page.SCHEDULED || (mail.api.demo && scheduled == null)) {
                SidebarRailDestination(
                    tr("예약 메일함"), page == Page.SCHEDULED,
                    onClick = { mail.page = Page.SCHEDULED },
                    badge = if (pending > 0) unifiedInboxBadgeText(pending) else ""
                ) {
                    Box {
                        Icon(Icons.AutoMirrored.Outlined.ScheduleSend, null)
                        if (attention > 0) Box(Modifier.align(Alignment.TopStart).size(8.dp)
                            .background(colors.error, CircleShape)
                            .semantics { contentDescription = scheduledAttentionLabel(attention) })
                    }
                }
            }
            accounts.forEach { account ->
                val name = account.str("name").ifBlank { account.str("email_address") }
                SidebarRailDestination(
                    account.str("email_address").ifBlank { name },
                    page == Page.MAIL && query.account == account.id,
                    onClick = {
                        mail.getFolders(account.id)
                        mail.navigate(MailQuery(account.id))
                    },
                    badge = inboxAccountUnreadBadge(mail.counts, account.id)?.text.orEmpty()
                ) {
                    Box(Modifier.size(30.dp).background(shellAccountColor(account.str("color")) ?: colors.primary, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Text(initial(name), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        var menu by remember(mail) { mutableStateOf(false) }
        Box(Modifier.padding(bottom = 20.dp)) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable { menu = true }
                    .semantics { contentDescription = tr("계정 전환") },
                contentAlignment = Alignment.Center
            ) { ShellMatchProfileAvatar(mail, 26.dp) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                InboxUserMenu(mail, onProfile, onLock, onLogout) { menu = false }
            }
        }
    }
}
