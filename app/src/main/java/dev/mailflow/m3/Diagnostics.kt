package dev.mailflow.m3

import android.content.ContentResolver
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import kotlin.math.roundToInt

private val diagnosticPrivate = Regex(
    """[\w.+-]+@[\w-]+\.[\w.-]+|\b\d{1,3}(?:\.\d{1,3}){3}\b|\beyJ[\w-]+\.[\w-]+\.[\w-]+|\b[a-f0-9]{32,}\b|ghp_|gho_|sk-|xoxb-|mfat_|Bearer\s+\S""",
    RegexOption.IGNORE_CASE
)

internal const val DIAGNOSTIC_EVENT_CAP = 200

// Per-process ring of recent sync/websocket events. Account ids stay local and are hashed with
// the report salt before the event enters the report (matching backend hashRef).
internal object DiagnosticEvents {
    private val events = ArrayDeque<JSONObject>()
    fun record(entry: JSONObject) {
        val stored = JSONObject()
        stored.put("t", Instant.now().toString())
        entry.keys().forEach { stored.put(it, entry.get(it)) }
        synchronized(events) {
            events.addLast(stored)
            while (events.size > DIAGNOSTIC_EVENT_CAP) events.removeFirst()
        }
    }
    fun snapshot(): List<JSONObject> = synchronized(events) { events.map { JSONObject(it.toString()) } }
    internal fun clear() = synchronized(events) { events.clear() }
}

internal fun recordDiagnosticEvent(entry: JSONObject) {
    DiagnosticEvents.record(entry)
}

