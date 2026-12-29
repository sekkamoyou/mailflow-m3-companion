package dev.mailflow.m3

import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun PdfReaderView(
    source: ParcelFileDescriptor,
    password: String?,
    fileName: String,
    initialPage: Int,
    jumpPage: Int,
    jumpToken: Int,
    selectable: Boolean,
    onInfo: (PdfDocumentInfo) -> Unit,
    onPageChanged: (Int) -> Unit,
    onPasswordRequired: () -> Unit,
    onError: () -> Unit,
    onTextAvailable: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val session = remember(source, password) { PdfDocumentSession(context, source) }
    val pages = remember(session) { mutableStateMapOf<Int, AttachmentPage>() }
    val failures = remember(session) { mutableStateMapOf<Int, Boolean>() }
    DisposableEffect(session) {
        onDispose {
            pages.clear()
            failures.clear()
            session.close()
        }
    }
    var info by remember(session) { mutableStateOf<PdfDocumentInfo?>(null) }
    LaunchedEffect(session, password) {
        try {
            val loaded = withContext(Dispatchers.IO) { session.open(password) }
            info = loaded
            onInfo(loaded)
        } catch (e: CancellationException) {
            throw e
        } catch (_: PdfPasswordRequired) {
            onPasswordRequired()
        } catch (_: Exception) {
            onError()
        }
    }
    val document = info
    if (document == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var zoom by remember(session) { mutableFloatStateOf(1f) }
    var retry by remember(session) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()
    var restored by remember(document) { mutableStateOf(false) }
    var handledJump by remember(document) { mutableIntStateOf(0) }

    val currentPage by remember(document.pageCount) {
        derivedStateOf {
            listState.firstVisibleItemIndex.coerceIn(0, (document.pageCount - 1).coerceAtLeast(0))
        }
    }
    val visiblePages by remember(document.pageCount) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.map { it.index }
                .filter { it in 0 until document.pageCount }.toSet()
        }
    }
    val window = remember(document.pageCount, visiblePages, currentPage) {
        pdfPageWindow(document.pageCount, visiblePages, currentPage)
    }
    val latestWindow = rememberUpdatedState(window)
    LaunchedEffect(document) {
        val target = initialPage.coerceIn(0, document.pageCount - 1)
        if (target > 0) listState.scrollToItem(target)
        restored = true
    }
    LaunchedEffect(document, jumpToken) {
        if (jumpToken > 0 && jumpToken != handledJump) {
            handledJump = jumpToken
            listState.scrollToItem(jumpPage.coerceIn(0, document.pageCount - 1))
        }
    }
    LaunchedEffect(currentPage, restored) {
        if (restored) onPageChanged(currentPage)
    }
    LaunchedEffect(session, document, password, window, retry) {
        val keep = window.toSet()
        pages.keys.filter { it !in keep }.forEach { index ->
            pages.remove(index)
            failures.remove(index)
        }
        val missing = window.filter { it !in pages }
        if (missing.isEmpty()) return@LaunchedEffect
        coroutineScope {
            for (index in missing) {
                launch {
                    try {
                        val page = withContext(Dispatchers.IO) { session.renderPage(index, password) }
                        if (!isActive || index !in latestWindow.value) return@launch
                        pages[index] = page
                        failures.remove(index)
                        if (page.textBlocks.isNotEmpty()) onTextAvailable()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: PdfPasswordRequired) {
                        onPasswordRequired()
                    } catch (_: Exception) {
                        if (isActive) failures[index] = true
                    }
                }
            }
        }
    }

    val pinch = Modifier.pointerInput(session) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    val change = event.calculateZoom()
                    if (change.isFinite() && change > 0f && change != 1f) {
                        zoom = pdfClampZoom(zoom * change)
                    }
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().then(pinch)) {
        val viewportWidth = maxWidth.value
        val pagePadding = 16f
        val fit = pdfFitScale((viewportWidth - pagePadding * 2f).coerceAtLeast(1f), document.widestWidth.toFloat())
        val innerWidth = document.widestWidth * fit * zoom
        val contentWidth = maxOf(innerWidth + pagePadding * 2f, viewportWidth)
        Box(Modifier.fillMaxSize().horizontalScroll(hScroll)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.width(contentWidth.dp).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(start = pagePadding.dp, end = pagePadding.dp, top = 12.dp, bottom = 72.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(document.pageCount, key = { it }) { index ->
                    val size = document.size(index)
                    PdfPageItem(
                        index = index,
                        width = (size.width * fit * zoom).dp,
                        height = (size.height * fit * zoom).dp,
                        page = pages[index],
                        failed = failures[index] == true,
                        description = if (index == currentPage) fileName else tr("PDF 페이지 {1}", index + 1),
                        selectable = selectable,
                        onRetry = {
                            failures.remove(index)
                            retry++
                        }
                    )
                }
            }
        }
        Surface(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BarIcon(Icons.Outlined.Remove, tr("축소"), zoom > PDF_MIN_ZOOM + .001f) {
                    zoom = pdfClampZoom(zoomStep(zoom, false))
                }
                TextButton({ zoom = 1f }) { Text("${(zoom * 100).roundToInt()}%") }
                BarIcon(Icons.Outlined.Add, tr("확대"), zoom < PDF_MAX_ZOOM - .001f) {
                    zoom = pdfClampZoom(zoomStep(zoom, true))
                }
            }
        }
    }
}

@Composable
private fun PdfPageItem(
    index: Int,
    width: Dp,
    height: Dp,
    page: AttachmentPage?,
    failed: Boolean,
    description: String,
    selectable: Boolean,
    onRetry: () -> Unit
) {
    Surface(
        modifier = Modifier.size(width, height),
        shape = RoundedCornerShape(2.dp),
        color = Color.White,
        shadowElevation = 4.dp
    ) {
        Box(Modifier.fillMaxSize()) {
            when {
                page != null -> {
                    Image(
                        bitmap = page.bitmap.asImageBitmap(),
                        contentDescription = description,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                    if (selectable && page.textBlocks.isNotEmpty()) {
                        PdfTextLayer(page, Modifier.matchParentSize())
                    }
                }
                failed -> Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(tr("페이지를 표시할 수 없습니다."), style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center)
                    TextButton(onRetry) { Text(tr("다시 시도")) }
                }
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                }
            }
        }
    }
}

@Composable
private fun PdfTextLayer(page: AttachmentPage, modifier: Modifier) {
    val pageWidth = page.pageWidth.takeIf { it > 0f } ?: return
    val pageHeight = page.pageHeight.takeIf { it > 0f } ?: return
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        SelectionContainer {
            Box(Modifier.fillMaxSize()) {
                for (block in page.textBlocks) {
                    val placement = pdfTextPlacement(block, widthPx, heightPx, pageWidth, pageHeight) ?: continue
                    val left = with(density) { placement.left.toDp() }
                    val top = with(density) { placement.top.toDp() }
                    val textWidth = with(density) { placement.width.toDp() }
                    val fontSize = (placement.height * 0.85f / density.density / density.fontScale).coerceAtLeast(1f).sp
                    Text(
                        text = block.text,
                        modifier = Modifier.offset(x = left, y = top).width(textWidth),
                        color = Color.Transparent,
                        fontSize = fontSize,
                        lineHeight = fontSize,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Visible
                    )
                }
            }
        }
    }
}
