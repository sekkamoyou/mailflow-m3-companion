package dev.mailflow.m3

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal const val SIEVE_EXAMPLE_SCRIPT = """require ["fileinto"];

# Example: file mail from a mailing list into a folder.
# if header :contains "list-id" "lists.example.org" {
#   fileinto "Lists";
# }
"""

internal val sieveFixedReasons = setOf("oauth", "not_imap", "no_password")

internal fun sieveFixedReason(reason: String) = reason in sieveFixedReasons

internal fun sieveReasonText(reason: String, fallback: String): String = when (reason) {
    "oauth" -> tr("Microsoft 또는 Google로 로그인한 계정은 ManageSieve를 사용할 수 없습니다. 해당 공급자의 웹사이트에서 필터를 관리하세요.")
    "not_imap" -> tr("서버 필터는 IMAP 계정에서만 작동합니다.")
    "no_password" -> tr("이 계정에는 저장된 비밀번호가 없어 MailFlow가 ManageSieve에 로그인할 수 없습니다.")
    "host" -> tr("이 서버 주소는 허용되지 않습니다. 관리자가 사설 네트워크 주소를 차단했을 수 있습니다.")
    "port" -> tr("이 포트는 허용되지 않습니다. 관리자가 다른 포트를 허용하지 않는 한 ManageSieve는 4190 포트를 사용합니다.")
    "connect" -> tr("ManageSieve 서버에 연결할 수 없습니다. 공급자가 제공하지 않거나 다른 서버 또는 포트를 사용할 수 있습니다.")
    "timeout" -> tr("ManageSieve 서버가 제시간에 응답하지 않았습니다.")
    "tls" -> tr("ManageSieve 서버의 인증서를 확인할 수 없습니다.")
    "no_tls" -> tr("ManageSieve 서버가 암호화된 연결을 제공하지 않아 MailFlow는 비밀번호를 보내지 않습니다.")
    "auth" -> tr("ManageSieve 서버가 사용자 이름 또는 비밀번호를 거부했습니다.")
    "no_plain" -> tr("ManageSieve 서버가 비밀번호 로그인을 제공하지 않습니다.")
    "protocol" -> tr("ManageSieve 서버가 MailFlow가 이해할 수 없는 응답을 보냈습니다.")
    else -> fallback.ifBlank { reason }
}

internal fun sieveDefaultAccount(accounts: List<JSONObject>, current: String): String {
    val eligible = accounts.filter { it.str("oauth_provider").isBlank() }
    return current.takeIf { id -> eligible.any { it.id == id } }
        ?: eligible.firstOrNull()?.id
        ?: current.takeIf { id -> accounts.any { it.id == id } }
        ?: accounts.firstOrNull()?.id.orEmpty()
}

internal fun isSieveSaveShortcut(isKeyS: Boolean, down: Boolean, ctrl: Boolean, meta: Boolean): Boolean =
    down && isKeyS && (ctrl || meta)

internal fun sieveName(value: String, existing: Set<String>): String {
    val name = value.trim()
    require(name.isNotEmpty() && name.codePointCount(0, name.length) <= 128 &&
        name.none { it.code < 32 || it.code in 127..159 || it == '\u2028' || it == '\u2029' }) {
        tr("제어 문자를 제외하고 이름을 1~128자로 입력하세요.")
    }
    require(name !in existing) { tr("같은 이름의 필터가 있습니다.") }
    return name
}

internal fun sieveSettings(host: String, port: String): JSONObject {
    val server = host.trim()
    require(server.length <= 255 && server.none { it == '/' || it == '@' || it.isWhitespace() }) {
        tr("서버 이름만 입력하세요.")
    }
    val number = port.toIntOrNull()
    require(port.isBlank() || (number != null && number in 1..65535)) { tr("포트는 1~65535 사이의 정수입니다.") }
    return json("host" to server.ifEmpty { null }, "port" to number)
}

private data class SieveNotice(val tone: String, val text: String, val title: String = "")

