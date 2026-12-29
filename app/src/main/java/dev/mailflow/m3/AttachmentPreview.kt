package dev.mailflow.m3

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.widget.Toast
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.io.File

internal data class AttachmentFile(val name: String, val path: String, val mimeType: String, val size: Long) {
    val kind get() = attachmentPreviewKind(name, mimeType, size)
    val risk get() = classifyAttachmentRisk(name, mimeType)
}

@Composable
internal fun AttachmentPreview(file: AttachmentFile, api: MailApi, close: () -> Unit, save: () -> Unit) {
    AttachmentGallery(listOf(file), file, api, close) { save() }
}

@Composable
internal fun AttachmentGallery(files: List<AttachmentFile>, initial: AttachmentFile, api: MailApi,
                               close: () -> Unit, save: (AttachmentFile) -> Unit) {
    if (files.isEmpty()) return
    var index by rememberSaveable(initial.path) { mutableIntStateOf(files.indexOf(initial).coerceAtLeast(0)) }
    val current = index.coerceIn(files.indices)
    val file = files[current]
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        key(file.path) {
            PreviewContent(file, api, close, { save(file) }, current, files.size) {
                index = (current + it).coerceIn(files.indices)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewContent(file: AttachmentFile, api: MailApi, close: () -> Unit, save: () -> Unit,
                           index: Int, total: Int, navigate: (Int) -> Unit) {
    var text by remember(file) { mutableStateOf<String?>(null) }
    var image by remember(file) { mutableStateOf<MailPicture?>(null) }
    var pdf by remember(file) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var page by rememberSaveable(file.path) { mutableIntStateOf(0) }
    var jumpPage by remember { mutableIntStateOf(0) }
    var jumpToken by remember { mutableIntStateOf(0) }
    var count by remember(file) { mutableIntStateOf(0) }
    var error by remember(file) { mutableStateOf("") }
    var password by remember { mutableStateOf<String?>(null) }
    var unlock by remember { mutableStateOf(false) }
    var selectable by remember { mutableStateOf(false) }
    var hasPdfText by remember(file) { mutableStateOf(false) }
    var printProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val context = LocalContext.current
    val app = context.applicationContext
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun print() {
        if (printProgress != null) return
        val source = pdf
        val picture = image
        if (source == null && picture == null) return
        val pages = if (source != null) count else 1
        if (source != null && pages <= 0) return
        printProgress = 0 to pages.coerceAtLeast(1)
        try {
            val progress: (Int, Int) -> Unit = { done, total ->
                printProgress = if (done < 0 || done >= total) null else done to total
            }
            if (source != null) {
                val placeholder = MailPicture(androidx.core.graphics.createBitmap(1, 1))
                try {
                    printAttachment(context, file, placeholder, source, pages, password, progress)
                } finally { placeholder.bitmap?.recycle() }
            } else {
                printAttachment(context, file, requireNotNull(picture), null, 1, password, progress)
            }
        } catch (_: Exception) {
            printProgress = null
            Toast.makeText(context, tr("인쇄 서비스를 열 수 없습니다."), Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(file) {
        var handle: ParcelFileDescriptor? = null
        try {
            when (val kind = file.kind) {
                AttachmentKind.TEXT -> text = withContext(Dispatchers.IO) {
                    val bytes = attachmentBytes(api, file.path, kind.maxBytes)
                    require(!bytes.contains(0)) { tr("일반 텍스트 파일이 아닙니다.") }
                    String(bytes, Charsets.UTF_8)
                }
                AttachmentKind.IMAGE -> image = withContext(Dispatchers.IO) {
                    val bytes = attachmentBytes(api, file.path, kind.maxBytes)
                    require(sniffAttachmentPreview(bytes) == AttachmentKind.IMAGE) { tr("지원하지 않는 이미지 형식입니다.") }
                    MailPicture.decode(bytes, 2048)
                }
                AttachmentKind.PDF -> {
                    withContext(Dispatchers.IO) { handle = attachmentPdf(app, api, file.path) }
                    pdf = handle
                    awaitCancellation()
                }
                null -> error(tr("이 파일은 미리볼 수 없습니다."))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
        finally { handle?.close() }
    }

    LaunchedEffect(password) {
        if (password != null) {
            count = 0
            hasPdfText = false
            selectable = false
        }
    }

    Scaffold(modifier = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || unlock) return@onPreviewKeyEvent false
        when {
            event.key == Key.Escape -> close()
            event.key == Key.P && (event.isCtrlPressed || event.isMetaPressed) &&
                (image != null || (pdf != null && count > 0)) -> print()
            event.key == Key.DirectionRight && index + 1 < total -> navigate(1)
            event.key == Key.DirectionLeft && index > 0 -> navigate(-1)
            event.key == Key.PageDown && pdf != null && count > 0 && page + 1 < count -> {
                val target = (page + 1).coerceAtMost(count - 1)
                page = target
                jumpPage = target
                jumpToken++
            }
            event.key == Key.PageUp && pdf != null && count > 0 && page > 0 -> {
                val target = (page - 1).coerceAtLeast(0)
                page = target
                jumpPage = target
                jumpToken++
            }
            else -> return@onPreviewKeyEvent false
        }
        true
    }.focusRequester(focus).focusable(), topBar = {
            TopAppBar(title = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BarIcon(Icons.Outlined.Close, tr("미리보기 닫기"), action = close) },
                actions = {
                    if (pdf != null && hasPdfText) BarIcon(
                        if (selectable) Icons.Outlined.PictureAsPdf else Icons.Outlined.TextFields,
                        if (selectable) tr("PDF 페이지 보기") else tr("텍스트 선택")) { selectable = !selectable }
                    if (image != null || (pdf != null && count > 0 && !unlock && error.isBlank())) BarIcon(
                        Icons.Outlined.Print, tr("첨부 파일 인쇄"), enabled = printProgress == null, action = ::print)
                    BarIcon(Icons.Outlined.Download, tr("저장 위치 선택"), action = save)
                })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                printProgress?.let { (done, total) ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(tr("인쇄 준비 중… {1} / {2}", done, total.coerceAtLeast(1)),
                            style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when {
                        unlock -> {
                            val input = remember { TextFieldState() }
                            Column(Modifier.padding(24.dp).imePadding().verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(tr("암호로 보호된 PDF"), style = MaterialTheme.typography.titleMedium)
                                Text(tr("이 PDF는 비밀번호로 보호되어 있습니다. 열려면 비밀번호를 입력하세요."),
                                    style = MaterialTheme.typography.bodyMedium)
                                OutlinedSecureTextField(input, label = { Text(tr("PDF 암호")) },
                                    textObfuscationMode = TextObfuscationMode.Hidden,
                                    inputTransformation = InputTransformation.maxLengthTrim(256),
                                    isError = password != null,
                                    modifier = Modifier.widthIn(max = 360.dp))
                                if (password != null) Text(tr("비밀번호가 올바르지 않습니다. 다시 시도하세요."),
                                    color = MaterialTheme.colorScheme.error)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedButton({ save() }) { Text(tr("저장 위치 선택")) }
                                    Button({
                                        password = input.text.toString()
                                        unlock = false
                                    }, enabled = input.text.isNotEmpty() && input.text.toString() != password) { Text(tr("열기")) }
                                }
                            }
                        }
                        error.isNotBlank() -> Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(error, color = MaterialTheme.colorScheme.error)
                            FilledTonalButton({ save() }) { Text(tr("저장 위치 선택")) }
                        }
                        pdf != null -> PdfReaderView(
                            source = checkNotNull(pdf),
                            password = password,
                            fileName = file.name,
                            initialPage = page,
                            jumpPage = jumpPage,
                            jumpToken = jumpToken,
                            selectable = selectable,
                            onInfo = { info ->
                                count = info.pageCount
                                if (page >= info.pageCount) page = 0
                            },
                            onPageChanged = { page = it },
                            onPasswordRequired = {
                                if (Build.VERSION.SDK_INT >= 35) unlock = true
                                else error = tr("암호로 보호된 PDF입니다. Android 15 이상에서 암호를 입력할 수 있습니다.")
                            },
                            onError = {
                                error = tr("PDF를 열 수 없습니다. 파일이 손상되었거나 암호가 필요할 수 있습니다.")
                            },
                            onTextAvailable = { hasPdfText = true },
                            modifier = Modifier.fillMaxSize()
                        )
                        image != null -> ZoomableImage(checkNotNull(image), file.name)
                        text != null -> SelectionContainer {
                            val chunks = remember(text) { attachmentTextChunks(text.orEmpty()) }
                            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                                items(chunks) { chunk ->
                                    Text(chunk, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                                }
                            }
                        }
                        else -> CircularProgressIndicator()
                    }
                }
                if (count > 1) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically) {
                        BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("이전 페이지"), page > 0) {
                            val target = (page - 1).coerceAtLeast(0)
                            page = target
                            jumpPage = target
                            jumpToken++
                        }
                        Text(pdfPositionText(page, count))
                        BarIcon(Icons.AutoMirrored.Outlined.ArrowForward, tr("다음 페이지"), page + 1 < count) {
                            val target = (page + 1).coerceAtMost(count - 1)
                            page = target
                            jumpPage = target
                            jumpToken++
                        }
                    }
                }
                if (total > 1) {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly) {
                        BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("이전 첨부 파일"), index > 0) { navigate(-1) }
                        Text(tr("첨부 파일 {1} / {2}", index + 1, total), style = MaterialTheme.typography.labelLarge)
                        BarIcon(Icons.AutoMirrored.Outlined.ArrowForward, tr("다음 첨부 파일"), index + 1 < total) { navigate(1) }
                    }
                }
            }
        }
}

