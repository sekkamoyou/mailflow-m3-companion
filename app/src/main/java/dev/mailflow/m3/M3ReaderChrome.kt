package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Mobile reader chrome matching the M3 0.10.0 web reading screen: a back bar with the subject and
// previous/next message controls, then a compact toolbar with the reply split button, archive,
// adaptive shortcut buttons and More.

@Composable
internal fun M3ReaderBackBar(
    subject: String,
    hasPrev: Boolean,
    hasNext: Boolean,
    onBack: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainerLowest) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                        contentDescription = tr("목록으로")
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Outlined.ChevronLeft, null, Modifier.size(24.dp))
                    Spacer(Modifier.width(2.dp))
                    Text(
                        tr("뒤로"),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                }
                Text(
                    subject,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(
                    onClick = onPrev,
                    enabled = hasPrev,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = colors.onSurfaceVariant,
                        disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.3f)
                    )
                ) {
                    Icon(Icons.Outlined.ExpandLess, tr("이전 메일"))
                }
                IconButton(
                    onClick = onNext,
                    enabled = hasNext,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = colors.onSurfaceVariant,
                        disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.3f)
                    )
                ) {
                    Icon(Icons.Outlined.ExpandMore, tr("다음 메일"))
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
        }
    }
}

private fun m3ReplyIcon(mode: String): ImageVector =
    if (mode == "replyAll") Icons.AutoMirrored.Outlined.ReplyAll else Icons.AutoMirrored.Outlined.Reply

@Composable
internal fun M3ReaderSplitButton(
    primary: M3ReplyChoice,
    secondary: M3ReplyChoice,
    enabled: Boolean,
    onReply: (String) -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val firstShape = RoundedCornerShape(
        topStart = 20.dp, bottomStart = 20.dp, topEnd = 4.dp, bottomEnd = 4.dp
    )
    val secondShape = RoundedCornerShape(
        topStart = 4.dp, bottomStart = 4.dp, topEnd = 20.dp, bottomEnd = 20.dp
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            Modifier
                .size(width = 48.dp, height = 40.dp)
                .clip(firstShape)
                .background(colors.secondaryContainer)
                .clickable(enabled = enabled) { onReply(primary.mode) }
                .semantics { contentDescription = primary.label },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                m3ReplyIcon(primary.mode), null,
                tint = colors.onSecondaryContainer.copy(alpha = if (enabled) 1f else 0.38f)
            )
        }
        Box {
            Box(
                Modifier
                    .size(width = 48.dp, height = 40.dp)
                    .clip(secondShape)
                    .background(colors.secondaryContainer)
                    .clickable(enabled = enabled) { menu = true }
                    .semantics { contentDescription = tr("답장 옵션") },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Outlined.ExpandMore, null,
                    tint = colors.onSecondaryContainer.copy(alpha = if (enabled) 1f else 0.38f)
                )
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(
                    text = { Text(secondary.label) },
                    onClick = {
                        menu = false
                        onReply(secondary.mode)
                    }
                )
            }
        }
    }
}

@Composable
internal fun M3ReaderChip(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Surface(modifier, shape = MaterialTheme.shapes.extraSmall, color = containerColor) {
        Text(
            text,
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
