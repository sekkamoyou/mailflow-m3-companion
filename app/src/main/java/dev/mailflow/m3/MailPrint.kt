package dev.mailflow.m3

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.core.graphics.withSave
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.util.Base64
import kotlin.math.roundToInt

internal data class MailPrintEntry(val message: JSONObject, val body: JSONObject)

private fun printAddresses(raw: Any?): String {
    val array = when (raw) {
        is JSONArray -> raw
        is String -> runCatching { JSONArray(raw) }.getOrNull() ?: return raw
        else -> return ""
    }
    return (0 until array.length()).joinToString(", ") { index ->
        val item = array.optJSONObject(index) ?: return@joinToString array.optString(index)
        val name = item.str("name")
        val email = item.str("email").ifBlank { item.str("address") }
        if (name.isNotBlank() && email.isNotBlank()) "$name <$email>" else name.ifBlank { email }
    }
}

internal fun mailPrintHeaderLines(row: JSONObject): List<String> = buildList {
    val fromName = row.str("from_name")
    val fromEmail = row.str("from_email")
    add("From: " + when {
        fromName.isNotBlank() && fromEmail.isNotBlank() -> "$fromName <$fromEmail>"
        fromName.isNotBlank() -> fromName
        else -> fromEmail
    })
    val to = printAddresses(row.opt("to_addresses"))
    add("To: " + to.ifBlank { row.str("account_email") })
    val cc = printAddresses(row.opt("cc_addresses"))
    if (cc.isNotBlank()) add("Cc: $cc")
    val date = messageDate(row.str("date"), full = true)
    if (date.isNotBlank()) add("Date: $date")
}

/** Generate printable text locally without resolving remote resources or loading an HTML engine. */
internal fun mailText(row: JSONObject, body: JSONObject): String {
    val plain = body.str("text").ifBlank {
        readerBlocks(body.str("html"), "", row.str("snippet"), row.id, false,
            ComposeColor.Black) {}.filterIsInstance<ReaderText>().joinToString("\n") { it.value.text }
    }
    return buildString {
        appendLine(row.subject)
        append(row.sender)
        if (row.sender != row.str("from_email")) append(" <${row.str("from_email")}>")
        appendLine()
        appendLine(messageDate(row.str("date"), true))
        appendLine()
        append(plain)
    }
}

internal fun shareMail(context: Context, row: JSONObject, body: JSONObject) {
    val text = mailText(row, body)
    val action = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, row.subject)
        .putExtra(Intent.EXTRA_TEXT, if (text.length <= 120_000) text else text.take(120_000) + tr("\n… (본문 일부 생략)"))
    context.startActivity(Intent.createChooser(action, tr("메일 본문 공유")))
}

internal fun printMail(context: Context, row: JSONObject, body: JSONObject, api: MailApi? = null) {
    printConversation(context, listOf(MailPrintEntry(row, body)), api)
}

// One print job for a single message or every expanded conversation entry in reading order.
internal fun printConversation(context: Context, entries: List<MailPrintEntry>, api: MailApi? = null) {
    if (entries.isEmpty()) return
    val first = entries.first().message
    val title = readerFilename(first.str("subject").ifBlank { tr("(제목 없음)") }).take(100)
    val allowRemote = api != null && entries.none { it.body.optBoolean("remoteImagesBlocked") } &&
        entries.any { it.body.optBoolean("remoteImagesProxied") }
    val adapter = MailPrintAdapter(context.applicationContext, title, entries, api, allowRemote)
    context.getSystemService(PrintManager::class.java).print(title, adapter, null)
}

private sealed interface PrintBlock {
    data class Text(val value: CharSequence, val alignment: Layout.Alignment, val heading: Boolean = false,
                    val meta: Boolean = false) : PrintBlock
    data class Picture(val bytes: ByteArray, val alt: String, val width: Int, val height: Int) : PrintBlock
}

private sealed interface PrintOp {
    data class Text(val layout: StaticLayout, val top: Int, val startLine: Int, val endLine: Int) : PrintOp
    data class Picture(val bytes: ByteArray, val alt: String, val left: Int, val top: Int,
                       val width: Int, val height: Int) : PrintOp
}

private data class PrintPages(
    val attributes: PrintAttributes, val margin: Float, val width: Int, val height: Int,
    val pages: List<List<PrintOp>>
)

