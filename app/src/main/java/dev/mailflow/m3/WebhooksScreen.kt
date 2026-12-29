package dev.mailflow.m3

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

private val formats get() = mapOf("generic" to tr("일반 JSON"), "ntfy" to "ntfy", "gotify" to "Gotify")

internal fun webhookUrlExample(format: String): String? = when (format) {
    "ntfy" -> "https://ntfy.example.com/topic"
    "gotify" -> "https://gotify.example.com/message"
    else -> null
}

internal fun webhookErrorText(message: String, skipped: String = ""): String {
    when (skipped) {
        "rate_limit" -> return tr("알림이 너무 많습니다. 1분 후 다시 시도하세요.")
        "disabled" -> return tr("알림이 비활성화되어 있습니다. 개인 설정과 관리자 설정을 확인하세요.")
        "unavailable" -> return tr("알림 서비스를 일시적으로 사용할 수 없습니다. 나중에 다시 시도하세요.")
    }
    if (message.isBlank()) return tr("요청을 완료하지 못했습니다. 연결을 확인한 후 다시 시도하세요.")
    val http = Regex("""^Endpoint returned HTTP (\d{3})$""").find(message)
    if (http != null) return tr("알림 서비스에서 HTTP {1}을 반환했습니다. 주소와 인증 설정을 확인하세요.", http.groupValues[1])
    return when (message) {
        "Invalid webhook URL" -> tr("올바른 알림 URL을 입력하세요.")
        "Use an HTTP(S) URL without credentials or a fragment" -> tr("사용자 이름, 비밀번호 또는 프래그먼트가 없는 HTTP 또는 HTTPS URL을 사용하세요.")
        "Invalid webhook administration settings", "Invalid webhook settings", "Unknown webhook setting", "Invalid webhook setting" ->
            tr("알림 설정을 확인한 후 다시 시도하세요.")
        "Allowed destinations must be origins without a path or query" -> tr("경로나 쿼리 매개변수 없이 프로토콜, 호스트 및 선택적으로 포트를 입력하세요.")
        "Invalid webhook format" -> tr("지원되는 알림 형식을 선택하세요.")
        "Webhooks are disabled by the administrator" -> tr("관리자가 웹훅을 비활성화했습니다.")
        "Tokens are only supported by the ntfy and Gotify presets" -> tr("인증 토큰은 ntfy와 Gotify에서만 지원됩니다.")
        "Public webhook URLs must use HTTPS" -> tr("공개 알림 URL은 HTTPS를 사용해야 합니다.")
        "Configure a webhook URL before enabling notifications" -> tr("알림을 활성화하기 전에 URL을 입력하세요.")
        "Invalid webhook token" -> tr("공백이나 ASCII 이외의 문자가 없는 올바른 토큰을 입력하세요.")
        "Session authentication required", "Not authenticated" -> tr("세션이 만료되었습니다. 다시 로그인하세요.")
        "Admin access required" -> tr("관리자 권한이 필요합니다.")
        "Delivery timed out" -> tr("알림 전송 시간이 초과되었습니다. 서비스를 확인한 후 다시 시도하세요.")
        "Destination blocked by network policy" -> tr("서버의 네트워크 정책에 따라 이 주소에 접근할 수 없습니다.")
        "Delivery failed" -> tr("알림을 전송하지 못했습니다. 서비스와 연결 설정을 확인하세요.")
        else -> tr("요청을 완료하지 못했습니다. 연결을 확인한 후 다시 시도하세요.")
    }
}

internal fun webhookErrorText(error: Throwable): String {
    if (error !is ApiError) return error.userMessage()
    val skipped = error.details.str("skipped").ifBlank { error.details.str("code") }
    return webhookErrorText(error.details.str("error").ifBlank { error.message.orEmpty() }, skipped)
}

private fun webhookUri(raw: String): URI {
    val url = runCatching { URI(raw) }.getOrNull()
    require(raw.length <= 4096 && url != null && url.scheme?.lowercase() in setOf("http", "https") &&
        !url.host.isNullOrBlank() && url.userInfo == null && url.fragment == null && url.port in -1..65535) {
        tr("사용자 정보나 #이 없는 HTTP 또는 HTTPS 주소를 입력하세요.")
    }
    return url
}

internal fun webhookOrigins(text: String): JSONArray {
    val origins = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    require(origins.size <= 100) { tr("주소는 100개까지 허용됩니다.") }
    origins.forEach {
        val url = webhookUri(it)
        require(url.path in listOf("", "/") && url.query == null) { tr("도메인과 포트까지만 입력하세요.") }
    }
    return JSONArray(origins)
}