@Composable
private fun SieveNoticeView(notice: SieveNotice) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (notice.tone) {
        "error" -> scheme.errorContainer to scheme.onErrorContainer
        "warn" -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        else -> scheme.secondaryContainer to scheme.onSecondaryContainer
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = container, contentColor = content) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (notice.title.isNotBlank()) Text(notice.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            if (notice.text.isNotBlank()) Text(notice.text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun SieveScreen(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    val accounts = mail.ruleAccounts(all = false)
    var account by remember(accounts.keys) {
        mutableStateOf(sieveDefaultAccount(mail.accounts, mail.query.account))
    }
    var status by remember(account) { mutableStateOf<JSONObject?>(null) }
    var editor by remember(account) { mutableStateOf<JSONObject?>(null) }
    var rename by remember(account) { mutableStateOf<String?>(null) }
    var settings by remember(account) { mutableStateOf(false) }
    val url = "/sieve/${encode(account)}"
    suspend fun load() {
        if (account.isNotEmpty()) status = mail.api.request("GET", url) as JSONObject
    }
    LaunchedEffect(account) { work.attempt { load() } }
    fun replaceScripts(result: JSONObject) {
        status = status?.with("scripts", result.getJSONArray("scripts"))
    }
    suspend fun reloadQuietly() {
        if (account.isEmpty()) return
        try {
            status = mail.api.request("GET", url) as JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the original failure visible when the follow-up status read also fails.
        }
    }
    // A failed step may still have changed something on the server: refresh what is there now.
    suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reloadQuietly()
            throw e
        }
    }
    val scripts = status?.optJSONArray("scripts")?.objects().orEmpty()
    val names = scripts.map { it.str("name") }.toSet()
    val current = status
    val unavailable = current?.optBoolean("available") == false
    val fixedReason = unavailable && sieveFixedReason(current?.str("reason").orEmpty())

    editor?.let { script ->
        SieveEditor(mail, url, script, names, { editor = null }) { result -> replaceScripts(result) }
        return
    }
    if (settings) {
        SieveSettings(mail, url, status?.optJSONObject("settings") ?: JSONObject(), { settings = false }) {
            settings = false
            work.run { load() }
        }
        return
    }
    rename?.let { from ->
        var name by remember(from) { mutableStateOf(from) }
        RulePanel(tr("필터 이름 변경"), work, { rename = null }, dirty = from != name, actions = {
            TextButton({
                work.run {
                    guarded {
                        val to = sieveName(name, names)
                        replaceScripts(mail.api.request("POST", "$url/rename", json("from" to from, "to" to to)) as JSONObject)
                        rename = null
                    }
                }
            }, enabled = !work.busy && from != name && name.isNotBlank()) { Text(tr("저장")) }
        }) { DirectoryField(tr("필터 이름"), name, !work.busy) { name = it } }
        return
    }

    RulePanel(tr("서버 필터"), work, back, actions = {
        IconButton({ work.run { load() } }, enabled = account.isNotBlank() && !work.busy && !fixedReason) {
            Icon(Icons.Outlined.Refresh, tr("새로고침"))
        }
    }) {
        if (accounts.isEmpty()) {
            RuleNote(tr("서버 필터를 사용하려면 IMAP 계정을 추가하세요."))
            return@RulePanel
        }
        DirectoryChoice(tr("이메일 계정"), account, accounts, !work.busy) { account = it }
        if (mail.api.demo) RuleNote(tr("체험 모드에서는 필터를 이 화면에만 저장하며 메일을 처리하지 않습니다."))
        RuleNote(tr("메일이 도착할 때 메일 서버가 실행하는 Sieve 스크립트로, ManageSieve로 관리합니다. MailFlow를 닫아도 서버에서 실행되며 MailFlow 자체 규칙과는 별개입니다."))
        val data = status
        if (data == null) {
            if (!work.busy) RuleNote(tr("메일 서버에 연결하는 중…"))
        } else if (data.optBoolean("available")) {
            if (!mail.api.demo) TextButton({ settings = true }, enabled = !work.busy) { Text(tr("ManageSieve 연결 설정")) }
            val capabilities = data.optJSONObject("capabilities")
            val extensions = capabilities?.optJSONArray("extensions")
            val implementation = capabilities?.str("implementation").orEmpty()
            if (implementation.isNotBlank()) DirectorySection(tr("서버: {1}", implementation))
            if (extensions != null && extensions.length() > 0) {
                var show by remember(account) { mutableStateOf(false) }
                TextButton({ show = !show }) { Text(if (show) tr("지원 기능 접기") else tr("지원 기능 보기")) }
                if (show) RuleNote((0 until extensions.length()).joinToString(", ") { extensions.optString(it) })
            }
            RuleNote(tr("활성 스크립트만 실행됩니다. 서버는 한 번에 최대 하나의 스크립트만 실행합니다."))
            FilledTonalButton({ editor = JSONObject() }, enabled = !work.busy) { Text(tr("새 스크립트")) }
            if (scripts.isEmpty()) RuleNote(tr("이 서버에는 아직 스크립트가 없습니다."))
            scripts.forEach { row ->
                val name = row.str("name")
                val active = row.optBoolean("active")
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        DirectorySwitch(name, active, !work.busy) { activate ->
                            val title = if (activate) tr("필터를 활성화할까요?") else tr("필터를 비활성화할까요?")
                            val detail = if (activate) tr("‘{1}’ 필터를 실행하고 기존 필터를 중지합니다.", name)
                                else tr("이 계정에서 서버 필터가 더 이상 실행되지 않습니다.")
                            work.ask(title, detail, tr("변경")) {
                                guarded {
                                    val body = json("name" to name.takeIf { activate })
                                    replaceScripts(mail.api.request("POST", "$url/active", body) as JSONObject)
                                }
                            }
                        }
                        FlowRow(verticalArrangement = Arrangement.Center) {
                            TextButton({ editor = row }, enabled = !work.busy) { Text(tr("편집")) }
                            TextButton({ rename = name; work.error = "" }, enabled = !work.busy) { Text(tr("이름 변경")) }
                            IconButton({
                                work.ask(tr("필터를 삭제할까요?"), tr("‘{1}’ 필터가 서버에서 영구 삭제됩니다.", name), tr("삭제")) {
                                    guarded {
                                        replaceScripts(mail.api.request("DELETE", "$url/script?name=${encode(name)}") as JSONObject)
                                    }
                                }
                            }, enabled = !active && !work.busy) { Icon(Icons.Outlined.Delete, tr("필터 삭제")) }
                        }
                    }
                }
            }
        } else {
            DirectorySection(tr("이 계정에서는 서버 필터를 사용할 수 없습니다"))
            RuleNote(sieveReasonText(data.str("reason"), data.str("message")))
            if (data.str("detail").isNotBlank()) RuleNote(data.str("detail"))
            if (!fixedReason) {
                FilledTonalButton({ work.run { load() } }, enabled = !work.busy) { Text(tr("다시 시도")) }
                if (!mail.api.demo) TextButton({ settings = true }, enabled = !work.busy) { Text(tr("ManageSieve 연결 설정")) }
            }
        }
    }
}