internal fun diagnosticAccountRef(salt: String, accountId: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("$salt:$accountId".toByteArray(Charsets.UTF_8))
    // Mask signed bytes explicitly so the hex always stays 2 chars per byte (8 chars total),
    // matching the backend hashRef prefix for the same salt and account id.
    return digest.take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun diagnosticsEvents(salt: String): JSONArray {
    val out = JSONArray()
    DiagnosticEvents.snapshot().forEach { raw ->
        val item = JSONObject()
        raw.keys().forEach { key -> if (key != "accountId") item.put(key, raw.get(key)) }
        val accountId = raw.str("accountId")
        if (accountId.isNotBlank()) item.put("accountRef", diagnosticAccountRef(salt, accountId))
        out.put(item)
    }
    return out
}

internal fun diagnosticsEnvironment(
    android: Int, locale: String, theme: String, uiScale: Double, tzOffsetMinutes: Int,
    widthDp: Int, heightDp: Int, dpr: Float, osRelease: String
): JSONObject = json(
    "platform" to "android",
    "os" to if (osRelease.isBlank()) "Android" else "Android $osRelease",
    "sdk" to android,
    "locale" to locale,
    "theme" to theme,
    "uiScale" to uiScale,
    "tzOffsetMinutes" to tzOffsetMinutes,
    "viewport" to json("w" to widthDp, "h" to heightDp, "dpr" to dpr.toDouble())
)

// Only take the server's sanitized diagnostic sections. No session, endpoint, mail, or local logs.
internal fun diagnosticsReport(
    server: JSONObject, version: String, android: Int,
    environment: JSONObject? = null, events: JSONArray = JSONArray()
): JSONObject {
    val reportId = UUID.randomUUID().toString().replace("-", "").take(12)
    val report = json(
        "meta" to json("schemaVersion" to 1, "reportId" to reportId, "generatedAt" to Instant.now().toString()),
        "environment" to (environment ?: json("platform" to "android", "sdk" to android)),
        "versions" to json(
            "app" to version,
            "frontendSha" to shortBuildId(BuildConfig.BUILD_SHA),
            "backend" to server.optJSONObject("versions")?.str("backend"),
            // Short, validated public build ids only; never echo arbitrary server text or full hashes.
            "backendSha" to shortBuildId(server.optJSONObject("versions")?.str("gitSha"))
        ),
        "events" to events
    )
    var hits = server.optJSONObject("scrub")?.optInt("hitsRedacted") ?: 0
    fun scrub(item: Any): Any = when (item) {
        is String -> if (diagnosticPrivate.containsMatchIn(item)) { hits++; "[redacted]" } else item
        is JSONArray -> JSONArray().apply { for (i in 0 until item.length()) put(scrub(item.get(i))) }
        is JSONObject -> JSONObject().apply {
            item.keys().forEach { key ->
                if (diagnosticPrivate.containsMatchIn(key)) hits++ else put(key, scrub(item.get(key)))
            }
        }
        else -> item
    }
    for (name in listOf("server", "accounts", "folders", "counts", "warnings", "syncSignals", "connection",
        "performance", "config", "scheduledSend")) {
        if (server.has(name)) report.put(name, server.get(name))
    }
    return (scrub(report) as JSONObject).apply {
        put("scrub", json("hitsRedacted" to hits, "fieldsDropped" to (server.optJSONObject("scrub")?.optInt("fieldsDropped") ?: 0)))
    }
}

@Composable
fun DiagnosticsScreen(mail: Mailbox, back: () -> Unit) {
    val actions = rememberAdminActions()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val clipboard = LocalClipboard.current
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val widthDp = with(density) { windowSize.width.toDp().value.roundToInt() }
    val heightDp = with(density) { windowSize.height.toDp().value.roundToInt() }
    val environment = diagnosticsEnvironment(
        android = Build.VERSION.SDK_INT,
        locale = languageTag(AppLanguage.code),
        theme = mail.appearance.theme,
        uiScale = mail.prefs.optInt("fontSize", 100) / 100.0,
        tzOffsetMinutes = -TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000,
        widthDp = widthDp,
        heightDp = heightDp,
        dpr = density.density,
        osRelease = Build.VERSION.RELEASE.orEmpty()
    )
    // Only save the exact report the user previewed, even if a file picker returns after rotation.
    var pending by remember { mutableStateOf<String?>(null) }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = pending
        pending = null
        if (uri != null && text == null) actions.error = tr("보고서가 갱신됐습니다. 내용을 확인하고 다시 저장하세요.")
        if (uri != null && text != null) actions.run {
            withContext(Dispatchers.IO) {
                check(uri.scheme == ContentResolver.SCHEME_CONTENT)
                checkNotNull(resolver.openOutputStream(uri, "wt")) { tr("파일을 열 수 없습니다.") }.use { it.write(text.toByteArray()) }
            }
            actions.notice = tr("진단 보고서를 저장했습니다.")
        }
    }
    AdminFrame(tr("진단 보고서"), back, actions) {
        AdminNote(tr("메일 본문과 비밀번호를 제외한 서버 상태, 익명화된 계정 통계, 앱 버전을 포함합니다. 공유하기 전에 아래 내용을 확인하세요."))
        if (mail.api.demo) {
            AdminNote(tr("서버에 로그인하면 진단 보고서를 만들 수 있습니다."))
            return@AdminFrame
        }
        AdminLoad(actions, {
            val salt = UUID.randomUUID().toString().replace("-", "")
            val events = diagnosticsEvents(salt)
            val response = mail.api.request("POST", "/diagnostics/report", json("salt" to salt)) as JSONObject
            withContext(Dispatchers.Default) {
                val report = diagnosticsReport(response, BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT, environment, events)
                json("id" to report.getJSONObject("meta").str("reportId"), "text" to report.toString(2))
            }
        }) { result ->
            val text = result.str("text")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    pending = text
                    output.launch("mailflow-diagnostics-${result.id}.json")
                }, enabled = !actions.busy) { Text(tr("파일로 저장")) }
                OutlinedButton({
                    actions.run {
                        clipboard.setClipEntry(android.content.ClipData.newPlainText(tr("진단 보고서"), text).toClipEntry())
                        actions.notice = tr("진단 보고서를 복사했습니다.")
                    }
                }, enabled = !actions.busy) { Text(tr("복사")) }
                TextButton(actions::reload, enabled = !actions.busy) { Text(tr("다시 생성")) }
            }
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer) {
                SelectionContainer {
                    Text(text, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
