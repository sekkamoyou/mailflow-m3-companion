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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal val layouts get() = linkedMapOf(
    "focused" to tr("본문 중심"), "compact" to tr("좁게"), "comfortable" to tr("기본"),
    "wide" to tr("넓게"), "list" to tr("목록 우선"), "vertical" to tr("위아래 분할")
)

internal fun mailLayout(key: String): String = when (key) {
    "spacious" -> "wide"
    in layouts -> key
    else -> "comfortable"
}

internal enum class Split { NONE, SIDE, STACKED }

internal const val MAIL_LIST_MIN_WIDTH = 180f
internal const val MAIL_LIST_MAX_WIDTH = 700f
internal const val MAIL_LIST_RESERVE = 321f
internal const val MAIL_LIST_RESERVE_COLLAPSED_SIDEBAR = 369f
internal const val MAIL_LIST_RESERVE_PINNED_SIDEBAR = 322f

internal fun mailListIdealWidth(layout: String, extent: Float): Float = when (layout) {
    "focused" -> 210f
    "compact" -> 300f
    "wide" -> 560f
    "vertical" -> extent * .42f
    else -> 360f
}

internal fun mailListWidthRange(
    extent: Float, stacked: Boolean, panelApplicable: Boolean, panelHidden: Boolean, panelWidth: Float
): ClosedFloatingPointRange<Float> {
    if (stacked) {
        // The keyboard may leave less room than the combined pane minima. Keep
        // both panes mounted and shrink their minima together until it closes.
        val min = minOf(260f, extent.coerceAtLeast(0f) * (260f / (260f + 332f)))
        return min..(extent - 332f).coerceAtLeast(min)
    }
    val reserve = if (panelApplicable) {
        if (panelHidden) MAIL_LIST_RESERVE_COLLAPSED_SIDEBAR else MAIL_LIST_RESERVE_PINNED_SIDEBAR + panelWidth
    } else MAIL_LIST_RESERVE
    val max = minOf(MAIL_LIST_MAX_WIDTH, (extent - reserve).coerceAtLeast(MAIL_LIST_MIN_WIDTH))
    return MAIL_LIST_MIN_WIDTH..max
}

internal fun rightSidebarResizeMax(extent: Float, listWidth: Float): Float =
    minOf(600f, (extent - listWidth - 322f).coerceAtLeast(200f))

internal fun mailSplit(layout: String, width: Float, height: Float): Split = when {
    layout == "list" -> Split.NONE
    layout == "vertical" -> if (height >= 640f && width >= 360f) Split.STACKED else Split.NONE
    width >= 840f -> Split.SIDE
    else -> Split.NONE
}

@Stable
internal class MailRightSidebar(
    private val mail: Mailbox,
    val content: @Composable (onCollapse: () -> Unit) -> Unit
) {
    var width by mutableFloatStateOf(
        clampRightSidebarWidth(mail.prefs.optDouble("rightSidebarWidth", Double.NaN).toFloat())
    )
    var hidden by mutableStateOf(mail.prefs.optBoolean("rightSidebarHidden", false))
    var overlayOpen by mutableStateOf(false)
    var fits by mutableStateOf(true)
    var visible by mutableStateOf(false)
    var layoutApplicable by mutableStateOf(false)
    private var persistedWidth = width

    fun applicable(): Boolean = gtdPanelApplicable(mail)

    fun toggle() {
        if (!applicable() || !layoutApplicable) return
        if (fits) {
            hidden = !hidden
            mail.savePrefs(json("rightSidebarHidden" to hidden))
        } else overlayOpen = !overlayOpen
    }

    fun collapse() {
        if (fits) {
            if (!hidden) {
                hidden = true
                mail.savePrefs(json("rightSidebarHidden" to true))
            }
        } else overlayOpen = false
    }

    fun resizeWidth(value: Float, min: Float = 200f, max: Float = 600f) {
        if (!value.isFinite()) return
        width = value.coerceIn(min, max.coerceAtLeast(min))
    }

    fun commitWidth() {
        val rounded = kotlin.math.round(width)
        width = rounded
        if (rounded != persistedWidth) {
            persistedWidth = rounded
            mail.savePrefs(json("rightSidebarWidth" to rounded.toInt()))
        }
    }
}

internal val LocalRightSidebar = staticCompositionLocalOf<MailRightSidebar?> { null }