@Composable
private fun SieveSettings(mail: Mailbox, url: String, settings: JSONObject, back: () -> Unit, saved: () -> Unit) {
    val work = rememberRuleWork(mail)
    var host by remember { mutableStateOf(settings.str("host")) }
    var port by remember { mutableStateOf(settings.str("port")) }
    val dirty = host != settings.str("host") || port != settings.str("port")
    val canReset = settings.str("host").isNotEmpty() || settings.str("port").isNotEmpty() || host.isNotBlank() || port.isNotBlank()
    RulePanel(tr("ManageSieve 연결"), work, back, dirty, actions = {
        if (canReset) TextButton({
            work.run {
                mail.api.request("PUT", "$url/settings", sieveSettings("", ""))
                saved()
            }
        }, enabled = !work.busy) { Text(tr("기본값 사용")) }
        TextButton({
            work.ask(tr("연결 설정을 변경할까요?"),
                tr("메일 서버가 다음 주소로 IMAP 로그인 정보를 사용해 연결합니다.\n\n") +
                    "${host.trim().ifEmpty { settings.str("defaultHost") }} · ${port.ifEmpty { "4190" }}", tr("저장")) {
                mail.api.request("PUT", "$url/settings", sieveSettings(host, port))
                saved()
            }
        }, enabled = dirty && !work.busy) { Text(tr("저장")) }
    }) {
        RuleNote(tr("비워 두면 IMAP 서버 {1}와 포트 4190을 사용합니다. 신뢰하는 서버만 지정하세요.", settings.str("defaultHost")))
        DirectoryField(tr("서버 이름"), host, !work.busy, keyboard = KeyboardType.Uri) { host = it }
        DirectoryField(tr("포트"), port, !work.busy, keyboard = KeyboardType.Number) { port = it }
    }
}

