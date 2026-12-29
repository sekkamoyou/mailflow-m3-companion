package dev.mailflow.m3

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val MAX_EDGE = PDF_MAX_EDGE
private const val MAX_PAGE_TEXT = PDF_MAX_TEXT

internal class PdfPasswordRequired : IOException()

// The untrusted PDF is only parsed in a non-exported isolated process. It receives a read-only
// descriptor and a one-way output pipe, never the app's filesystem, cookie, or API session.
class AttachmentPdfService : Service() {
    private fun openDocument(input: ParcelFileDescriptor, password: String?): PdfRenderer =
        if (Build.VERSION.SDK_INT >= 35 && password != null) {
            PdfReaderApi35.openWithPassword(input, password)
        } else PdfRenderer(input)

    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
            PDF_PAGE_REQUEST -> pageV1(data)
            PDF_DOC_REQUEST -> documentInfo(data)
            PDF_PAGE_V2_REQUEST -> pageV2(data)
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    private fun pageV1(data: Parcel): Boolean {
        data.enforceInterface(PDF_INTERFACE_NAME)
        val index = data.readInt()
        val password = data.readString()
        val forPrint = data.readInt() != 0
        val input = data.readFileDescriptor() ?: return false
        input.use {
            val channel = data.readFileDescriptor() ?: return false
            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(channel)).use { out ->
                try {
                    openDocument(input, password).use { renderer ->
                        renderer.openPage(index).use { page ->
                            val scale = MAX_EDGE.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1)
                            val width = (page.width * scale).roundToInt().coerceIn(1, MAX_EDGE)
                            val height = (page.height * scale).roundToInt().coerceIn(1, MAX_EDGE)
                            val bitmap = createBitmap(width, height)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, if (forPrint) PdfRenderer.Page.RENDER_MODE_FOR_PRINT
                                    else PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val text = if (Build.VERSION.SDK_INT >= 35 && !forPrint) {
                                    PdfReaderApi35.extractText(page).joinToString("\n") { it.text }.take(MAX_PAGE_TEXT)
                                } else ""
                                val raw = ByteBuffer.allocate(bitmap.byteCount)
                                bitmap.copyPixelsToBuffer(raw)
                                out.writeInt(renderer.pageCount)
                                out.writeInt(width)
                                out.writeInt(height)
                                out.write(raw.array())
                                val utf8 = text.toByteArray()
                                out.writeInt(utf8.size)
                                out.write(utf8)
                                out.flush()
                            } finally { bitmap.recycle() }
                        }
                    }
                } catch (_: SecurityException) {
                    out.writeInt(PDF_PASSWORD_REQUIRED)
                    out.flush()
                } catch (_: Exception) {
                    // Closing the pipe without a full response reports a failed preview.
                }
            }
        }
        return true
    }

    private fun documentInfo(data: Parcel): Boolean {
        data.enforceInterface(PDF_INTERFACE_NAME)
        val password = data.readString()
        val input = data.readFileDescriptor() ?: return false
        input.use {
            val channel = data.readFileDescriptor() ?: return false
            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(channel)).use { out ->
                try {
                    openDocument(input, password).use { renderer ->
                        val count = renderer.pageCount
                        require(count in 1..PDF_MAX_PAGES)
                        val sizes = ArrayList<PdfPageSize>(count)
                        for (index in 0 until count) {
                            renderer.openPage(index).use { page ->
                                require(page.width in 1..PDF_MAX_PAGE_DIMENSION &&
                                    page.height in 1..PDF_MAX_PAGE_DIMENSION)
                                sizes.add(PdfPageSize(page.width, page.height))
                            }
                        }
                        out.writeInt(count)
                        for (size in sizes) {
                            out.writeInt(size.width)
                            out.writeInt(size.height)
                        }
                        out.flush()
                    }
                } catch (_: SecurityException) {
                    out.writeInt(PDF_PASSWORD_REQUIRED)
                    out.flush()
                } catch (_: Exception) {
                    // Closing the pipe without a full response reports a failed preview.
                }
            }
        }
        return true
    }

    private fun pageV2(data: Parcel): Boolean {
        data.enforceInterface(PDF_INTERFACE_NAME)
        val index = data.readInt()
        val password = data.readString()
        val forPrint = data.readInt() != 0
        val edge = data.readInt().coerceIn(PDF_MIN_RENDER_EDGE, PDF_MAX_RENDER_EDGE)
        val input = data.readFileDescriptor() ?: return false
        input.use {
            val channel = data.readFileDescriptor() ?: return false
            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(channel)).use { out ->
                try {
                    openDocument(input, password).use { renderer ->
                        val count = renderer.pageCount
                        require(count in 1..PDF_MAX_PAGES && index in 0 until count)
                        renderer.openPage(index).use { page ->
                            val pageWidth = page.width
                            val pageHeight = page.height
                            require(pageWidth in 1..PDF_MAX_PAGE_DIMENSION && pageHeight in 1..PDF_MAX_PAGE_DIMENSION)
                            val scale = edge.toFloat() / maxOf(pageWidth, pageHeight).coerceAtLeast(1)
                            val width = (pageWidth * scale).roundToInt().coerceIn(1, edge)
                            val height = (pageHeight * scale).roundToInt().coerceIn(1, edge)
                            val bitmap = createBitmap(width, height)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, if (forPrint) PdfRenderer.Page.RENDER_MODE_FOR_PRINT
                                    else PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val blocks = if (Build.VERSION.SDK_INT >= 35 && !forPrint) {
                                    PdfReaderApi35.extractText(page)
                                } else emptyList()
                                val raw = ByteBuffer.allocate(bitmap.byteCount)
                                bitmap.copyPixelsToBuffer(raw)
                                out.writeInt(count)
                                out.writeInt(pageWidth)
                                out.writeInt(pageHeight)
                                out.writeInt(width)
                                out.writeInt(height)
                                out.write(raw.array())
                                out.writeInt(blocks.size)
                                for (block in blocks) {
                                    val bounds = block.bounds.take(PDF_MAX_BLOCK_BOUNDS)
                                    out.writeInt(bounds.size)
                                    for (rect in bounds) {
                                        out.writeFloat(rect.left)
                                        out.writeFloat(rect.top)
                                        out.writeFloat(rect.right)
                                        out.writeFloat(rect.bottom)
                                    }
                                    val utf8 = block.text.toByteArray()
                                    out.writeInt(utf8.size)
                                    out.write(utf8)
                                }
                                out.flush()
                            } finally { bitmap.recycle() }
                        }
                    }
                } catch (_: SecurityException) {
                    out.writeInt(PDF_PASSWORD_REQUIRED)
                    out.flush()
                } catch (_: Exception) {
                    // Closing the pipe without a full response reports a failed preview.
                }
            }
        }
        return true
    }
}

