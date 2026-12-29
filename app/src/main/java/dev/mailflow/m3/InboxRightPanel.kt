package dev.mailflow.m3

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp

internal fun inboxListSidebarApplicable(layout: String, desktop: Boolean, sidebarApplicable: Boolean): Boolean =
    desktop && layout == "list" && sidebarApplicable

// Web MailApp renders the generic right sidebar for every row layout, including the list-first
// preset where the reading pane is replaced in place. MailPanes handles split layouts; this host
// adds the same pinned/collapsed/overlay sidebar around a single-pane list on desktop only.
@Composable
internal fun InboxSinglePaneSidebarHost(
    layout: String, desktop: Boolean, content: @Composable () -> Unit
) {
    val sidebar = LocalRightSidebar.current
    val applicable = inboxListSidebarApplicable(layout, desktop, sidebar?.applicable() == true)
    DisposableEffect(sidebar, applicable) {
        if (sidebar != null && !applicable) {
            sidebar.layoutApplicable = false
            sidebar.visible = false
        }
        onDispose {
            if (sidebar != null) {
                sidebar.layoutApplicable = false
                sidebar.visible = false
            }
        }
    }
    if (!applicable || sidebar == null) {
        content()
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val extent = maxWidth.value
        val density = LocalDensity.current.density
        val panelFits = rightSidebarFits(extent, sidebar.width)
        val panelCollapsed = if (panelFits) sidebar.hidden else !sidebar.overlayOpen
        val panelMaxWidth = rightSidebarResizeMax(extent, 0f)
        SideEffect {
            sidebar.layoutApplicable = true
            sidebar.fits = panelFits
            sidebar.visible = !panelCollapsed
        }
        LaunchedEffect(panelFits) {
            if (panelFits) sidebar.overlayOpen = false
        }
        BackHandler(enabled = !panelFits && sidebar.overlayOpen) {
            sidebar.overlayOpen = false
        }
        if (panelFits && !panelCollapsed) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
                InboxRightPanelResizeHandle(sidebar, density, panelMaxWidth)
                Box(Modifier.width(sidebar.width.dp).fillMaxHeight()) {
                    sidebar.content { sidebar.collapse() }
                }
            }
        } else if (!panelCollapsed) {
            Box(Modifier.fillMaxSize()) { content() }
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.32f))
                .clickable { sidebar.overlayOpen = false })
            Surface(
                Modifier.align(Alignment.CenterEnd).width(minOf(sidebar.width, extent).dp).fillMaxHeight(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 8.dp
            ) {
                sidebar.content { sidebar.collapse() }
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
                Box(
                    Modifier.width(18.dp).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .clickable { sidebar.toggle() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Outlined.ChevronLeft,
                        tr("오른쪽 사이드바 표시"),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun InboxRightPanelResizeHandle(sidebar: MailRightSidebar, density: Float, dragMax: Float) {
    val label = tr("오른쪽 패널 너비 조절")
    val reset = tr("기본값 복원")
    val minimum = 200f
    val maximum = dragMax.coerceIn(200f, 600f)
    val latestWidth by rememberUpdatedState(sidebar.width)
    val resize = rememberDraggableState { delta ->
        sidebar.resizeWidth(latestWidth - delta / density, minimum, maximum)
    }
    Box(
        Modifier.width(12.dp).fillMaxHeight()
            .draggable(resize, Orientation.Horizontal, onDragStopped = { sidebar.commitWidth() })
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(sidebar.width.coerceIn(minimum, maximum), minimum..maximum)
                setProgress {
                    sidebar.resizeWidth(it, minimum, maximum)
                    sidebar.commitWidth()
                    true
                }
                customActions = listOf(CustomAccessibilityAction(reset) {
                    sidebar.resizeWidth(296f, minimum, maximum)
                    sidebar.commitWidth()
                    true
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.width(4.dp).height(48.dp).background(MaterialTheme.colorScheme.outline, CircleShape))
    }
}
