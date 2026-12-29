package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("목록으로"))
                }
                Text(
                    subject,
                    Modifier.weight(1f).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(onClick = onPrev, enabled = hasPrev, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.KeyboardArrowUp, tr("이전 메일"))
                }
                IconButton(onClick = onNext, enabled = hasNext, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.KeyboardArrowDown, tr("다음 메일"))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { onReply(primary.mode) },
            enabled = enabled,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(m3ReplyIcon(primary.mode), primary.label)
        }
        Box {
            IconButton(
                onClick = { menu = true },
                enabled = enabled,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Outlined.ExpandMore, tr("답장 옵션"))
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(
                    text = { Text(secondary.label) },
                    leadingIcon = { Icon(m3ReplyIcon(secondary.mode), null) },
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
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier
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