internal data class AttachmentPage(
    val bitmap: Bitmap,
    val count: Int,
    val text: String = "",
    val pageWidth: Float = 0f,
    val pageHeight: Float = 0f,
    val textBlocks: List<PdfTextBlock> = emptyList()
)

// Used by the print adapter: one page per request, returning a raster bitmap of the isolated render.
internal suspend fun renderAttachmentPage(
    context: Context, source: ParcelFileDescriptor, index: Int, password: String? = null, forPrint: Boolean = false
): AttachmentPage {
    val pending = CompletableDeferred<IBinder>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) { pending.complete(service) }
        override fun onServiceDisconnected(name: ComponentName) { pending.completeExceptionally(IOException()) }
    }
    val app = context.applicationContext
    check(app.bindService(Intent(app, AttachmentPdfService::class.java), connection, Context.BIND_AUTO_CREATE)) {
        tr("PDF 뷰어를 시작하지 못했습니다.")
    }
    try {
        val service = withTimeoutOrNull(10000L) { pending.await() } ?: error(tr("PDF 뷰어를 시작하지 못했습니다."))
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(reader)).use { input ->
            writer.use {
                val data = Parcel.obtain()
                try {
                    data.writeInterfaceToken(PDF_INTERFACE_NAME)
                    data.writeInt(index)
                    data.writeString(password)
                    data.writeInt(if (forPrint) 1 else 0)
                    data.writeFileDescriptor(source.fileDescriptor)
                    data.writeFileDescriptor(writer.fileDescriptor)
                    check(service.transact(PDF_PAGE_REQUEST, data, null, IBinder.FLAG_ONEWAY))
                } finally { data.recycle() }
            }
            val poll = StructPollfd().apply { fd = reader.fileDescriptor; events = OsConstants.POLLIN.toShort() }
            check(Os.poll(arrayOf(poll), 15000) > 0) { tr("PDF 페이지를 여는 데 시간이 너무 오래 걸립니다.") }
            val count = input.readInt()
            if (count == PDF_PASSWORD_REQUIRED) throw PdfPasswordRequired()
            val width = input.readInt()
            val height = input.readInt()
            require(count > index && width in 1..MAX_EDGE && height in 1..MAX_EDGE)
            val pixels = ByteArray(width * height * 4)
            input.readFully(pixels)
            val textLength = input.readInt()
            require(textLength in 0..MAX_PAGE_TEXT * 4)
            val text = ByteArray(textLength)
            input.readFully(text)
            val bitmap = createBitmap(width, height)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            return AttachmentPage(bitmap, count, String(text, Charsets.UTF_8))
        }
    } finally { app.unbindService(connection) }
}
