package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI

internal data class CardDavFields(val server: String, val user: String, val interval: String, val duplicates: String) {
    constructor(status: JSONObject) : this(status.str("serverUrl"), status.str("username"),
        status.optInt("intervalMin", 60).toString(), status.str("dupMode").ifBlank { "separate" })

    fun payload(password: String, connected: Boolean, allowHttp: Boolean): JSONObject {
        val minutes = interval.toIntOrNull()
        require(minutes != null && minutes in 15..1440) { tr("동기화 간격은 15~1440분입니다.") }
        require(duplicates in setOf("separate", "merge", "skip"))
        val data = json("dupMode" to duplicates, "intervalMin" to minutes)
        if (!connected) {
            val origin = runCatching { URI(server.trim()) }.getOrNull()
            val scheme = origin?.scheme?.lowercase()
            require(origin != null && !origin.host.isNullOrBlank() && origin.userInfo == null &&
                origin.fragment == null && (scheme == "https" || (scheme == "http" && allowHttp))) {
                tr("인증 정보를 포함하지 않은 CardDAV 서버 주소를 입력하세요.")
            }
            require(user.isNotBlank() && password.isNotBlank()) { tr("사용자 이름과 비밀번호를 입력하세요.") }
            data.put("serverUrl", server.trim()).put("username", user.trim())
        }
        if (password.isNotEmpty()) data.put("password", password)
        return data
    }
}

@Composable
internal fun ContactsCardDav(api: MailApi, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by retain(api) { mutableStateOf<JSONObject?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        error = ""
        try { status = api.request("GET", "/carddav") as JSONObject }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    val data = status
    if (data == null) {
        Scaffold(topBar = { DirectoryBar(tr("CardDAV 동기화"), back) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).padding(16.dp)) {
                if (error.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton({ revision++ }) { Text(tr("다시 시도")) }
                }
            }
        }
        return
    }
    val connected = data.optBoolean("connected")
    val original = remember(data) { CardDavFields(data) }
    var form by retain(original) { mutableStateOf(original) }
    var password by retain(original) { mutableStateOf("") }
    var allowHttp by remember(form.server) { mutableStateOf(false) }
    val dirty = form != original || password.isNotEmpty()
    DirectoryEditor(tr("CardDAV 동기화"), dirty, { if (!syncing) back() }, back, save = {
        val body = form.payload(password, connected, allowHttp)
        if (connected) api.request("PATCH", "/carddav", body)
        else api.request("POST", "/carddav/connect", body)
    }, delete = if (!connected || syncing) null else suspend { api.request("DELETE", "/carddav"); Unit },
        deleteLabel = tr("CardDAV 연결 해제"),
        deleteDetail = tr("동기화한 읽기 전용 주소록과 연락처가 MailFlow에서 삭제됩니다. 원본 서버의 연락처는 유지됩니다."),
        saveLabel = if (connected) tr("저장") else tr("연결")) { enabled ->
        Text(tr("외부 주소록의 연락처를 MailFlow에 읽기 전용으로 가져옵니다."))
        if (connected) {
            Text(form.server)
            Text(form.user, style = MaterialTheme.typography.bodyMedium)
            Text(tr("주소록 {1}개 · 연락처 {2}개", data.optInt("bookCount"), data.optInt("contactCount")))
            Text(tr("마지막 동기화  ") + messageDate(data.str("lastSyncAt"), true).ifBlank { tr("기록 없음") })
            if (data.str("lastError").isNotBlank()) Text(data.str("lastError"), color = MaterialTheme.colorScheme.error)
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            if (syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
            FilledTonalButton({
                if (syncing) return@FilledTonalButton
                syncing = true
                error = ""
                scope.launch {
                    try {
                        val result = api.request("POST", "/carddav/sync") as JSONObject
                        status = result.getJSONObject("status")
                        if (!result.optBoolean("ok", true)) error = result.str("error")
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.userMessage() }
                    finally { syncing = false }
                }
            }, enabled = enabled && !syncing && !dirty) {
                Icon(Icons.Outlined.CloudSync, null)
                Spacer(Modifier.width(8.dp))
                Text(tr("지금 동기화"))
            }
            HorizontalDivider()
        } else {
            DirectoryField(tr("서버 주소"), form.server, enabled, keyboard = KeyboardType.Uri) { form = form.copy(server = it) }
            if (form.server.trim().startsWith("http://", ignoreCase = true)) {
                Text(tr("HTTP는 인증 정보를 암호화하지 않습니다. 관리자가 허용한 사설망 서버에서만 사용할 수 있습니다."),
                    color = MaterialTheme.colorScheme.error)
                DirectorySwitch(tr("사설망 HTTP 연결 허용"), allowHttp, enabled) { allowHttp = it }
            }
            DirectoryField(tr("사용자 이름"), form.user, enabled) { form = form.copy(user = it) }
        }
        DirectoryField(if (connected) tr("새 앱 비밀번호 (선택)") else tr("앱 비밀번호"), password, enabled && !syncing,
            keyboard = KeyboardType.Password) { password = it }
        DirectoryChoice(tr("중복 연락처"), form.duplicates,
            mapOf("separate" to tr("각각 표시"), "merge" to tr("병합"), "skip" to tr("건너뛰기")), enabled && !syncing) {
            form = form.copy(duplicates = it)
        }
        DirectoryField(tr("동기화 간격 (분)"), form.interval, enabled && !syncing, keyboard = KeyboardType.Number) {
            form = form.copy(interval = it)
        }
    }
}
