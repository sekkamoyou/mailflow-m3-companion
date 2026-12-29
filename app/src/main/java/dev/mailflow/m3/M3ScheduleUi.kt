@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Scheduled send's M3 picker shell. The web SendLater sheet is used on phones and narrow windows
// (below 840dp, the same breakpoint as useMobile) and the dialog stays on large screens.
internal const val M3_SCHEDULE_SHEET_MAX_WIDTH = 840f

internal fun m3SchedulePickerUsesSheet(widthDp: Float): Boolean =
    !widthDp.isFinite() || widthDp < M3_SCHEDULE_SHEET_MAX_WIDTH

@Composable
internal fun useScheduleSheet(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return m3SchedulePickerUsesSheet(with(LocalDensity.current) { size.width.toDp().value })
}

@Composable
internal fun M3SchedulePickerSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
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
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium
        )
        HorizontalDivider()
        Column(
            Modifier.fillMaxWidth().then(modifier)
                .verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            content = content
        )
    }
}

@Composable
internal fun M3ScheduleSheetRow(
    label: String,
    icon: ImageVector? = null,
    detail: String? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val iconTint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val labelColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        danger -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    val leading: (@Composable () -> Unit)? = if (icon != null) {
        { Icon(icon, null, tint = iconTint) }
    } else null
    val trailing: (@Composable () -> Unit)? = if (detail != null) {
        {
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else null
    ListItem(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        leadingContent = leading,
        headlineContent = {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = labelColor)
        },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