@Composable
private fun SieveEditor(
    mail: Mailbox, url: String, script: JSONObject, existing: Set<String>, close: () -> Unit, onScripts: (JSONObject) -> Unit
) {
    val work = rememberRuleWork(mail)
    val originalName = script.str("name")
    val originallyNew = originalName.isEmpty()
    var created by remember { mutableStateOf(originallyNew) }
    var scriptName by remember { mutableStateOf(originalName) }
    var loaded by remember { mutableStateOf<String?>(if (originallyNew) SIEVE_EXAMPLE_SCRIPT else null) }
    var content by remember { mutableStateOf(if (originallyNew) SIEVE_EXAMPLE_SCRIPT else "") }
    var activeState by remember { mutableStateOf(script.optBoolean("active")) }
    var activate by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<SieveNotice?>(null) }
    val nameTaken = created && scriptName.trim() in existing
    val dirty = (created && scriptName.trim().isNotEmpty()) || (loaded != null && content != loaded) || activate
    val edit = !work.busy && loaded != null
    LaunchedEffect(originalName) {
        if (!originallyNew) work.attempt {
            val source = mail.api.request("GET", "$url/script?name=${encode(originalName)}") as JSONObject
            val text = source.getString("content")
            loaded = text
            content = text
        }
    }
    fun checkSize() {
        require(content.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) { tr("필터는 1MB까지 저장할 수 있습니다.") }
    }
    suspend fun performSave(activateNow: Boolean) {
        checkSize()
        val finalName = if (created) sieveName(scriptName, existing) else scriptName
        val body = json("name" to finalName, "content" to content, "activate" to activateNow)
        val answer = mail.api.request("PUT", "$url/script", body) as JSONObject
        onScripts(answer)
        loaded = content
        val activationError = answer.str("activateError")
        val warnings = answer.str("warnings")
        val row = answer.optJSONArray("scripts")?.objects()?.find { it.str("name") == finalName }
        val nowActive = row?.optBoolean("active") ?: activeState
        activeState = nowActive
        if (activationError.isNotEmpty() || warnings.isNotEmpty()) {
            // Stored but not activated, or stored with warnings: keep the editor open and show both.
            notice = when {
                activationError.isNotEmpty() -> SieveNotice("warn",
                    listOf(activationError, warnings).filter { it.isNotBlank() }.joinToString("\n"),
                    tr("저장했지만 서버가 활성 스크립트로 설정하지 않았습니다:"))
                else -> SieveNotice("warn", warnings, tr("저장되었지만 서버에서 경고가 있습니다:"))
            }
            if (created) {
                created = false
                scriptName = finalName
            }
            activate = false
        } else {
            mail.show(tr("필터를 저장했습니다."))
            close()
        }
    }
    fun requestSave(activateNow: Boolean) {
        if (work.busy || loaded == null || (created && (scriptName.isBlank() || nameTaken))) return
        if (activateNow || activeState || !created) {
            val text = if (activateNow) tr("저장한 내용이 새 메일에 바로 적용됩니다.") else tr("저장된 필터를 덮어씁니다.")
            work.ask(tr("서버 필터를 저장할까요?"), text, tr("저장")) { performSave(activateNow) }
        } else work.run { performSave(activateNow) }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().focusRequester(focus).focusable().onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && isSieveSaveShortcut(event.key == Key.S, true,
                event.isCtrlPressed, event.isMetaPressed)) {
            if (edit && (created.not() || scriptName.isNotBlank()) && !nameTaken) requestSave(false)
            true
        } else false
    }) {
        RulePanel(if (created) tr("새 서버 필터") else tr("서버 필터 편집"), work, close, dirty, actions = {
            TextButton({
                if (activate || activeState || !created) {
                    val text = if (activate) tr("저장한 내용이 새 메일에 바로 적용됩니다.") else tr("저장된 필터를 덮어씁니다.")
                    work.ask(tr("서버 필터를 저장할까요?"), text, tr("저장")) { performSave(activate) }
                } else work.run { performSave(activate) }
            }, enabled = edit && dirty && (!created || (scriptName.isNotBlank() && !nameTaken))) { Text(tr("저장")) }
        }) {
            if (created) DirectoryField(tr("필터 이름"), scriptName, edit) { scriptName = it }
            else DirectorySection(scriptName)
            if (nameTaken) Text(tr("같은 이름의 스크립트가 이미 있습니다."), color = MaterialTheme.colorScheme.error)
            if (loaded != null) {
                OutlinedTextField(content, { content = it; notice = null }, Modifier.fillMaxWidth(),
                    label = { Text(tr("Sieve 스크립트")) }, readOnly = !edit, minLines = 10, maxLines = 22,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                if (!activeState) DirectorySwitch(tr("저장 후 활성화"), activate, edit) { activate = it }
                if (!mail.api.demo) {
                    FilledTonalButton({
                        work.run {
                            checkSize()
                            val answer = mail.api.request("POST", "$url/check", json("content" to content)) as JSONObject
                            notice = when {
                                answer.isNull("ok") -> SieveNotice("warn",
                                    tr("이 서버는 저장하지 않고는 스크립트를 검사할 수 없습니다. 저장하면 유효한지 알 수 있습니다."))
                                answer.optBoolean("ok") && answer.str("warnings").isNotBlank() -> SieveNotice("warn",
                                    answer.str("warnings"), tr("서버가 경고와 함께 이 스크립트를 수락했습니다:"))
                                answer.optBoolean("ok") -> SieveNotice("ok", tr("서버가 이 스크립트를 수락했습니다."))
                                else -> SieveNotice("error",
                                    answer.str("message").ifBlank { tr("문법 오류가 있습니다.") }, tr("서버가 이 스크립트를 거부했습니다:"))
                            }
                        }
                    }, enabled = edit) { Text(tr("문법 검사")) }
                }
                notice?.let { SieveNoticeView(it) }
            }
        }
    }
}
