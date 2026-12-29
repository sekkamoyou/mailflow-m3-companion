package dev.mailflow.m3

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)
fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
fun json(vararg fields: Pair<String, Any?>) = JSONObject().apply {
    fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

interface MailApi {
    val demo: Boolean
    val supportsReaderAi: Boolean get() = false
    suspend fun request(method: String, path: String, body: JSONObject? = null, idempotencyKey: String? = null): Any
    suspend fun download(path: String, output: OutputStream)
}

// A refusal to prefetch is an account budget signal. Ordinary 204 requests
// still return an empty JSON object, including explicit message actions.
internal class PrefetchDeclined(val outcome: String) : IOException()

internal fun prefetchDecline(method: String, path: String, hint: String?): String? {
    if (method != "GET" || !path.startsWith("/mail/messages/") || !path.endsWith("/body?prefetch=1")) return null
    return when (hint) {
        "never" -> "never"
        "repair" -> "skip"
        else -> "declined"
    }
}

class ApiError(val status: Int, val details: JSONObject) : IOException(
    when (details.str("error")) {
        "Invalid credentials" -> tr("사용자 이름 또는 비밀번호가 올바르지 않습니다.")
        "Incorrect PIN" -> tr("PIN이 올바르지 않습니다.")
        "Not authenticated" -> tr("다시 로그인하세요.")
        "" -> tr("서버 요청에 실패했습니다 (HTTP {1}).", status)
        else -> details.str("error").take(320)
    }
)

fun serverOrigin(input: String, debug: Boolean = BuildConfig.DEBUG): String {
    val raw = input.trim().let { if ("://" in it) it else "https://$it" }
    val url = raw.toHttpUrlOrNull()
    require(url != null && url.username.isEmpty() && url.password.isEmpty() &&
        url.encodedPath.trimEnd('/') in setOf("", "/api") && url.query == null && url.fragment == null &&
        '\\' !in raw && '@' !in raw) { tr("MailFlow 서버의 주소만 입력하세요.") }
    require(url.isHttps || (debug && url.host in setOf("127.0.0.1", "localhost", "10.0.2.2"))) {
        tr("보안을 위해 HTTPS 주소를 사용하세요.")
    }
    return url.newBuilder().encodedPath("/").build().toString().removeSuffix("/")
}

fun Throwable.userMessage(): String = when (this) {
    is javax.net.ssl.SSLException -> tr("서버 인증서를 확인할 수 없습니다. HTTPS 설정을 확인하세요.")
    is java.net.SocketTimeoutException -> tr("응답 시간이 초과됐습니다. 연결을 확인하세요.")
    is java.net.UnknownHostException, is java.net.ConnectException -> tr("서버에 연결하지 못했습니다. 주소와 네트워크를 확인하세요.")
    is JSONException -> tr("MailFlow 서버의 응답 형식이 올바르지 않습니다.")
    is IOException -> if (this is ApiError) message.orEmpty() else tr("서버와의 연결이 끊어졌습니다. 작업 결과를 확인하세요.")
    else -> message?.take(320) ?: tr("요청을 완료하지 못했습니다.")
}

private val http = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectionPool(ConnectionPool(5, 3, TimeUnit.SECONDS))
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(90, TimeUnit.SECONDS)
    .writeTimeout(90, TimeUnit.SECONDS)
    .pingInterval(30, TimeUnit.SECONDS)
    .build()
// Safe to reconnect for reads and /mail/send with the backend's per-send idempotency key.
private val retryableHttp = http.newBuilder().retryOnConnectionFailure(true).build()

// One client per sign-in attempt. Never forward the session cookie to a redirect or another origin.
class HttpMailApi(
    val origin: String,
    initialCookie: String? = null,
    initialTrust: Cookie? = null,
    private val onSessionError: (ApiError) -> Unit = {}
) : MailApi {
    override val demo = false
    override val supportsReaderAi = true
    @Volatile var cookie: String? = initialCookie
        private set
    @Volatile var trusted: Cookie? = initialTrust
        private set

    private fun builder(path: String) = Request.Builder().url(origin + path)
        .header("X-Requested-With", "MailFlow")
        .apply {
            val parts = mutableListOf<String>()
            cookie?.let { parts.add("connect.sid=$it") }
            if (path == "/api/auth/login" || path == "/api/auth/logout") {
                trusted?.takeIf { it.name == "mf_td" && it.expiresAt > System.currentTimeMillis() &&
                    it.matches(checkNotNull((origin + path).toHttpUrlOrNull())) }?.let { parts.add("mf_td=${it.value}") }
            }
            if (parts.isNotEmpty()) header("Cookie", parts.joinToString("; "))
        }

    private fun <T> execute(request: Request, read: (Response) -> T): T {
        val canRetry = request.method == "GET" || (request.url.encodedPath == "/api/mail/send" &&
            !request.header("X-Idempotency-Key").isNullOrBlank())
        val client = if (canRetry) retryableHttp else http
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val details = runCatching { JSONObject(response.peekBody(65536).string()) }.getOrNull() ?: JSONObject()
                val error = ApiError(response.code, details)
                val path = request.url.encodedPath
                if (error.status == 423 || error.status == 401 && (
                        !path.startsWith("/api/auth/") || path == "/api/auth/me" ||
                        path == "/api/auth/preferences" || path.startsWith("/api/auth/push/") || details.optBoolean("signedOut") ||
                        path == "/api/auth/unlock" && details.str("error") == "Not authenticated"
                    )) onSessionError(error)
                throw error
            }
            // Only sign-in can establish or rotate the Express session. A late response from
            // an older request cannot put an expired cookie back after logout.
            if (request.url.encodedPath.startsWith("/api/auth/")) {
                Cookie.parseAll(request.url, response.headers).forEach {
                    if (it.name == "connect.sid" && it.value.isNotEmpty()) cookie = it.value
                    if (it.name == "mf_td" && it.httpOnly && it.matches(request.url)) trusted = it
                }
            }
            read(response)
        }
    }

    override suspend fun request(
        method: String, path: String, body: JSONObject?, idempotencyKey: String?
    ): Any = withContext(Dispatchers.IO) {
        val content = if (body != null || method in listOf("POST", "PATCH", "PUT")) {
            (body?.toString() ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType())
        } else null
        val url = if (path == "/oauth/microsoft/device" || path == "/oauth/microsoft/device/poll" || path == "/oauth/result" ||
            path == "/oauth/android/result/start" || path == "/oauth/android/result/consume") path else "/api$path"
        val request = builder(url).method(method, content).apply {
            idempotencyKey?.let { header("X-Idempotency-Key", it) }
        }.build()
        execute(request) {
            if (it.code == 204) {
                prefetchDecline(method, path, it.header("X-Prefetch"))?.let { reason -> throw PrefetchDeclined(reason) }
                return@execute JSONObject()
            }
            val data = JSONTokener(it.body!!.string()).nextValue()
            if (data !is JSONObject && data !is JSONArray) throw JSONException("Expected JSON")
            data
        }
    }

    override suspend fun download(path: String, output: OutputStream): Unit = withContext(Dispatchers.IO) {
        execute(builder("/api$path").build()) { response -> response.body!!.byteStream().copyTo(output) }
    }

    suspend fun restoreBackup(input: InputStream, onProgress: (JSONObject) -> Unit): JSONObject =
        withContext(Dispatchers.IO) {
            val upload = object : RequestBody() {
                override fun contentType() = "application/gzip".toMediaType()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) { sink.writeAll(input.source()) }
            }
            execute(builder("/api/admin/backup/restore").post(upload).build()) { response ->
                val source = response.body!!.source()
                while (!source.exhausted()) {
                    val event = JSONObject(source.readUtf8LineStrict(1_048_576))
                    if (event.str("error").isNotEmpty()) error(event.str("error"))
                    if (event.optBoolean("ok")) return@execute event
                    onProgress(event)
                }
                error(tr("복원 결과를 확인할 수 없습니다. 서버 상태를 확인하세요."))
            }
        }

    fun streamChat(payload: JSONObject): Flow<String> = callbackFlow {
        val request = builder("/api/ai/chat").post(
            payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        ).build()
        val call = http.newCall(request)
        val worker = launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw ApiError(response.code,
                        runCatching { JSONObject(response.peekBody(65536).string()) }.getOrNull() ?: JSONObject())
                    val source = response.body!!.source()
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val chunk = line.removePrefix("data:").trim()
                        if (chunk == "[DONE]") { close(); return@launch }
                        if (chunk.isEmpty()) continue
                        val obj = JSONObject(chunk)
                        if (obj.has("error")) error(obj.optJSONObject("error")?.str("message") ?: obj.str("error"))
                        val delta = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.str("content")
                        if (!delta.isNullOrEmpty()) send(delta)
                    }
                    error(tr("AI 응답이 중단되었습니다."))
                }
            } catch (e: Exception) {
                if (e is ApiError && e.status in setOf(401, 423)) onSessionError(e)
                close(e)
            }
        }
        awaitClose { call.cancel(); worker.cancel() }
    }

    fun rawEvents(notificationOptIn: String? = null, optedOut: () -> Boolean = { false }): Flow<JSONObject> = callbackFlow {
        val socket = http.newWebSocket(builder("/ws").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { JSONObject(text) }.getOrNull()?.let { event ->
                    if (event.str("type") == "connected" && notificationOptIn != null) {
                        webSocket.send(json("type" to "android_alerts", "optIn" to notificationOptIn).toString())
                    }
                    // Reconnect instead of silently dropping events under backpressure.
                    if (trySend(event).isFailure) close()
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (code == 1008) trySend(json("type" to "session_check"))
                close()
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close() }
        })
        awaitClose {
            if (notificationOptIn == null || !optedOut() || !socket.close(1000, "android_alerts_stop")) socket.cancel()
        }
    }
}

suspend fun MailApi.chat(body: JSONObject, onUpdate: (String) -> Unit): String {
    check(this is HttpMailApi) { tr("AI는 서버에 연결한 후 사용할 수 있습니다.") }
    val text = StringBuilder()
    streamChat(body).collect {
        text.append(it)
        withContext(Dispatchers.Main) { onUpdate(text.toString()) }
    }
    return text.toString()
}