internal data class WebhookForm(
    val enabled: Boolean, val format: String, val sender: Boolean, val subject: Boolean,
    val link: Boolean, val includeToken: Boolean, val url: String = "", val token: String = ""
) {
    constructor(row: JSONObject) : this(
        row.optBoolean("enabled"), row.str("format").ifBlank { "generic" },
        row.optBoolean("includeSender"), row.optBoolean("includeSubject"),
        row.optBoolean("includeLink"), row.optBoolean("tokenConfigured")
    )

    // Omit blank fields to retain credentials, except when a user explicitly turns off the token.
    fun payload(config: JSONObject): JSONObject {
        require(format in formats) { tr("알림 형식을 선택하세요.") }
        require(!enabled || url.isNotBlank() || config.optBoolean("urlConfigured")) { tr("대상 URL을 입력하세요.") }
        val out = json("enabled" to enabled, "format" to format, "includeSender" to sender, "includeSubject" to subject)
        if (config.optBoolean("linkAvailable")) out.put("includeLink", link)
        if (url.isNotBlank()) {
            webhookUri(url.trim())
            out.put("url", url.trim())
        }
        if (format != "generic") {
            if (!includeToken) out.put("token", "")
            else if (token.isNotEmpty()) {
                require(token.length <= 4096 && token.all { it.code in 33..126 }) { tr("토큰을 확인하세요. 공백은 사용할 수 없습니다.") }
                out.put("token", token)
            } else require(config.optBoolean("tokenConfigured")) { tr("인증 토큰을 입력하세요.") }
        }
        return out
    }
}

@Composable
fun WebhooksScreen(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    val demo = mail.api.demo
    val canAdmin = mail.user.optBoolean("isAdmin") && !demo
    val initialEntry = LocalSettingsEntry.current
    var admin by rememberSaveable { mutableStateOf(initialEntry == "webhooks-policy" && canAdmin) }
    var config by remember { mutableStateOf<JSONObject?>(null) }
    var form by remember { mutableStateOf<WebhookForm?>(null) }
    suspend fun load() {
        config = mail.api.request("GET", "/webhooks") as JSONObject
        form = WebhookForm(checkNotNull(config))
    }
    LaunchedEffect(mail, admin) { if (!admin) work.attempt { load() } }
    if (admin) {
        WebhookPolicy(mail) { admin = false }
        return
    }
    val row = config
    val values = form
    val dirty = row != null && values != null && values != WebhookForm(row)
    val edit = !work.busy && row?.optBoolean("available") == true
    RulePanel(tr("알림 웹훅"), work, back, dirty, actions = {
        if (!dirty) IconButton({ work.run { load() } }, enabled = !work.busy) {
            Icon(Icons.Outlined.Refresh, tr("새로고침"))
        }
    }) {
        if (canAdmin) DirectoryAction(tr("서버 웹훅 정책"), Icons.Outlined.AdminPanelSettings, !work.busy) {
            work.leave(dirty) { admin = true }
        }
        if (row == null || values == null) return@RulePanel
        val urlSaved = row.optBoolean("urlConfigured")
        val tokenSaved = row.optBoolean("tokenConfigured")
        if (demo) RuleNote(tr("체험 모드에서는 실제 웹훅을 보내지 않습니다. 예시 주소와 토큰만 입력하세요."))
        if (!row.optBoolean("available")) RuleNote(tr("서버 관리자가 알림 웹훅을 사용 중지했습니다."))
        if (row.optInt("failures") >= 5 && !row.optBoolean("enabled")) {
            Text(tr("연속 전송 실패로 자동 중지되었습니다. 주소와 토큰을 확인하세요."), color = MaterialTheme.colorScheme.error)
        }
        if (row.str("lastError").isNotEmpty()) Text(webhookErrorText(row.str("lastError")), color = MaterialTheme.colorScheme.error)
        DirectorySwitch(tr("새 메일 웹훅 알림"), values.enabled, edit) { form = values.copy(enabled = it) }
        AnimatedVisibility(values.enabled) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RuleNote(tr("서버가 새 메일을 받으면 외부 서비스에 계정 이름과 새 메일 수를 보냅니다."))
                DirectoryChoice(tr("알림 형식"), values.format, formats, edit) {
                    form = values.copy(format = it, token = "", includeToken = if (it == "generic") false else values.includeToken)
                }
                WebhookSecretField(if (urlSaved) tr("대상 URL 변경 (비워 두면 유지)") else tr("대상 URL"),
                    values.url, edit) { form = values.copy(url = it) }
                webhookUrlExample(values.format)?.let { RuleNote(tr("예: {1}", it)) }
                if (values.format != "generic") {
                    DirectorySwitch(tr("인증 토큰 사용"), values.includeToken, edit) {
                        form = values.copy(includeToken = it, token = "")
                    }
                    if (values.includeToken) {
                        WebhookSecretField(if (tokenSaved) tr("토큰 변경 (비워 두면 유지)") else tr("인증 토큰"),
                            values.token, edit) { form = values.copy(token = it) }
                    }
                    if (tokenSaved && values.url.isNotBlank()) {
                        RuleNote(tr("새 주소의 도메인이나 포트가 바뀌면 저장된 토큰은 제거됩니다. 필요한 경우 다시 입력하세요."))
                    }
                } else if (tokenSaved) {
                    RuleNote(tr("일반 JSON으로 저장하면 기존 인증 토큰은 삭제됩니다."))
                }
                HorizontalDivider()
                DirectorySection(tr("외부로 보낼 정보"))
                DirectorySwitch(tr("보낸 사람"), values.sender, edit) { form = values.copy(sender = it) }
                DirectorySwitch(tr("메일 제목"), values.subject, edit) { form = values.copy(subject = it) }
                DirectorySwitch(tr("메일 링크"), values.link, edit && row.optBoolean("linkAvailable")) { form = values.copy(link = it) }
                if (!row.optBoolean("linkAvailable")) RuleNote(tr("링크를 포함하려면 서버에 APP_URL을 설정하세요."))
            }
        }
        if (dirty) Button({
            val target = runCatching { webhookUri(values.url.trim()).host }.getOrNull() ?: tr("저장된 서비스")
            val text = if (values.enabled) {
                val metadata = listOfNotNull(tr("계정 이름"), tr("새 메일 수"), tr("발신자").takeIf { values.sender },
                    tr("제목").takeIf { values.subject }, tr("메일 링크").takeIf { values.link && row.optBoolean("linkAvailable") })
                tr("{1} 대상에 다음 정보를 보냅니다.\n\n{2}", target, metadata.joinToString()) +
                    if (values.url.trim().startsWith("http://", true)) tr("\n\nHTTP 연결은 암호화되지 않습니다.") else ""
            } else tr("외부 알림 전송을 중지합니다.")
            work.ask(tr("웹훅 설정을 저장할까요?"), text, tr("저장")) {
                try {
                    val saved = mail.api.request("PUT", "/webhooks", values.payload(row)) as JSONObject
                    config = saved
                    form = WebhookForm(saved)
                    try {
                        val latest = mail.api.request("GET", "/webhooks") as JSONObject
                        config = latest
                        form = WebhookForm(latest)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* The PUT response already cleared and refreshed the form. */ }
                    mail.show(tr("웹훅 설정을 저장했습니다."))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (e !is IllegalArgumentException) work.error = webhookErrorText(e) else throw e
                }
            }
        }, enabled = edit) { Text(tr("변경 사항 저장")) }
        if (values.enabled && urlSaved && !demo) {
            OutlinedButton({
                work.ask(tr("테스트 알림을 보낼까요?"), tr("저장된 외부 서비스로 예시 메시지를 보냅니다."), tr("전송")) {
                    try {
                        mail.api.request("POST", "/webhooks/test")
                        mail.show(tr("테스트 알림을 보냈습니다."))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { work.error = webhookErrorText(e) }
                    finally {
                        try {
                            val latest = mail.api.request("GET", "/webhooks") as JSONObject
                            config = latest
                            if (!dirty) form = WebhookForm(latest)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* Keep the delivery error visible. */ }
                    }
                }
            }, enabled = edit && !dirty) { Text(tr("테스트 알림 보내기")) }
        }
        if (urlSaved) {
            TextButton({
                work.ask(tr("웹훅을 삭제할까요?"), tr("대상 주소와 토큰도 서버에서 함께 삭제됩니다."), tr("삭제")) {
                    mail.api.request("DELETE", "/webhooks")
                    load()
                    mail.show(tr("웹훅을 삭제했습니다."))
                }
            }, enabled = !work.busy) { Text(tr("웹훅 삭제"), color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun WebhookSecretField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = Modifier.fillMaxWidth(),
        enabled = enabled, label = { Text(label) }, singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton({ visible = !visible }, enabled = enabled) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (visible) tr("입력값 숨기기") else tr("입력값 표시"))
            }
        }
    )
}

