package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenInFull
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
import androidx.compose.ui.unit.dp

internal val LocalComposeWindowResizeClearance = compositionLocalOf { false }
internal val LocalComposeTitleDrag = compositionLocalOf<Modifier> { Modifier }

// Keep the editor at a single composition location through folding, resizing and maximizing.
// Replacing its subtree would discard field selections and release a scheduled editing hold.
@Composable
internal fun ComposeWindowHost(
    windowed: Boolean,
    onWindowedChange: (Boolean) -> Unit,
    onModalChange: (Boolean) -> Unit = {},
    content: @Composable (windowed: Boolean, canWindow: Boolean, onToggleWindow: (() -> Unit)?) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val desktop = composeWindowSupported(maxWidth.value, maxHeight.value)
        val floating = desktop && windowed
        SideEffect { onModalChange(!floating) }
        // The floating surface alone receives input. Only maximize needs a scrim.
        if (desktop && !windowed) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
                .clickable(onClickLabel = tr("이전 크기로 복원")) { onWindowedChange(true) })
        }
        BoxWithConstraints(Modifier.fillMaxSize().then(if (desktop) Modifier.safeDrawingPadding() else Modifier)) {
            val availW = maxWidth.value
            val availH = maxHeight.value
            val context = LocalContext.current
            val store = remember(context) { ComposeWindowStore(context) }
            val saved = remember(store) { store.load() }
            // Keep the default anchored to the lower right until the user moves or resizes it.
            var moved by remember { mutableStateOf<ComposeWindowRect?>(null) }
            val shown = when {
                !desktop -> ComposeWindowRect(0f, 0f, availW, availH)
                !floating -> maximizedComposeWindow(availW, availH)
                else -> moved?.let { clampComposeWindow(it, availW, availH) }
                    ?: defaultComposeWindow(availW, availH, saved)
            }
            val density = LocalDensity.current.density
            val latest by rememberUpdatedState(shown)
            val step = COMPOSE_WINDOW_STEP
            fun move(dx: Float, dy: Float) {
                moved = moveComposeWindow(latest, dx, dy, availW, availH)
            }
            fun resize(dw: Float, dh: Float) {
                val next = resizeComposeWindow(latest, dw, dh, availW, availH)
                moved = next
                store.save(next.width, next.height)
            }
            val drag = if (!floating) Modifier else Modifier
                .pointerInput(availW, availH, density) {
                    var rect = latest
                    detectDragGestures(onDragStart = { rect = latest }) { change, delta ->
                        change.consume()
                        rect = moveComposeWindow(rect, delta.x / density, delta.y / density, availW, availH)
                        moved = rect
                    }
                }.semantics {
                    contentDescription = tr("작성창 제목 표시줄 이동")
                    customActions = listOf(
                        CustomAccessibilityAction(tr("왼쪽으로 이동")) { move(-step, 0f); true },
                        CustomAccessibilityAction(tr("오른쪽으로 이동")) { move(step, 0f); true },
                        CustomAccessibilityAction(tr("위로 이동")) { move(0f, -step); true },
                        CustomAccessibilityAction(tr("아래로 이동")) { move(0f, step); true }
                    )
                }
            Surface(
                Modifier.absoluteOffset(shown.x.dp, shown.y.dp).size(shown.width.dp, shown.height.dp),
                shape = if (desktop) MaterialTheme.shapes.medium else RectangleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = if (desktop) 12.dp else 0.dp
            ) {
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(
                        LocalComposeWindowResizeClearance provides floating,
                        LocalComposeTitleDrag provides drag
                    ) {
                        content(desktop, desktop, if (desktop) ({ onWindowedChange(!windowed) }) else null)
                    }
                    if (floating) {
                        Box(
                            Modifier.align(Alignment.BottomEnd).size(48.dp)
                                .pointerInput(availW, availH, density) {
                                    var rect = latest
                                    detectDragGestures(
                                        onDragStart = { rect = latest },
                                        onDragEnd = { store.save(rect.width, rect.height) }
                                    ) { change, delta ->
                                        change.consume()
                                        rect = resizeComposeWindow(rect, delta.x / density, delta.y / density, availW, availH)
                                        moved = rect
                                    }
                                }
                                .semantics {
                                    contentDescription = tr("작성창 크기 조절")
                                    customActions = listOf(
                                        CustomAccessibilityAction(tr("너비 늘리기")) { resize(step, 0f); true },
                                        CustomAccessibilityAction(tr("너비 줄이기")) { resize(-step, 0f); true },
                                        CustomAccessibilityAction(tr("높이 늘리기")) { resize(0f, step); true },
                                        CustomAccessibilityAction(tr("높이 줄이기")) { resize(0f, -step); true }
                                    )
                                }.padding(6.dp),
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
