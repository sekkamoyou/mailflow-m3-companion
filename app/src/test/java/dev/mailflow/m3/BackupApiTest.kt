package dev.mailflow.m3

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

class BackupApiTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val client = HttpMailApi("http://127.0.0.1:${server.address.port}", "session")
    private val archive = ByteArrayOutputStream().apply {
        GZIPOutputStream(this).use { it.write("sample archive".toByteArray()) }
    }.toByteArray()
    private val uploads = AtomicInteger()

    @Before fun start() { server.start() }
    @After fun stop() { server.stop(0) }

    private fun restoreEndpoint(lines: String) {
        server.createContext("/api/admin/backup/restore") { request ->
            uploads.incrementAndGet()
            val valid = request.requestMethod == "POST" &&
                request.requestHeaders.getFirst("X-Requested-With") == "MailFlow" &&
                request.requestHeaders.getFirst("Content-Type") == "application/gzip" &&
                request.requestHeaders.getFirst("Cookie") == "connect.sid=session" &&
                request.requestBody.readBytes().contentEquals(archive)
            request.responseHeaders.set("Content-Type", "application/x-ndjson")
            request.sendResponseHeaders(if (valid) 200 else 400, 0)
            request.responseBody.use { stream ->
                lines.lineSequence().filter { it.isNotEmpty() }.forEach { line ->
                    stream.write((line + "\n").toByteArray())
                    stream.flush()
                }
            }
        }
    }

    @Test fun restoreStreamsProgressAndRequiresExplicitSuccess() = runBlocking {
        restoreEndpoint("""{"rows":500}
            |{"rows":750}
            |{"ok":true,"rows":800}
        """.trimMargin())
        val progress = mutableListOf<Int>()
        val result = client.restoreBackup(archive.inputStream()) { progress.add(it.getInt("rows")) }
        assertEquals(listOf(500, 750), progress)
        assertEquals(800, result.getInt("rows"))
        assertEquals(1, uploads.get())
    }

    @Test fun incompleteStreamIsNeverReportedAsSuccessOrReplayed() {
        restoreEndpoint("""{"rows":100}""")
        assertThrows(IllegalStateException::class.java) {
            runBlocking { client.restoreBackup(archive.inputStream()) {} }
        }
        assertEquals(1, uploads.get())
    }

    @Test fun serverRejectionInsideASuccessfulHttpResponseFailsTheOperation() {
        restoreEndpoint("""{"rows":100}
            |{"error":"Restore was rolled back"}
        """.trimMargin())
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { client.restoreBackup(archive.inputStream()) {} }
        }
        assertEquals("Restore was rolled back", error.message)
        assertEquals(1, uploads.get())
    }
}
