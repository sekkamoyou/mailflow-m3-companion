package dev.mailflow.m3

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.Base64

private data class GifPreview(val drawable: Drawable, val width: Int, val height: Int)

// Decode only the visible preview. Remote image URLs and content from other apps are
// never dereferenced here. Their presence in a message does not imply user consent.
@Composable
private fun EditorImage(mark: Mark, width: Int? = mark.imageWidth) {
    if (!mark.value.startsWith("data:", true)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.HideImage, null)
            Spacer(Modifier.width(10.dp))
            Text(mark.imageAlt.ifBlank { tr("원격 이미지는 편집 중에 불러오지 않습니다.") },
                style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    val animatedGif = Build.VERSION.SDK_INT >= 28 && mark.value.startsWith("data:image/gif", true)
    if (animatedGif) {
        var visible by remember { mutableStateOf(false) }
        val preview by produceState<GifPreview?>(null, mark.value, visible) {
            value = null
            if (!visible) return@produceState
            value = withContext(Dispatchers.Default) {
                runCatching {
                    require(mark.value.length <= 16 * 1024 * 1024)
                    val bytes = Base64.getDecoder().decode(mark.value.substringAfter(','))
                    require(bytes.isNotEmpty())
                    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                    val drawable = ImageDecoder.decodeDrawable(source)
                    (drawable as? AnimatedImageDrawable)?.start()
                    GifPreview(drawable, drawable.intrinsicWidth.coerceAtLeast(1), drawable.intrinsicHeight.coerceAtLeast(1))
                }.getOrNull()
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 76.dp, max = 300.dp)
            .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }, contentAlignment = Alignment.Center) {
            val image = preview
            if (image != null) {
                val displayWidth = (width ?: image.width).coerceIn(1, 4096).toFloat()
                val displayHeight = (displayWidth * image.height / image.width).coerceIn(1f, 300f)
                AndroidView(
                    factory = { context -> ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    } },
                    update = { view ->
                        if (view.drawable !== image.drawable) view.setImageDrawable(image.drawable)
                    },
                    modifier = Modifier.width(displayWidth.dp).height(displayHeight.dp)
                )
            } else Text(tr("본문 이미지"), style = MaterialTheme.typography.labelMedium)
        }
        return
    }
    var visible by remember { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(null, mark.value, visible) {
        value = null
        if (!visible) return@produceState
        value = withContext(Dispatchers.Default) {
            runCatching {
                require(mark.value.length <= 16 * 1024 * 1024)
                val bytes = Base64.getDecoder().decode(mark.value.substringAfter(','))
                val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
                require(info.outWidth in 1..32768 && info.outHeight in 1..32768)
                info.inJustDecodeBounds = false
                info.inSampleSize = 1
                while (maxOf(info.outWidth, info.outHeight) / info.inSampleSize > 1024) info.inSampleSize *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            }.getOrNull()
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 76.dp, max = 300.dp)
        .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }, contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(image.asImageBitmap(), mark.imageAlt.ifBlank { tr("본문 이미지") },
                Modifier.width((width ?: image.width).coerceIn(1, 4096).dp).heightIn(max = 300.dp))
        } else Text(tr("본문 이미지"), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun TablePreview(table: ComposerTable) {
    if (table.columns == 0) return
    val colors = MaterialTheme.colorScheme
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        table.cells.take(5).forEachIndexed { index, row ->
            Row {
                row.take(8).forEach { cell ->
                    Surface(Modifier.width(130.dp).height(48.dp).border(.5.dp, colors.outlineVariant),
                        color = if (index == 0) colors.surfaceContainerHighest else colors.surface) {
                        Box(Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                            Text(cell, style = if (index == 0) MaterialTheme.typography.labelLarge
                                else MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InlineObject(mark: Mark, index: Int, enabled: Boolean, change: (Mark?) -> Unit) {
    val isTable = mark.kind == Format.TABLE
    val title = if (isTable) tr("표") else tr("본문 이미지")
    val table = remember(mark.value) { if (isTable) ComposerTable.parse(mark.value) else null }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    OutlinedCard(onClick = { editing = true }, enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (table != null) TablePreview(table) else EditorImage(mark)
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$title $index", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            val hint = if (table != null) "${table.cells.size} × ${table.columns}" else mark.imageWidth?.let { "${it}px" }
            if (hint != null) Text(hint, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            BarIcon(Icons.Outlined.Edit, tr("{1} {2} 편집", title, index), enabled) { editing = true }
            BarIcon(Icons.Outlined.DeleteOutline, tr("{1} {2} 삭제", title, index), enabled) { deleting = true }
        }
    }
    if (editing && table != null) {
        TableEditor(table, { editing = false }) {
            if (enabled) change(mark.copy(value = it))
            editing = false
        }
    } else if (editing) {
        ImageEditor(mark, { editing = false }) {
            if (enabled) change(it)
            editing = false
        }
    }
    if (deleting) {
        AlertDialog(onDismissRequest = { deleting = false },
            title = { Text(if (isTable) tr("표를 삭제할까요?") else tr("이미지를 삭제할까요?")) },
            confirmButton = { TextButton({
                deleting = false
                if (enabled) change(null)
            }) { Text(tr("삭제"), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = false }) { Text(tr("취소")) } })
    }
}

@Composable
private fun ImageEditor(mark: Mark, close: () -> Unit, save: (Mark) -> Unit) {
    var width by remember { mutableStateOf(mark.imageWidth?.toString().orEmpty()) }
    var alt by remember { mutableStateOf(mark.imageAlt) }
    val size = width.toIntOrNull()
    val valid = width.isEmpty() || (size ?: 0) in 1..4096
    AlertDialog(onDismissRequest = close, title = { Text(tr("본문 이미지 편집")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EditorImage(mark, size)
                OutlinedTextField(width, { width = it.filter(Char::isDigit).take(4) }, isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(tr("이미지 너비 (px)")) }, placeholder = { Text(tr("원본 크기")) }, singleLine = true)
                val slider = remember { SliderState((size ?: 320).toFloat().coerceIn(40f, 1600f), 0, 40f..1600f) }
                LaunchedEffect(size) { slider.value = (size ?: 320).toFloat().coerceIn(40f, 1600f) }
                Slider(state = slider, onValueChange = { width = it.toInt().toString() })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (choice in listOf(160, 320, 640, null)) {
                        FilterChip(size == choice, { width = choice?.toString().orEmpty() },
                            { Text(if (choice == null) tr("원본") else "${choice}px") })
                    }
                }
                OutlinedTextField(alt, { alt = it.take(1024) }, label = { Text(tr("대체 텍스트")) }, maxLines = 3)
            }
        },
        confirmButton = { TextButton({ save(mark.copy(imageWidth = size, imageAlt = alt)) }, enabled = valid) { Text(tr("적용")) } },
        dismissButton = { TextButton(close) { Text(tr("취소")) } })
}

@Composable
internal fun TableEditor(table: ComposerTable, dismiss: () -> Unit, apply: (String) -> Unit) {
    var rows by remember { mutableIntStateOf(table.cells.size.coerceAtLeast(1)) }
    var cols by remember { mutableIntStateOf(table.columns.coerceAtLeast(1)) }
    val changes = remember { mutableStateMapOf<Pair<Int, Int>, String>() }
    val formats = remember { mutableStateMapOf<Pair<Int, Int>, Set<Format>>().apply { putAll(table.formats) } }
    var activeCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val context = LocalContext.current
    var pasteError by remember { mutableStateOf("") }
    var replacing by remember { mutableStateOf(false) }
    var confirmShrink by remember { mutableStateOf(false) }
    var pendingFocus by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val focusers = remember { mutableMapOf<Pair<Int, Int>, FocusRequester>() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun commit() {
        val source = if (replacing) ComposerTable.blank(2, 2) else table
        apply(source.render(rows, cols, changes, formats))
    }
    fun toggleCellFormat(kind: Format) {
        val cell = activeCell ?: return
        if (cell.first !in 0 until rows || cell.second !in 0 until cols) return
        val current = formats[cell].orEmpty()
        formats[cell] = if (kind in current) current - kind else current + kind
    }
    fun pasteClipboard() {
        val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val html = item?.htmlText
        val raw = runCatching { item?.coerceToText(context)?.toString() }.getOrNull().orEmpty()
        val pasted = ComposerTable.clipboardGrid(html, raw)
        pasteError = if (pasted == null) tr("최대 100행 20열의 표 또는 10행 10열의 셀을 복사한 뒤 다시 시도하세요.") else ""
        if (pasted != null) {
            changes.clear()
            formats.clear()
            activeCell = null
            replacing = true
            rows = pasted.size
            cols = pasted.maxOf { it.size }.coerceAtLeast(1)
            pasted.forEachIndexed { r, row -> row.forEachIndexed { c, cell -> changes[r to c] = cell } }
        }
    }
    LaunchedEffect(pendingFocus, rows, cols) {
        val target = pendingFocus ?: return@LaunchedEffect
        if (target.first !in 0 until rows || target.second !in 0 until cols) {
            pendingFocus = null
            return@LaunchedEffect
        }
        listState.scrollToItem(target.first)
        withFrameNanos { }
        pendingFocus = null
        focusers[target]?.requestFocus()
    }
    @Composable fun size(label: String, value: Int, limit: Int, setSize: (Int) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            BarIcon(Icons.Outlined.Remove, tr("{1} 줄이기", label), value > 1) { setSize(value - 1) }
            Text("$value")
            BarIcon(Icons.Outlined.Add, tr("{1} 늘리기", label), value < limit) { setSize(value + 1) }
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.imePadding().padding(12.dp).widthIn(max = 660.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (table.markup == null) tr("표 삽입") else tr("표 편집"), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    if (table.canResize) BarIcon(Icons.Outlined.ContentPaste, tr("스프레드시트에서 붙여넣기")) { pasteClipboard() }
                }
                if (pasteError.isNotBlank()) Text(pasteError, color = MaterialTheme.colorScheme.error)
                if (!table.canEdit) Text(tr("크거나 중첩된 표, 이미지가 포함된 표는 HTML 편집에서 수정하세요."),
                    style = MaterialTheme.typography.bodyMedium)
                if (table.markup == null && table.canResize) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((r, c) in COMPOSE_TABLE_PRESETS) {
                            FilterChip(rows == r && cols == c, {
                                apply(ComposerTable.blank(r, c).render(r, c, emptyMap()))
                            }, { Text("${r}×${c}") })
                        }
                    }
                }
                if (table.canResize) FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    size(tr("행"), rows, ComposerTable.MAX_ROWS) {
                        rows = it
                        if (pendingFocus?.first == rows) pendingFocus = null
                        if ((activeCell?.first ?: -1) >= rows) activeCell = null
                    }
                    size(tr("열"), cols, ComposerTable.MAX_COLUMNS) {
                        cols = it
                        if ((activeCell?.second ?: -1) >= cols) activeCell = null
                    }
                }
                if (table.canEdit) Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(tr("셀 서식"), Modifier.padding(end = 4.dp), style = MaterialTheme.typography.labelLarge)
                    val cell = activeCell
                    for ((kind, icon, label) in listOf(
                        Triple(Format.BOLD, Icons.Outlined.FormatBold, tr("굵게")),
                        Triple(Format.ITALIC, Icons.Outlined.FormatItalic, tr("기울임")),
                        Triple(Format.UNDERLINE, Icons.Outlined.FormatUnderlined, tr("밑줄"))
                    )) {
                        val selected = cell != null && kind in formats[cell].orEmpty()
                        IconToggleButton(selected, { toggleCellFormat(kind) }, enabled = cell != null) {
                            Icon(icon, label)
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                    state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(rows) { r ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val width = if (table.canResize) cols else table.cells.getOrNull(r)?.size ?: table.columns
                            repeat(width) { c ->
                                val key = r to c
                                val requester = remember(key) { focusers.getOrPut(key) { FocusRequester() } }
                                val old = if (replacing) "" else table.cells.getOrNull(r)?.getOrNull(c).orEmpty()
                                OutlinedTextField(changes[key] ?: old, { changes[key] = it }, Modifier.width(135.dp)
                                    .focusRequester(requester)
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            pendingFocus = null
                                            activeCell = key
                                        }
                                    }
                                    .onPreviewKeyEvent { event ->
                                        if (event.type != KeyEventType.KeyDown || event.key != Key.Tab) return@onPreviewKeyEvent false
                                        val shift = event.isShiftPressed
                                        if (shift) {
                                            val target = when {
                                                c > 0 -> r to (c - 1)
                                                r > 0 -> (r - 1) to (width - 1)
                                                else -> null
                                            }
                                            if (target != null) { pendingFocus = target; true } else true
                                        } else if (r == rows - 1 && c == width - 1) {
                                            if (table.canResize && rows < ComposerTable.MAX_ROWS) {
                                                val nextRow = rows
                                                rows = nextRow + 1
                                                pendingFocus = nextRow to 0
                                                scope.launch { listState.scrollToItem(nextRow) }
                                            } else pendingFocus = 0 to 0
                                            true
                                        } else {
                                            val target = if (c + 1 < width) r to (c + 1) else (r + 1) to 0
                                            pendingFocus = target
                                            true
                                        }
                                    },
                                    maxLines = 4, enabled = table.canEdit, label = { Text(tr("{1}행 {2}열", r + 1, c + 1)) })
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(dismiss) { Text(tr("취소")) }
                    if (table.canEdit) TextButton({
                        if (table.markup != null && (replacing || rows < table.cells.size || cols < table.columns)) confirmShrink = true
                        else commit()
                    }) { Text(if (table.markup == null) tr("삽입") else tr("적용")) }
                }
            }
        }
    }
    if (confirmShrink) AlertDialog(onDismissRequest = { confirmShrink = false },
        title = { Text(tr("기존 표의 내용을 변경할까요?")) },
        text = { Text(if (replacing) tr("기존 표가 붙여넣은 내용으로 바뀝니다.") else tr("줄어든 행이나 열의 셀이 삭제됩니다.")) },
        confirmButton = { TextButton({ confirmShrink = false; commit() }) { Text(tr("적용")) } },
        dismissButton = { TextButton({ confirmShrink = false }) { Text(tr("취소")) } })
}