private fun ParcelFileDescriptor.hasPdfHeader(): Boolean {
    val header = ByteArray(1032)
    val read = Os.pread(fileDescriptor, header, 0, header.size, 0L)
    return read > 0 && containsPdfHeader(if (read == header.size) header else header.copyOf(read))
}

internal fun attachmentTextChunks(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(text.length, start + 4096)
        if (end < text.length) {
            val newline = (end - 1 downTo start + 2048).firstOrNull { text[it] == '\n' } ?: -1
            if (newline >= start + 2048) end = newline + 1
            else if (text[end - 1].isHighSurrogate()) end++
        }
        add(text.substring(start, end))
        start = end
    }
}

// PdfRenderer needs random access. Unlink the temporary file before any content is written,
// so only the open read-only descriptor survives while previewing, even on process death.
internal suspend fun attachmentPdf(context: Context, api: MailApi, path: String): ParcelFileDescriptor {
    val file = File.createTempFile("attachment-", ".pdf", context.cacheDir)
    try {
        file.outputStream().use { sink ->
            val source = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                check(file.delete()) { tr("미리보기 파일을 준비할 수 없습니다.") }
                api.download(path, LimitedAttachmentStream(sink, AttachmentKind.PDF.maxBytes))
                check(source.hasPdfHeader()) { tr("PDF를 열 수 없습니다. 파일이 손상되었거나 암호가 필요할 수 있습니다.") }
                return source
            } catch (e: Throwable) {
                source.close()
                throw e
            }
        }
    } finally {
        if (file.exists()) file.delete()
    }
}