@Composable
internal fun WebhookPolicy(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    var original by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var origins by remember { mutableStateOf("") }
    val dirty = original != null && original != (enabled to origins)
    LaunchedEffect(mail) {
        work.attempt {
            val result = mail.api.request("GET", "/webhooks/admin") as JSONObject
            val list = result.getJSONArray("allowedOrigins")
            origins = (0 until list.length()).joinToString("\n") { list.getString(it) }
            enabled = result.optBoolean("enabled")
            original = enabled to origins
        }
    }
    RulePanel(tr("서버 웹훅 정책"), work, back, dirty, actions = {
        TextButton({
            work.ask(tr("전체 서버에 적용할까요?"), tr("모든 사용자의 웹훅 전송 정책이 바뀝니다. 신뢰할 수 있는 주소만 허용하세요."), tr("적용")) {
                mail.api.request("PUT", "/webhooks/admin", json("enabled" to enabled, "allowedOrigins" to webhookOrigins(origins)))
                back()
            }
        }, enabled = dirty && !work.busy) { Text(tr("저장")) }
    }) {
        if (original == null) return@RulePanel
        DirectorySwitch(tr("웹훅 사용 허용"), enabled, !work.busy) { enabled = it }
        DirectorySection(tr("네트워크 정책 예외"))
        RuleNote(tr("공개 HTTPS 주소 외에 허용할 서버를 한 줄에 하나씩 입력하세요. 경로와 쿼리는 제외하세요."))
        OutlinedTextField(origins, { origins = it }, modifier = Modifier.fillMaxWidth(),
            readOnly = work.busy, label = { Text(tr("허용 주소")) },
            placeholder = { Text("https://alerts.example.com:8080") }, minLines = 5, maxLines = 12)
    }
}
