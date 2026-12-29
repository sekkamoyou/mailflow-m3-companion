@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Compact compose measurements mirrored from the web ComposeModal (0.10.0).
internal const val M3_COMPOSE_HEADER_HEIGHT_DP = 56
internal const val M3_COMPOSE_FIELD_HEIGHT_DP = 48
internal const val M3_COMPOSE_FIELD_LABEL_WIDTH_DP = 64
internal const val M3_COMPOSE_TOOLBAR_HEIGHT_DP = 48
internal const val M3_COMPOSE_SEND_TEXT_MIN_WIDTH_DP = 360f

// The web compact header keeps the trash, flag and clock buttons down to 360px and swaps them
// for the overflow sheet on narrower phones. The existing 380px quick-action threshold stays
// the single source of truth so unit tests and the screen agree.
internal fun m3ComposeHeaderShowsOverflow(widthDp: Float): Boolean =
    !m3ComposeHeaderShowsQuickActions(widthDp)

internal fun m3ComposeHeaderShowsClock(widthDp: Float): Boolean =
    m3ComposeHeaderShowsQuickActions(widthDp)

internal fun m3ComposeHeaderShowsSendText(widthDp: Float): Boolean =
    widthDp.isFinite() && widthDp >= M3_COMPOSE_SEND_TEXT_MIN_WIDTH_DP

internal fun m3ComposeHeaderPaddingDp(widthDp: Float): Float =
    if (widthDp.isFinite() && widthDp < 360f) 16f else 24f

internal fun m3ComposeFieldLabelWidthDp(): Float = M3_COMPOSE_FIELD_LABEL_WIDTH_DP.toFloat()

// The web header disables Send until the To field holds at least one recipient token.
internal fun m3ComposeHasRecipients(to: String): Boolean =
    parseRecipientList(to).parts.any { it.isNotBlank() }

// A compose field row: 16dp side padding, a 64dp secondary label at 12sp/16sp, 8dp gap and a
// 48dp minimum height. A focused row draws the web's 2dp primary inset underline above the
// 1dp outline-variant divider that separates every row.
@Composable
internal fun M3ComposeFieldRow(
    label: String,
    modifier: Modifier = Modifier,
    focused: Boolean = false,
    labelModifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = M3_COMPOSE_FIELD_HEIGHT_DP.dp)
                .drawBehind {
                    if (focused) {
                        val thickness = 2.dp.toPx()
                        drawRect(primary, Offset(0f, size.height - thickness), Size(size.width, thickness))
                    }
                }
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                labelModifier.width(M3_COMPOSE_FIELD_LABEL_WIDTH_DP.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            content()
            trailing?.invoke()
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

// 48dp hit target around the web's 40dp circular toolbar button. Unchecked icons use
// on-surface-variant, checked/selected icons use primary; disabled icons dim to 38%.
@Composable
internal fun M3ComposeToolButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean? = null,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val disabledColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val colors = IconButtonDefaults.iconButtonColors(
        contentColor = if (selected == true) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        disabledContentColor = disabledColor
    )
    val modifier = modifier.semantics { contentDescription = label }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
        if (selected != null) {
            IconToggleButton(
                checked = selected,
                onCheckedChange = { if (enabled) onClick() },
                enabled = enabled,
                modifier = modifier
            ) { content() }
        } else {
            IconButton(onClick = onClick, enabled = enabled, modifier = modifier, colors = colors) { content() }
        }
    }
}
