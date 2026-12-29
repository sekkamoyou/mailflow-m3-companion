package dev.mailflow.m3

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

class MailApiTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val origin = "http://127.0.0.1:${server.address.port}"

    @Before fun start() { server.start() }
    @After fun stop() { server.stop(0) }

    private fun stub(path: String, code: Int, content: String = "{}", headers: Map<String, String> = emptyMap()) {
        server.createContext("/api$path") { request ->
            val reply = if (content == "echo") {
                json("csrf" to request.requestHeaders.getFirst("X-Requested-With"),
                    "cookie" to request.requestHeaders.getFirst("Cookie"),
                    "key" to request.requestHeaders.getFirst("X-Idempotency-Key"),
                    "verb" to request.requestMethod, "body" to String(request.requestBody.readBytes()))
                    .toString()
            } else content
            headers.forEach { (name, value) -> request.responseHeaders.set(name, value) }
            request.sendResponseHeaders(code, reply.toByteArray().size.toLong())
            request.responseBody.use { it.write(reply.toByteArray()) }
        }
    }

    @Test fun sessionIsScopedAndSendUsesIdempotencyKey() = runBlocking {
        stub("/auth/login", 200, headers = mapOf("Set-Cookie" to "connect.sid=opaque; HttpOnly; Path=/"))
        stub("/mail/send", 200, "echo")
        val api = HttpMailApi(origin)
        api.request("POST", "/auth/login", json("username" to "tester"))
        val result = api.request("POST", "/mail/send", json("subject" to "안녕"), "once") as org.json.JSONObject
        assertEquals("POST", result.str("verb"))
        assertEquals("MailFlow", result.str("csrf"))
        assertEquals("connect.sid=opaque", result.str("cookie"))
        assertEquals("once", result.str("key"))
        assertTrue(result.str("body").contains("안녕"))
        assertNull(HttpMailApi(origin).cookie)
    }

    @Test fun redirectsAreNotFollowedAndLockIsHandledSeparatelyFromWrongPin() {
        stub("/redirect", 302, headers = mapOf("Location" to "$origin/api/target"))
        stub("/target", 200)
        stub("/accounts", 423)
        stub("/auth/unlock", 401, """{"error":"Incorrect PIN"}""")
        stub("/mail/messages", 401)
        val errors = mutableListOf<Int>()
        val api = HttpMailApi(origin) { errors.add(it.status) }
        for (path in listOf("/redirect", "/accounts", "/auth/unlock", "/mail/messages")) {
            assertThrows(ApiError::class.java) { runBlocking { api.request("POST", path) } }
        }
        assertEquals(listOf(423, 401), errors)
    }

    @Test fun trustedDeviceCookieIsBoundToAuthAndServer() = runBlocking {
        stub("/auth/second-factor", 200, headers = mapOf("Set-Cookie" to "mf_td=device; HttpOnly; Path=/api/auth"))
        stub("/mail/messages", 200, "echo")
        stub("/auth/me", 200, "echo")
        stub("/auth/login", 200, "echo")
        val api = HttpMailApi(origin)
        api.request("POST", "/auth/second-factor")
        assertEquals("device", api.trusted?.value)
        suspend fun echo(client: HttpMailApi, path: String) =
            (client.request("POST", path) as org.json.JSONObject).str("cookie")
        assertEquals("", echo(api, "/mail/messages"))
        assertEquals("", echo(api, "/auth/me"))
        assertEquals("mf_td=device", echo(api, "/auth/login"))
        val foreign = okhttp3.Cookie.Builder().name("mf_td").value("device").httpOnly()
            .hostOnlyDomain("other.example.org").build()
        assertEquals("", echo(HttpMailApi(origin, initialTrust = foreign), "/auth/login"))
    }
}
