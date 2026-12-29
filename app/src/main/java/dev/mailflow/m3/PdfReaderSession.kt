package dev.mailflow.m3

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer

internal const val PDF_INTERFACE_NAME = "dev.mailflow.m3.PdfPage"
internal const val PDF_PAGE_REQUEST = IBinder.FIRST_CALL_TRANSACTION
internal const val PDF_DOC_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 1
internal const val PDF_PAGE_V2_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 2
internal const val PDF_PASSWORD_REQUIRED = -1
internal const val PDF_MIN_RENDER_EDGE = 256
internal const val PDF_MAX_RENDER_EDGE = 2048
private const val PDF_CONNECT_TIMEOUT_MS = 10_000L
private const val PDF_READ_TIMEOUT_MS = 15_000

private fun waitPdfReadable(fd: FileDescriptor) {
    val poll = StructPollfd().apply {
        this.fd = fd
        events = OsConstants.POLLIN.toShort()
    }
    val deadline = System.nanoTime() + PDF_READ_TIMEOUT_MS.toLong() * 1_000_000L
    while (true) {
        val remaining = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
        check(remaining > 0) { tr("PDF 페이지를 여는 데 시간이 너무 오래 걸립니다.") }
        val result: Int
        try {
            result = Os.poll(arrayOf(poll), remaining)
        } catch (e: android.system.ErrnoException) {
            if (e.errno == OsConstants.EINTR) continue
            throw e
        }
        if (result > 0) return
        if (result == 0) error(tr("PDF 페이지를 여는 데 시간이 너무 오래 걸립니다."))
    }
}

