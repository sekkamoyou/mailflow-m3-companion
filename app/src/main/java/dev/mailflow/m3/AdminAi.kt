package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal const val ADMIN_OPENAI_MODELS_URL = "https://developers.openai.com/api/docs/models"

internal fun adminClockTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(AppLanguage.locale)
    )

internal enum class CodexConnectionState { CONNECTED, PENDING, RECONNECT_REQUIRED, EXPIRED, CANCELLED, DISCONNECTED }

internal fun codexConnectionState(status: JSONObject?, phase: String = ""): CodexConnectionState {
    if (status?.optBoolean("connected") == true || status?.str("state") == "connected") return CodexConnectionState.CONNECTED
    if (phase == "expired") return CodexConnectionState.EXPIRED
    if (phase == "cancelled") return CodexConnectionState.CANCELLED
    if (status?.optJSONObject("device") != null || status?.str("state") == "pending") return CodexConnectionState.PENDING
    if (status?.optBoolean("reconnectRequired") == true || status?.str("state") == "reconnect_required" || phase == "failed") {
        return CodexConnectionState.RECONNECT_REQUIRED
    }
    return CodexConnectionState.DISCONNECTED
}

private val aiTaskLabels get() = linkedMapOf(
    "translate" to tr("번역"), "summarize" to tr("요약"), "reply" to tr("답장"),
    "compose" to tr("메일 작성"), "action" to tr("AI 작업"), "categorize" to tr("자동 분류")
)
private val reasoningLevels get() = mapOf("" to tr("기본값"), "none" to tr("사용 안 함"), "minimal" to tr("최소"),
    "low" to tr("낮음"), "medium" to tr("보통"), "high" to tr("높음"), "xhigh" to tr("매우 높음"), "max" to tr("최대"), "ultra" to tr("울트라"))

internal data class AdminHeader(val key: String, val secret: String = "", val storedKey: String? = null) {
    fun payload(): JSONObject {
        val name = key.trim()
        require(name.isNotBlank()) { tr("헤더 이름을 입력하세요.") }
        val stored = storedKey.equals(name, ignoreCase = true)
        val value = secret.ifEmpty { if (stored) ADMIN_KEEP_SECRET else "" }
        require(value.isNotBlank() && (value != ADMIN_KEEP_SECRET || stored)) { tr("{1} 헤더의 값을 입력하세요.", name) }
        return json("name" to name, "value" to value)
    }
}

internal data class AdminAiForm(
    val enabled: Boolean, val provider: String, val url: String, val model: String,
    val chatModel: String, val compose: Boolean, val summarize: Boolean, val newUsers: Boolean,
    val tasks: JSONObject, val headers: List<AdminHeader>, val key: String = ""
) {
    fun payload(): JSONObject {
        val account = provider == "chatgpt"
        require(account || provider == "api-key")
        if (enabled && account) require(chatModel.isNotBlank()) { tr("ChatGPT 모델 이름을 입력하세요.") }
        if (enabled && !account) require(model.isNotBlank() && serverUrl(url.trim(), allowHttp = true)) {
            tr("API 주소와 모델 이름을 확인하세요.")
        }
        val models = JSONObject()
        for (task in aiTaskLabels.keys) {
            val entry = tasks.optJSONObject(task) ?: continue
            val id = entry.str("model").trim()
            val effort = entry.str("reasoningEffort")
            require(effort in reasoningLevels && id.length <= 200) { tr("기능별 모델 설정을 확인하세요.") }
            if (id.isNotEmpty() || effort.isNotEmpty()) models.put(task, json("model" to id, "reasoningEffort" to effort))
        }
        // Only send changed secrets. The backend preserves an omitted API key and masked header values.
        val config = json("baseUrl" to url.trim().trimEnd('/'), "model" to model.trim(),
            "extraHeaders" to JSONArray(headers.map { it.payload() }), "taskModels" to models)
        if (key.isNotEmpty()) config.put("apiKey", key)
        return json("enabled" to enabled, "provider" to provider, "apiKeyConfig" to config,
            "chatgptConfig" to json("model" to chatModel.trim()),
            "features" to json("compose" to compose, "summarize" to summarize), "newUsersEnabled" to newUsers)
    }

    companion object {
        fun read(result: JSONObject): AdminAiForm {
            val config = result.optJSONObject("config") ?: JSONObject()
            val options = config.optJSONObject("apiKeyConfig") ?: config
            val auth = config.optJSONObject("chatgptConfig")
            val features = config.optJSONObject("features") ?: JSONObject()
            val headers = options.optJSONArray("extraHeaders")?.objects().orEmpty().map {
                AdminHeader(it.str("name"), storedKey = it.str("name"))
            }
            return AdminAiForm(config.optBoolean("enabled", true), config.str("provider").ifBlank { "api-key" },
                options.str("baseUrl"), options.str("model"),
                auth?.str("model").orEmpty().ifBlank { "gpt-5.6-luna" },
                features.optBoolean("compose", true), features.optBoolean("summarize", true),
                result.optBoolean("newUsersEnabled", true), options.optJSONObject("taskModels") ?: JSONObject(), headers)
        }
    }
}