private fun AnnotatedString.forPrint(): CharSequence {
    val builder = SpannableStringBuilder(text)
    for (range in spanStyles) {
        val style = range.item
        val start = range.start.coerceIn(0, length)
        val end = range.end.coerceIn(start, length)
        if (start == end) continue
        if (style.color.isSpecified) {
            builder.setSpan(ForegroundColorSpan(style.color.toArgb()), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (style.background.isSpecified) {
            builder.setSpan(BackgroundColorSpan(style.background.toArgb()), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val bold = (style.fontWeight?.weight ?: 400) >= 600
        val italic = style.fontStyle == androidx.compose.ui.text.font.FontStyle.Italic
        if (bold || italic) {
            val face = when {
                bold && italic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                else -> Typeface.ITALIC
            }
            builder.setSpan(StyleSpan(face), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val both = TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        val decoration = style.textDecoration
        if (decoration == TextDecoration.Underline || decoration == both) {
            builder.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (decoration == TextDecoration.LineThrough || decoration == both) {
            builder.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (style.fontFamily == FontFamily.Monospace) {
            builder.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val size = style.fontSize
        if (size != TextUnit.Unspecified) {
            builder.setSpan(RelativeSizeSpan(size.value.coerceIn(.8f, 1.9f)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return builder
}

private fun printAlignment(alignment: TextAlign): Layout.Alignment = when (alignment) {
    TextAlign.Center -> Layout.Alignment.ALIGN_CENTER
    TextAlign.End, TextAlign.Right -> Layout.Alignment.ALIGN_OPPOSITE
    else -> Layout.Alignment.ALIGN_NORMAL
}

private class MailPrintAdapter(
    private val app: Context, private val title: String, private val entries: List<MailPrintEntry>,
    private val api: MailApi?, private val allowRemote: Boolean
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var layoutJob: Job? = null
    @Volatile private var pages: PrintPages? = null

    override fun onLayout(old: PrintAttributes?, attributes: PrintAttributes, signal: CancellationSignal,
                          callback: LayoutResultCallback, extras: Bundle?) {
        layoutJob?.cancel()
        layoutJob = scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val probe = PrintedPdfDocument(app, attributes)
                    val bounds = try { probe.pageContentRect } finally { probe.close() }
                    require(bounds.width() > 0 && bounds.height() > 0)
                    buildPages(attributes, bounds.width(), bounds.height(), signal)
                }
            } catch (_: CancellationException) {
                return@launch callback.onLayoutCancelled()
            } catch (_: Exception) {
                return@launch callback.onLayoutFailed(tr("인쇄할 페이지를 만들 수 없습니다."))
            }
            if (signal.isCanceled) return@launch callback.onLayoutCancelled()
            pages = result
            callback.onLayoutFinished(PrintDocumentInfo.Builder(title.removeSuffix(".pdf") + ".pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(result.pages.size).build(),
                old != attributes)
        }
    }

    private suspend fun buildPages(attributes: PrintAttributes, width: Int, height: Int,
                                   signal: CancellationSignal): PrintPages {
        val margin = 24f
        val contentWidth = (width - margin * 2).roundToInt().coerceAtLeast(1)
        val contentHeight = (height - margin * 2).roundToInt().coerceAtLeast(1)
        val blocks = buildBlocks(signal)
        val pages = mutableListOf<List<PrintOp>>()
        val current = mutableListOf<PrintOp>()
        var y = 0
        fun finishPage() {
            if (current.isNotEmpty() && pages.size < MAX_PRINT_PAGES) {
                pages.add(current.toList())
                current.clear()
            }
        }
        fun newPage() {
            finishPage()
            y = 0
        }
        for (block in blocks) {
            if (signal.isCanceled || pages.size >= MAX_PRINT_PAGES) break
            when (block) {
                is PrintBlock.Text -> {
                    val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                        textSize = when {
                            block.heading -> 15f
                            block.meta -> 9f
                            else -> 11f
                        }
                        color = if (block.meta) Color.rgb(68, 68, 68) else Color.BLACK
                    }
                    val layout = StaticLayout.Builder.obtain(block.value, 0, block.value.length, paint, contentWidth)
                        .setAlignment(block.alignment).setLineSpacing(2f, 1f).setIncludePad(false).build()
                    var startLine = 0
                    while (startLine < layout.lineCount && !signal.isCanceled) {
                        val firstHeight = layout.getLineBottom(startLine) - layout.getLineTop(startLine)
                        if (y > 0 && y + firstHeight > contentHeight) {
                            newPage()
                            continue
                        }
                        var endLine = startLine + 1
                        while (endLine < layout.lineCount &&
                            y + (layout.getLineBottom(endLine) - layout.getLineTop(startLine)) <= contentHeight) {
                            endLine++
                        }
                        val blockHeight = layout.getLineBottom(endLine - 1) - layout.getLineTop(startLine)
                        current.add(PrintOp.Text(layout, y, startLine, endLine))
                        y += blockHeight + if (block.meta) 2 else 6
                        startLine = endLine
                        if (startLine < layout.lineCount) newPage()
                    }
                }
                is PrintBlock.Picture -> {
                    val scale = minOf(1f, contentWidth.toFloat() / block.width.coerceAtLeast(1),
                        contentHeight.toFloat() / block.height.coerceAtLeast(1))
                    val drawWidth = (block.width * scale).roundToInt().coerceAtLeast(1)
                    val drawHeight = (block.height * scale).roundToInt().coerceAtLeast(1)
                    if (y > 0 && y + drawHeight > contentHeight) newPage()
                    val left = ((contentWidth - drawWidth) / 2).coerceAtLeast(0)
                    current.add(PrintOp.Picture(block.bytes, block.alt, left, y, drawWidth, drawHeight))
                    y += drawHeight + 8
                }
            }
        }
        finishPage()
        if (pages.isEmpty()) {
            // Keep at least one page even when the message had no printable blocks.
            pages.add(listOf(PrintOp.Text(
                StaticLayout.Builder.obtain(title, 0, title.length,
                    TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 15f }, contentWidth)
                    .setIncludePad(false).build(), 0, 0, 1)))
        }
        return PrintPages(attributes, margin, contentWidth, contentHeight, pages)
    }

    private suspend fun buildBlocks(signal: CancellationSignal): List<PrintBlock> {
        val blocks = mutableListOf<PrintBlock>()
        val firstSubject = entries.first().message.str("subject").takeUnless { it.isBlank() || it == "(no subject)" }
            ?: tr("(제목 없음)")
        blocks.add(PrintBlock.Text(SpannableStringBuilder(firstSubject).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }, Layout.Alignment.ALIGN_NORMAL, heading = true))
        var images = 0
        var imageBytes = 0
        for ((entryIndex, entry) in entries.withIndex()) {
            if (signal.isCanceled || blocks.size >= MAX_PRINT_BLOCKS) break
            if (entryIndex > 0) blocks.add(PrintBlock.Text(SpannableStringBuilder(" "), Layout.Alignment.ALIGN_NORMAL, meta = true))
            for (line in mailPrintHeaderLines(entry.message)) {
                if (line.length > 2000) continue
                val meta = SpannableStringBuilder(line).apply {
                    setSpan(RelativeSizeSpan(1.1f), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                blocks.add(PrintBlock.Text(meta, Layout.Alignment.ALIGN_NORMAL, meta = true))
            }
            val html = entry.body.str("html")
            val bodyBlocks = readerBlocks(
                html, entry.body.str("text"), entry.body.str("snippet").ifBlank { entry.message.str("snippet") },
                entry.message.id, allowRemote && entry.body.optBoolean("remoteImagesProxied") &&
                    !entry.body.optBoolean("remoteImagesBlocked"), ComposeColor(0xff6366f1)
            ) {}
            for (block in bodyBlocks) {
                if (signal.isCanceled || blocks.size >= MAX_PRINT_BLOCKS) break
                when (block) {
                    is ReaderText -> {
                        if (block.table != null && block.value.text.length > 100_000) continue
                        if (block.value.text.isBlank()) continue
                        val value: CharSequence = if (block.table != null) {
                            SpannableStringBuilder(block.value.text.replace('\t', '|'))
                        } else block.value.forPrint()
                        blocks.add(PrintBlock.Text(value, printAlignment(block.alignment)))
                    }
                    is ReaderImage -> {
                        if (images >= MAX_PRINT_IMAGES) continue
                        val bytes = printImageBytes(block.source)
                        if (bytes == null || bytes.isEmpty()) {
                            if (block.alt.isNotBlank()) {
                                blocks.add(PrintBlock.Text(SpannableStringBuilder(block.alt.take(240)), Layout.Alignment.ALIGN_NORMAL))
                            }
                            continue
                        }
                        if (imageBytes + bytes.size > MAX_PRINT_IMAGE_BYTES) continue
                        if (sniffAttachmentPreview(bytes) != AttachmentKind.IMAGE) continue
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        val w = options.outWidth
                        val h = options.outHeight
                        if (w !in 1..32768 || h !in 1..32768 || w.toLong() * h > 100_000_000L) continue
                        images++
                        imageBytes += bytes.size
                        blocks.add(PrintBlock.Picture(bytes, block.alt, w, h))
                    }
                }
            }
            blocks.add(PrintBlock.Text(SpannableStringBuilder(" "), Layout.Alignment.ALIGN_NORMAL, meta = true))
        }
        return blocks
    }

    private suspend fun printImageBytes(source: String): ByteArray? {
        return try {
            if (source.startsWith("data:", true)) {
                Base64.getDecoder().decode(source.substringAfter(','))
            } else {
                val downloader = api ?: return null
                ByteArrayOutputStream().also { output ->
                    downloader.download(source, LimitedAttachmentStream(output, PRINT_IMAGE_MAX_BYTES))
                }.toByteArray()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override fun onWrite(requested: Array<out PageRange>, destination: ParcelFileDescriptor,
                         signal: CancellationSignal, callback: WriteResultCallback) {
        val sheet = pages ?: return callback.onWriteFailed(tr("페이지를 다시 선택하세요."))
        scope.launch {
            val written = mutableListOf<PageRange>()
            try {
                withContext(Dispatchers.IO) {
                    val document = PrintedPdfDocument(app, sheet.attributes)
                    val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                    val altPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                        textSize = 10f; color = Color.rgb(68, 68, 68)
                    }
                    try {
                        for ((index, operations) in sheet.pages.withIndex()) {
                            if (signal.isCanceled) return@withContext
                            if (requested.none { index in it.start..it.end }) continue
                            val page = document.startPage(index)
                            try {
                                val canvas = page.canvas
                                canvas.drawColor(Color.WHITE)
                                canvas.withSave {
                                    translate(sheet.margin, sheet.margin)
                                    for (op in operations) {
                                        when (op) {
                                            is PrintOp.Text -> {
                                                val top = op.top
                                                val bottom = minOf(sheet.height,
                                                    top + (op.layout.getLineBottom(op.endLine - 1) - op.layout.getLineTop(op.startLine)))
                                                if (bottom > top) {
                                                    withSave {
                                                        clipRect(0f, top.toFloat(), sheet.width.toFloat(), bottom.toFloat())
                                                        translate(0f, (top - op.layout.getLineTop(op.startLine)).toFloat())
                                                        op.layout.draw(this)
                                                    }
                                                }
                                            }
                                            is PrintOp.Picture -> {
                                                val bitmap = try { decodedRaster(op.bytes, 1600) } catch (_: Exception) { null }
                                                if (bitmap != null) {
                                                    try {
                                                        drawBitmap(bitmap, null,
                                                            RectF(op.left.toFloat(), op.top.toFloat(),
                                                                (op.left + op.width).toFloat(), (op.top + op.height).toFloat()),
                                                            picturePaint)
                                                    } finally { bitmap.recycle() }
                                                } else if (op.alt.isNotBlank()) {
                                                    drawText(op.alt.take(120), op.left.toFloat(), (op.top + 12).toFloat(), altPaint)
                                                }
                                            }
                                        }
                                    }
                                }
                            } finally { document.finishPage(page) }
                            written.add(PageRange(index, index))
                        }
                        FileOutputStream(destination.fileDescriptor).use { document.writeTo(it) }
                    } finally { document.close() }
                }
            } catch (_: CancellationException) { return@launch callback.onWriteCancelled() }
            catch (_: Exception) { return@launch callback.onWriteFailed(tr("인쇄 문서를 저장할 수 없습니다.")) }
            if (signal.isCanceled) callback.onWriteCancelled() else callback.onWriteFinished(written.toTypedArray())
        }
    }

    override fun onFinish() {
        layoutJob?.cancel()
        scope.cancel()
        pages = null
    }

    private companion object {
        const val MAX_PRINT_PAGES = 500
        const val MAX_PRINT_BLOCKS = 4000
        const val MAX_PRINT_IMAGES = 30
        const val MAX_PRINT_IMAGE_BYTES = 40 * MB
        const val PRINT_IMAGE_MAX_BYTES = 12 * MB
    }
}