// One isolated-process binding per open attachment. It sends only the read-only descriptor and
// renders one page at a time over a pipe; the untrusted PDF never enters the app process.
internal class PdfDocumentSession(context: Context, private val source: ParcelFileDescriptor) : AutoCloseable {
    private val app = context.applicationContext
    private val mutex = Mutex()
    private val pending = CompletableDeferred<IBinder>()
    private val bindLock = Any()
    private var bindingStarted = false
    private var boundForUnbind = false
    private var binder: IBinder? = null
    @Volatile private var closed = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            pending.complete(service)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            binder = null
            pending.completeExceptionally(IOException(tr("PDF 뷰어 연결이 끊어졌습니다.")))
        }

        override fun onBindingDied(name: ComponentName) {
            binder = null
            pending.completeExceptionally(IOException(tr("PDF 뷰어 연결이 끊어졌습니다.")))
        }
    }

    private suspend fun connect(): IBinder {
        binder?.let { if (!closed) return it }
        val start = synchronized(bindLock) {
            if (closed) throw IOException(tr("PDF 뷰어 연결이 끊어졌습니다."))
            if (!bindingStarted) {
                bindingStarted = true
                true
            } else false
        }
        if (start) {
            val ok = app.bindService(Intent(app, AttachmentPdfService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!ok) {
                synchronized(bindLock) { bindingStarted = false }
                error(tr("PDF 뷰어를 시작하지 못했습니다."))
            }
            synchronized(bindLock) {
                if (closed) {
                    app.unbindService(connection)
                    bindingStarted = false
                    throw IOException(tr("PDF 뷰어 연결이 끊어졌습니다."))
                }
                boundForUnbind = true
            }
        }
        val service = try {
            withTimeoutOrNull(PDF_CONNECT_TIMEOUT_MS) { pending.await() }
        } catch (e: CancellationException) {
            if (closed) throw IOException(tr("PDF 뷰어 연결이 끊어졌습니다."))
            throw e
        } ?: run {
            close()
            error(tr("PDF 뷰어를 시작하지 못했습니다."))
        }
        if (closed) throw IOException(tr("PDF 뷰어 연결이 끊어졌습니다."))
        binder = service
        return service
    }

    override fun close() {
        val unbind = synchronized(bindLock) {
            if (closed) return
            closed = true
            bindingStarted = false
            boundForUnbind.also { boundForUnbind = false }
        }
        pending.cancel()
        if (unbind) runCatching { app.unbindService(connection) }
    }

    private fun ensureOpen() {
        if (closed) throw IOException(tr("PDF 뷰어 연결이 끊어졌습니다."))
    }

    private fun request(service: IBinder, code: Int, write: (Parcel, ParcelFileDescriptor) -> Unit): DataInputStream {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(reader))
        try {
            writer.use { output ->
                val data = Parcel.obtain()
                try {
                    write(data, output)
                    check(service.transact(code, data, null, IBinder.FLAG_ONEWAY)) {
                        tr("PDF 뷰어를 시작하지 못했습니다.")
                    }
                } finally {
                    data.recycle()
                }
            }
            waitPdfReadable(reader.fileDescriptor)
            return input
        } catch (e: Throwable) {
            runCatching { input.close() }
            throw e
        }
    }

    suspend fun open(password: String?): PdfDocumentInfo = mutex.withLock {
        ensureOpen()
        val service = connect()
        request(service, PDF_DOC_REQUEST) { data, writer ->
            data.writeInterfaceToken(PDF_INTERFACE_NAME)
            data.writeString(password)
            data.writeFileDescriptor(source.fileDescriptor)
            data.writeFileDescriptor(writer.fileDescriptor)
        }.use { input ->
            val count = input.readInt()
            if (count == PDF_PASSWORD_REQUIRED) throw PdfPasswordRequired()
            require(count in 1..PDF_MAX_PAGES) { tr("PDF 문서를 열 수 없습니다.") }
            val pages = ArrayList<PdfPageSize>(count)
            repeat(count) {
                val width = input.readInt()
                val height = input.readInt()
                require(width in 1..PDF_MAX_PAGE_DIMENSION && height in 1..PDF_MAX_PAGE_DIMENSION) {
                    tr("PDF 문서를 열 수 없습니다.")
                }
                pages.add(PdfPageSize(width, height))
            }
            PdfDocumentInfo(pages)
        }
    }

    suspend fun renderPage(
        index: Int, password: String?, forPrint: Boolean = false, maxEdge: Int = PDF_MAX_EDGE
    ): AttachmentPage = mutex.withLock {
        ensureOpen()
        require(index >= 0) { tr("PDF 페이지를 열 수 없습니다.") }
        val edge = maxEdge.coerceIn(PDF_MIN_RENDER_EDGE, PDF_MAX_RENDER_EDGE)
        val service = connect()
        request(service, PDF_PAGE_V2_REQUEST) { data, writer ->
            data.writeInterfaceToken(PDF_INTERFACE_NAME)
            data.writeInt(index)
            data.writeString(password)
            data.writeInt(if (forPrint) 1 else 0)
            data.writeInt(edge)
            data.writeFileDescriptor(source.fileDescriptor)
            data.writeFileDescriptor(writer.fileDescriptor)
        }.use { input -> readPage(input, index, edge) }
    }

    private fun readPage(input: DataInputStream, index: Int, edge: Int): AttachmentPage {
        val count = input.readInt()
        if (count == PDF_PASSWORD_REQUIRED) throw PdfPasswordRequired()
        val pageWidth = input.readInt()
        val pageHeight = input.readInt()
        val width = input.readInt()
        val height = input.readInt()
        require(count in 1..PDF_MAX_PAGES && index in 0 until count) { tr("PDF 페이지를 열 수 없습니다.") }
        require(pageWidth in 1..PDF_MAX_PAGE_DIMENSION && pageHeight in 1..PDF_MAX_PAGE_DIMENSION) {
            tr("PDF 페이지를 열 수 없습니다.")
        }
        require(width in 1..edge && height in 1..edge) { tr("PDF 페이지를 열 수 없습니다.") }
        val pixels = ByteArray(width * height * 4)
        input.readFully(pixels)
        val bitmap = createBitmap(width, height)
        try {
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            val blocks = ArrayList<PdfTextBlock>()
            val blockCount = input.readInt()
            require(blockCount in 0..PDF_MAX_TEXT_BLOCKS) { tr("PDF 텍스트를 읽을 수 없습니다.") }
            var totalChars = 0
            repeat(blockCount) {
                val boundsCount = input.readInt()
                require(boundsCount in 0..PDF_MAX_BLOCK_BOUNDS) { tr("PDF 텍스트를 읽을 수 없습니다.") }
                val bounds = ArrayList<PdfTextRect>(boundsCount)
                repeat(boundsCount) {
                    val rect = PdfTextRect(input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat())
                    if (rect.valid) bounds.add(rect)
                }
                val byteLength = input.readInt()
                require(byteLength in 0..PDF_MAX_TEXT * 4) { tr("PDF 텍스트를 읽을 수 없습니다.") }
                val bytes = ByteArray(byteLength)
                input.readFully(bytes)
                val allowed = (PDF_MAX_TEXT - totalChars).coerceAtLeast(0)
                if (allowed > 0 && byteLength > 0) {
                    val text = String(bytes, Charsets.UTF_8)
                    val clipped = if (text.length > allowed) text.take(allowed) else text
                    if (clipped.isNotEmpty()) {
                        blocks.add(PdfTextBlock(clipped, bounds))
                        totalChars += clipped.length
                    }
                }
            }
            val combined = blocks.joinToString("\n") { it.text }
            return AttachmentPage(bitmap, count, combined, pageWidth.toFloat(), pageHeight.toFloat(), blocks)
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        }
    }
}