@Composable
internal fun AdminAi(api: MailApi, back: () -> Unit) {
    val actions = rememberAdminActions()
    val uri = LocalUriHandler.current
    val path = "/admin/ai"
    AdminFrame(tr("AI 제공업체"), back, actions) {
        AdminLoad(actions, { api.getAdmin(path) }) { data ->
            val stored = data.optJSONObject("config")
            val original = remember { AdminAiForm.read(data) }
            var form by remember { mutableStateOf(original) }
            actions.WatchEdits(form != original)
            val ready = !actions.busy
            if (stored == null) AdminNote(tr("아직 구성된 AI 제공업체가 없습니다."))
            AdminSwitch(tr("AI 사용"), form.enabled, ready, tr("사용자별 권한은 사용자 관리에서 지정합니다.")) {
                form = form.copy(enabled = it)
            }
            AdminChoice(tr("연결 방법"), form.provider, mapOf("api-key" to tr("API 키"), "chatgpt" to tr("ChatGPT 계정")), ready) {
                form = form.copy(provider = it)
            }
            if (form.provider == "chatgpt") {
                AdminField(tr("ChatGPT 모델"), form.chatModel, ready) { form = form.copy(chatModel = it) }
                TextButton({
                    runCatching { uri.openUri(ADMIN_OPENAI_MODELS_URL) }
                        .onFailure { actions.error = tr("링크를 열 수 없습니다.") }
                }, enabled = ready) { Text(tr("사용 가능한 모델 보기")) }
                CodexConnection(api, actions) {
                    api.request("PATCH", path, form.payload())
                    actions.notice = tr("AI 설정을 저장했습니다.")
                    actions.reload()
                }
            } else {
                AdminField(tr("API 기본 URL"), form.url, ready, KeyboardType.Uri) { form = form.copy(url = it) }
                AdminField(tr("기본 모델"), form.model, ready) { form = form.copy(model = it) }
                val keep = stored?.optJSONObject("apiKeyConfig")?.str("apiKey") == ADMIN_KEEP_SECRET
                AdminField(if (keep) tr("새 API 키 (비워 두면 유지)") else tr("API 키"), form.key, ready, KeyboardType.Password) {
                    form = form.copy(key = it)
                }
                if (form.url.startsWith("http://", ignoreCase = true)) {
                    AdminNote(tr("HTTP 주소로 전달되는 메일 내용과 자격 증명은 암호화되지 않습니다."), true)
                }
                var extra by remember { mutableStateOf(false) }
                OutlinedButton({ extra = !extra }) { Text(if (extra) tr("고급 설정 접기") else tr("기능별 모델 및 추가 헤더")) }
                if (extra) {
                    AdminHeading(tr("기능별 모델"))
                    AdminNote(tr("모델 이름을 비워 두면 기본 모델을 사용합니다."))
                    aiTaskLabels.forEach { (id, name) ->
                        val entry = form.tasks.optJSONObject(id) ?: JSONObject()
                        AdminField(tr("{1} 모델", name), entry.str("model"), ready) {
                            form = form.copy(tasks = form.tasks.with(id, entry.with("model", it)))
                        }
                        AdminChoice(tr("{1} 추론 수준", name), entry.str("reasoningEffort"), reasoningLevels, ready) {
                            form = form.copy(tasks = form.tasks.with(id, entry.with("reasoningEffort", it)))
                        }
                    }
                    AdminHeading(tr("추가 요청 헤더"))
                    form.headers.forEachIndexed { index, item ->
                        fun update(next: AdminHeader) {
                            form = form.copy(headers = form.headers.toMutableList().apply { this[index] = next })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                AdminField(tr("헤더 이름"), item.key, ready) { update(item.copy(key = it)) }
                            }
                            IconButton({ form = form.copy(headers = form.headers.toMutableList().apply { removeAt(index) }) },
                                enabled = ready) { Icon(Icons.Outlined.Delete, tr("헤더 삭제")) }
                        }
                        AdminField(if (item.storedKey.equals(item.key, true)) tr("새 헤더 값 (비워 두면 유지)") else tr("헤더 값"),
                            item.secret, ready, KeyboardType.Password) { update(item.copy(secret = it)) }
                    }
                    TextButton({ form = form.copy(headers = form.headers + AdminHeader("")) },
                        enabled = ready && form.headers.size < 10) { Text(tr("헤더 추가")) }
                }
                // Match the web panel: the API-key test is shown only when the saved provider is
                // API-key, not while switching to an unsaved ChatGPT account configuration.
                if (stored?.str("provider") == "api-key") AdminAiTestButton(api, actions, ready)
            }
            AdminHeading(tr("접근 권한"))
            AdminSwitch(tr("메일 작성"), form.compose, ready) { form = form.copy(compose = it) }
            AdminSwitch(tr("요약, 번역 및 AI 작업"), form.summarize, ready) { form = form.copy(summarize = it) }
            AdminSwitch(tr("새 사용자에게 AI 허용"), form.newUsers, ready) { form = form.copy(newUsers = it) }
            Button({
                val changed = original.url.isNotBlank() && original.url.trimEnd('/') != form.url.trim().trimEnd('/')
                val detail = if (changed) tr("연결 주소를 {1}로 변경합니다. 저장된 API 키와 추가 헤더도 새 서버에 전달될 수 있습니다.", form.url)
                    else tr("AI 사용 시 선택한 제공업체에 메일 내용이 전달될 수 있습니다. 이 서버의 모든 사용자에게 설정을 적용합니다.")
                actions.confirm(tr("AI 설정 저장"), detail) {
                    api.request("PATCH", path, form.payload())
                    actions.notice = tr("AI 설정을 저장했습니다.")
                    actions.reload()
                }
            }, enabled = ready) { Text(tr("저장")) }
            if (stored != null) {
                AdminDelete(tr("AI 설정 삭제"), ready) {
                    actions.confirm(tr("AI 설정 삭제"), tr("저장된 키와 모델 설정을 삭제합니다. 연결한 ChatGPT 계정은 별도로 해제해야 합니다."), true) {
                        api.request("DELETE", path)
                        actions.reload()
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminAiTestButton(api: MailApi, actions: AdminActions, enabled: Boolean) {
    OutlinedButton({
        actions.confirm(tr("연결 테스트"), tr("저장된 모델에 짧은 테스트 요청을 보냅니다. 사용량이 차감될 수 있습니다.")) {
            api.request("POST", "/admin/ai/test")
            actions.notice = tr("AI 제공업체가 응답했습니다.")
        }
    }, enabled = enabled) { Text(tr("저장된 모델 테스트")) }
}

@Composable
private fun CodexConnection(api: MailApi, actions: AdminActions, onConnected: suspend () -> Unit) {
    val uri = LocalUriHandler.current
    val base = "/admin/ai/codex"
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    var polling by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf("") }
    // Polling runs in a long-lived coroutine while the user may still edit model and permissions.
    val latestOnConnected by rememberUpdatedState(onConnected)
    LaunchedEffect(revision) {
        error = ""
        polling = true
        try {
            status = api.getAdmin("$base/status")
            val device = status?.optJSONObject("device") ?: return@LaunchedEffect
            val request = json("flowId" to device.str("flowId"))
            var wait = device.optLong("intervalMs", 5000)
            while (System.currentTimeMillis() < device.optLong("expiresAt")) {
                delay(wait.coerceIn(1000, 60000))
                if (System.currentTimeMillis() >= device.optLong("expiresAt")) break
                val response = api.request("POST", "$base/device/poll", request) as JSONObject
                when (response.str("status")) {
                    "pending" -> wait = response.optLong("retryAfterMs", wait)
                    "connected" -> {
                        status = api.getAdmin("$base/status")
                        phase = ""
                        try { latestOnConnected() }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { actions.error = tr("ChatGPT 계정은 연결됐지만 설정을 저장하지 못했습니다. {1}", e.userMessage()) }
                        return@LaunchedEffect
                    }
                    "failed" -> {
                        phase = "failed"
                        status = json("connected" to false, "state" to "reconnect_required",
                            "reconnectRequired" to true, "reason" to response.str("reason"))
                        return@LaunchedEffect
                    }
                    "cancelled" -> { phase = "cancelled"; status = api.getAdmin("$base/status"); return@LaunchedEffect }
                    "expired" -> { phase = "expired"; status = api.getAdmin("$base/status"); return@LaunchedEffect }
                    else -> { phase = "failed"; error = tr("인증을 완료하지 못했습니다. 연결을 다시 시도하세요."); return@LaunchedEffect }
                }
            }
            phase = "expired"
            status = api.getAdmin("$base/status")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
        finally { polling = false }
    }
    val current = status
    val state = codexConnectionState(current, phase)
    val device = current?.optJSONObject("device")?.takeIf { state == CodexConnectionState.PENDING }
    val accountLabel = current?.str("accountLabel").orEmpty()
    val statusText = when (state) {
        CodexConnectionState.CONNECTED -> if (accountLabel.isNotBlank()) tr("연결됨 · {1}", accountLabel) else tr("연결됨")
        CodexConnectionState.PENDING -> tr("승인 대기 중")
        CodexConnectionState.RECONNECT_REQUIRED -> tr("다시 연결 필요")
        CodexConnectionState.EXPIRED -> tr("인증 코드 만료됨")
        CodexConnectionState.CANCELLED -> tr("인증 취소됨")
        CodexConnectionState.DISCONNECTED -> tr("연결 안 됨")
    }
    if (current != null || phase.isNotEmpty()) AdminNote(tr("연결 상태: {1}", statusText), danger = state == CodexConnectionState.RECONNECT_REQUIRED)
    if (error.isNotEmpty()) {
        AdminNote(error, true)
        TextButton({ revision++ }) { Text(tr("상태 새로고침")) }
    } else if (current == null && phase.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
    when {
        device != null -> {
            AdminNote(tr("본인이 시작한 요청만 승인하세요. 아래 코드를 다른 사람에게 보내지 마세요."))
            SelectionContainer { Text(device.str("userCode"), style = MaterialTheme.typography.headlineSmall) }
            val expiresAt = device.optLong("expiresAt")
            if (expiresAt > 0) AdminNote(tr("이 코드는 {1}까지 유효합니다.", adminClockTime(expiresAt)))
            if (polling) LinearProgressIndicator(Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AdminCopyButton(device.str("userCode"), tr("코드 복사"), !actions.busy)
                TextButton({
                    // Never navigate to an arbitrary URL supplied by an instance.
                    runCatching { uri.openUri("https://auth.openai.com/codex/device") }
                        .onFailure { error = tr("기기 인증 페이지를 열 수 없습니다.") }
                }, enabled = polling) { Text(tr("기기 인증 열기")) }
                TextButton({
                    actions.run {
                        api.request("DELETE", "$base/device", json("flowId" to device.str("flowId")))
                        phase = "cancelled"
                        revision++
                    }
                }, enabled = !actions.busy) { Text(tr("인증 취소")) }
            }
        }
        state == CodexConnectionState.CONNECTED -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AdminAiTestButton(api, actions, !actions.busy)
                AdminDelete(tr("ChatGPT 연결 해제"), !actions.busy) {
                    actions.confirm(tr("ChatGPT 연결 해제"), tr("서버의 모든 사용자가 이 계정을 사용할 수 없게 됩니다."), true) {
                        api.request("DELETE", base)
                        phase = ""
                        revision++
                    }
                }
            }
        }
        current != null -> {
            val reconnect = state == CodexConnectionState.RECONNECT_REQUIRED
            OutlinedButton({
                actions.confirm(tr("ChatGPT 계정 연결"), tr("인증할 계정의 사용량을 이 서버에서 AI 권한이 있는 사용자와 공유합니다.")) {
                    phase = ""
                    api.request("POST", "$base/device")
                    revision++
                }
            }, enabled = !actions.busy && !polling) { Text(if (reconnect) tr("다시 연결") else tr("ChatGPT 계정 연결")) }
        }
    }
}
