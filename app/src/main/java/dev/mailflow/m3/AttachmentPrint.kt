package dev.mailflow.m3

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.*
import java.io.FileOutputStream

// Print selected pages as raster images. Raw PDFs and their active content never enter
// the mail process's renderer, a print provider or an external attachment viewer.
internal fun printAttachment(
    context: Context, file: AttachmentFile, image: MailPicture, pdf: ParcelFileDescriptor?,
    pageCount: Int, password: String?, onProgress: ((Int, Int) -> Unit)? = null
) {
    val printer = context.getSystemService(PrintManager::class.java)
    val still = if (pdf != null) null else image.bitmap ?: createBitmap(image.width, image.height).also { bitmap ->
        val drawable = checkNotNull(image.animation)
        val bounds = drawable.copyBounds()
        try {
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
        } finally { drawable.bounds = bounds }
    }
    val copy = pdf?.let { ParcelFileDescriptor.dup(it.fileDescriptor) }
    try {
        val adapter = AttachmentPrint(context.applicationContext, file.name, still, copy, pageCount.coerceAtLeast(1), password, onProgress)
        printer.print(file.name, adapter, null)
    } catch (e: Exception) {
        copy?.close()
        throw e
    }
}

private class AttachmentPrint(
    val app: Context, val name: String, val picture: Bitmap?, val source: ParcelFileDescriptor?,
    val count: Int, val password: String?, val onProgress: ((Int, Int) -> Unit)? = null
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var settings: PrintAttributes? = null

    override fun onLayout(old: PrintAttributes?, attributes: PrintAttributes, signal: CancellationSignal,
                          callback: LayoutResultCallback, extras: Bundle?) {
        if (signal.isCanceled) return callback.onLayoutCancelled()
        settings = attributes
        callback.onLayoutFinished(PrintDocumentInfo.Builder(name.substringBeforeLast('.') + ".pdf")
            .setContentType(if (source == null) PrintDocumentInfo.CONTENT_TYPE_PHOTO else PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(count).build(), old != attributes)
    }

    override fun onWrite(requested: Array<out PageRange>, destination: ParcelFileDescriptor,
                         signal: CancellationSignal, callback: WriteResultCallback) {
        val attributes = settings ?: return callback.onWriteFailed(tr("인쇄 설정을 불러올 수 없습니다."))
        scope.launch {
            val written = mutableListOf<PageRange>()
            try {
                withContext(Dispatchers.IO) {
                    val document = PrintedPdfDocument(app, attributes)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    try {
                        for (index in 0 until count) {
                            if (signal.isCanceled) return@withContext
                            if (requested.none { index in it.start..it.end }) continue
                            val bitmap = picture ?: renderAttachmentPage(app, checkNotNull(source), index, password, true).bitmap
                            try {
                                val page = document.startPage(index)
                                try {
                                    val w = page.info.contentRect.width().toFloat()
                                    val h = page.info.contentRect.height().toFloat()
                                    val scale = minOf(w / bitmap.width, h / bitmap.height)
                                    val dx = (w - bitmap.width * scale) / 2
                                    val dy = (h - bitmap.height * scale) / 2
                                    page.canvas.drawBitmap(bitmap, null, RectF(dx, dy, w - dx, h - dy), paint)
                                } finally { document.finishPage(page) }
                            } finally { if (picture == null) bitmap.recycle() }
                            written.add(PageRange(index, index))
                            withContext(Dispatchers.Main) { onProgress?.invoke(written.size, count) }
                        }
                        FileOutputStream(destination.fileDescriptor).use { document.writeTo(it) }
                    } finally { document.close() }
                }
            } catch (_: CancellationException) {
                onProgress?.invoke(-1, count)
                return@launch callback.onWriteCancelled()
            } catch (_: Exception) {
                onProgress?.invoke(-1, count)
                return@launch callback.onWriteFailed(tr("첨부 파일을 인쇄할 수 없습니다."))
            }
            if (signal.isCanceled) callback.onWriteCancelled() else callback.onWriteFinished(written.toTypedArray())
        }
    }

    override fun onFinish() {
        onProgress?.invoke(-1, count)
        scope.cancel()
        source?.close()
        settings = null
    }
}
