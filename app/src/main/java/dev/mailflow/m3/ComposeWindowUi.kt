package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// True only while the compose surface is a non-maximized floating window, so the bottom
// composer toolbar can reserve trailing space for the resize handle's 48dp hit target.
internal val LocalComposeWindowResizeClearance = staticCompositionLocalOf { false }

/**
 * Hosts the single active composer. On phones and short displays it renders the existing
 * full-screen ComposerScreen untouched; on expanded displays it offers an opt-in modal
 * Material 3 window with drag/move, resize, persisted size and maximize/restore.
 */
@Composable
internal fun ComposeWindowHost(
    windowed: Boolean,
    onWindowedChange: (Boolean) -> Unit,
    content: @Composable (windowed: Boolean, canWindow: Boolean, onToggleWindow: (() -> Unit)?) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val canWindow = composeWindowSupported(maxWidth.value, maxHeight.value)
        // Rotating or shrinking a display below the expanded layout returns to full-screen compose
        // and forgets the window flag, so reopening on an expanded display does not jump back.
        LaunchedEffect(windowed, canWindow) {
            if (windowed && !canWindow) onWindowedChange(false)
        }
        if (!windowed || !canWindow) {
            content(false, canWindow, if (canWindow) ({ onWindowedChange(true) }) else null)
        } else {
            val context = LocalContext.current
            val store = remember { ComposeWindowStore(context) }
            val saved = remember { store.load() }
            Box(Modifier.fillMaxSize()) {
                // Modal scrim: blocks all input to anything behind the compose surface and never
                // dismisses or sends when tapped.
                Surface(
                    Modifier.fillMaxSize().clickable { },
                    color = Color.Black.copy(alpha = 0.32f)
                ) {}
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val availW = maxWidth.value
                    val availH = maxHeight.value
                    var desired by remember { mutableStateOf(defaultComposeWindow(availW, availH, saved)) }
                    var maximized by remember { mutableStateOf(false) }
                    val density = LocalDensity.current.density
                    val shown = if (maximized) ComposeWindowRect(0f, 0f, availW, availH)
                    else clampComposeWindow(desired, availW, availH)
                    val latest = rememberUpdatedState(shown)
                    val step = COMPOSE_WINDOW_STEP

                    fun nudge(dx: Float, dy: Float) {
                        if (maximized) return
                        desired = moveComposeWindow(clampComposeWindow(desired, availW, availH), dx, dy, availW, availH)
                    }
                    fun resizeStep(dw: Float, dh: Float) {
                        if (maximized) return
                        val next = resizeComposeWindow(clampComposeWindow(desired, availW, availH), dw, dh, availW, availH)
                        desired = next
                        store.save(next.width, next.height)
                    }

                    Surface(
                        Modifier.offset(shown.x.dp, shown.y.dp).size(shown.width.dp, shown.height.dp),
                        shape = if (maximized) RectangleShape else MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 3.dp,
                        shadowElevation = 12.dp
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            Row(
                                Modifier.fillMaxWidth().height(48.dp)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    Modifier.weight(1f).fillMaxHeight()
                                        .pointerInput(availW, availH, maximized, density) {
                                            if (!maximized) {
                                                var rect = latest.value
                                                detectDragGestures(
                                                    onDragStart = { rect = latest.value }
                                                ) { change, delta ->
                                                    change.consume()
                                                    val next = moveComposeWindow(
                                                        rect, delta.x / density, delta.y / density, availW, availH
                                                    )
                                                    rect = next
                                                    desired = next
                                                }
                                            }
                                        }
                                        .semantics {
                                            contentDescription = tr("작성창 제목 표시줄 이동")
                                            customActions = if (maximized) emptyList<CustomAccessibilityAction>() else listOf(
                                                CustomAccessibilityAction(tr("왼쪽으로 이동")) { nudge(-step, 0f); true },
                                                CustomAccessibilityAction(tr("오른쪽으로 이동")) { nudge(step, 0f); true },
                                                CustomAccessibilityAction(tr("위로 이동")) { nudge(0f, -step); true },
                                                CustomAccessibilityAction(tr("아래로 이동")) { nudge(0f, step); true }
                                            )
                                        }
                                        .padding(start = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.DragIndicator, null, Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(tr("메일 작성"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleSmall)
                                }
                                IconButton({ maximized = !maximized }, Modifier.size(48.dp)) {
                                    Icon(
                                        if (maximized) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                                        if (maximized) tr("이전 크기로 복원") else tr("최대화")
                                    )
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                CompositionLocalProvider(LocalComposeWindowResizeClearance provides !maximized) {
                                    content(true, true, { onWindowedChange(false) })
                                }
                                if (!maximized) {
                                    Box(
                                        Modifier.align(Alignment.BottomEnd).size(48.dp)
                                            .pointerInput(availW, availH, maximized, density) {
                                                if (!maximized) {
                                                    var rect = latest.value
                                                    detectDragGestures(
                                                        onDragStart = { rect = latest.value },
                                                        onDragEnd = { store.save(rect.width, rect.height) }
                                                    ) { change, delta ->
                                                        change.consume()
                                                        val next = resizeComposeWindow(
                                                            rect, delta.x / density, delta.y / density, availW, availH
                                                        )
                                                        rect = next
                                                        desired = next
                                                    }
                                                }
                                            }
                                            .semantics {
                                                contentDescription = tr("작성창 크기 조절")
                                                customActions = listOf(
                                                    CustomAccessibilityAction(tr("너비 늘리기")) { resizeStep(step, 0f); true },
                                                    CustomAccessibilityAction(tr("너비 줄이기")) { resizeStep(-step, 0f); true },
                                                    CustomAccessibilityAction(tr("높이 늘리기")) { resizeStep(0f, step); true },
                                                    CustomAccessibilityAction(tr("높이 줄이기")) { resizeStep(0f, -step); true }
                                                )
                                            }
                                            .padding(6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Outlined.OpenInFull, null, Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