/** The visible handle sits over the seam. It is the only part of the gutter that consumes touches. */
@Composable
internal fun MailPanes(layout: String, split: Split, inbox: @Composable () -> Unit, reader: @Composable () -> Unit, fold: PaneBoundary? = null) {
    val context = LocalContext.current
    val store = remember { context.getSharedPreferences("mail-panes", 0) }
    val density = LocalDensity.current.density
    val stacked = split == Split.STACKED
    val sidebar = LocalRightSidebar.current
    DisposableEffect(sidebar) {
        onDispose {
            if (sidebar != null) {
                sidebar.layoutApplicable = false
                sidebar.visible = false
            }
        }
    }
    val panelRowApplicable = !stacked && split == Split.SIDE && sidebar?.applicable() == true
    BackHandler(enabled = panelRowApplicable && sidebar?.overlayOpen == true && sidebar?.fits == false) {
        if (sidebar != null) sidebar.overlayOpen = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val extent = if (stacked) maxHeight.value else maxWidth.value
        val panelApplicable = panelRowApplicable
        val range = mailListWidthRange(
            extent, stacked, panelApplicable, sidebar?.hidden == true, sidebar?.width ?: 0f
        )
        val min = range.start
        val max = range.endInclusive
        val ideal = mailListIdealWidth(layout, extent)
        val storedLayout = store.getString("layout", null)
        var custom by remember(layout) {
            mutableFloatStateOf(
                if (storedLayout == null || storedLayout == layout) store.getFloat("width", 0f) else 0f
            )
        }
        LaunchedEffect(layout) {
            if (store.getString("layout", null) != layout) {
                store.edit {
                    putString("layout", layout)
                    remove("width")
                }
                custom = 0f
            }
        }
        val size = fold?.before ?: (custom.takeIf { it > 0 } ?: ideal).coerceIn(min, max)
        fun save(value: Float) {
            custom = value.coerceIn(min, max)
            store.edit {
                putString("layout", layout)
                putFloat("width", custom)
            }
        }
        val gutter = fold?.gap?.dp ?: 2.dp
        // Web MailApp measures available as content width minus the list pane width; the
        // divider between the panes stays inside the available area.
        val available = extent - size
        val panelFits = sidebar != null && rightSidebarFits(available, sidebar.width)
        val panelCollapsed = if (sidebar != null) (if (panelFits) sidebar.hidden else !sidebar.overlayOpen) else true
        val panelMaxWidth = rightSidebarResizeMax(extent, size)
        SideEffect {
            if (sidebar != null) {
                sidebar.layoutApplicable = !stacked && split == Split.SIDE
                if (panelApplicable) {
                    sidebar.fits = panelFits
                    sidebar.visible = !panelCollapsed
                } else {
                    sidebar.visible = false
                }
            }
        }
        LaunchedEffect(panelApplicable, panelFits) {
            if (sidebar != null && (!panelApplicable || panelFits)) sidebar.overlayOpen = false
        }
        if (stacked) {
            Column {
                Box(Modifier.fillMaxWidth().height(size.dp)) { inbox() }
                Spacer(Modifier.height(gutter))
                Box(Modifier.fillMaxWidth().weight(1f)) { reader() }
            }
        } else if (panelApplicable && sidebar != null) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(size.dp).fillMaxHeight()) { inbox() }
                Spacer(Modifier.width(gutter).fillMaxHeight().background(androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant))
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (panelFits && !panelCollapsed) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxHeight()) { reader() }
                            RightPanelResizeHandle(sidebar, density, panelMaxWidth)
                            Box(Modifier.width(sidebar.width.dp).fillMaxHeight()) {
                                sidebar.content { sidebar.collapse() }
                            }
                        }
                    } else if (!panelCollapsed) {
                        Box(Modifier.fillMaxSize()) { reader() }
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
                            Box(Modifier.weight(1f).fillMaxHeight()) { reader() }
                            Box(
                                Modifier.width(18.dp).fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .clickable { sidebar.toggle() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.ChevronLeft, tr("오른쪽 사이드바 표시"),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(size.dp).fillMaxHeight()) { inbox() }
                Spacer(Modifier.width(gutter).fillMaxHeight().background(androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant))
                Box(Modifier.weight(1f).fillMaxHeight()) { reader() }
            }
        }
        if (fold != null) return@BoxWithConstraints
        val position = (size + gutter.value / 2 - 24).dp
        val modifier = if (stacked) Modifier.align(Alignment.TopCenter).offset(y = position)
            else Modifier.align(Alignment.CenterStart).offset(x = position)
        val resize = rememberDraggableState { delta ->
            custom = ((custom.takeIf { it > 0 } ?: ideal).coerceIn(min, max) + delta / density).coerceIn(min, max)
        }
        val label = if (stacked) tr("목록 높이 조절") else tr("목록 너비 조절")
        val reset = tr("기본값 복원")
        Box(modifier.size(48.dp)
            .draggable(resize, if (stacked) Orientation.Vertical else Orientation.Horizontal,
                onDragStopped = { if (custom > 0f) save(custom) })
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(size, min..max)
                setProgress { save(it); true }
                customActions = listOf(CustomAccessibilityAction(reset) {
                    custom = 0f
                    store.edit { remove(layout) }
                    true
                })
            }, contentAlignment = Alignment.Center) {
            val grip = if (stacked) Modifier.size(32.dp, 4.dp) else Modifier.size(4.dp, 32.dp)
            Box(grip.background(MaterialTheme.colorScheme.outline, CircleShape))
        }
    }
}

@Composable
private fun RightPanelResizeHandle(sidebar: MailRightSidebar, density: Float, dragMax: Float) {
    val label = tr("오른쪽 패널 너비 조절")
    val reset = tr("기본값 복원")
    val minimum = 200f
    val maximum = dragMax.coerceIn(200f, 600f)
    val resize = rememberDraggableState { delta ->
        sidebar.resizeWidth(sidebar.width - delta / density, minimum, maximum)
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
