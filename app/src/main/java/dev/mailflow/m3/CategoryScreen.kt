package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.net.URI

private val sourceTypes get() = mapOf("manual" to tr("도메인 또는 이메일"), "builtin" to tr("기본 목록"), "url" to tr("URL 구독"))
private val sourceSets get() = mapOf("social_networks" to tr("소셜 네트워크"), "developer_platforms" to tr("개발자 플랫폼"))

internal fun categorySource(kind: String, value: String, label: String, builtins: Set<String>): JSONObject {
    val input = value.trim()
    when (kind) {
        "manual" -> require(Regex("""(?:[a-z0-9][a-z0-9._%+-]*@)?[a-z0-9][a-z0-9.-]*\.[a-z]{2,}""").matches(input.lowercase())) {
            tr("도메인 또는 이메일 주소를 확인하세요.")
        }
        "url" -> {
            val url = runCatching { URI(input) }.getOrNull()
            require(url != null && url.scheme.equals("https", true) && url.host != null && url.userInfo == null) {
                tr("인증 정보가 없는 HTTPS 주소를 입력하세요.")
            }
        }
        "builtin" -> require(input in builtins) { tr("기본 목록을 선택하세요.") }
        else -> error(tr("지원하지 않는 목록입니다."))
    }
    return json("sourceType" to kind, "value" to if (kind == "manual") input.lowercase() else input)
        .apply { if (label.isNotBlank()) put("label", label.trim()) }
}

@Composable
fun CategoryScreen(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    val initialEntry = LocalSettingsEntry.current
    var entries by remember { mutableStateOf(emptyList<JSONObject>()) }
    var builtins by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var adding by remember { mutableStateOf(false) }
    var socialFocus by rememberSaveable { mutableStateOf(initialEntry == "categories-social") }
    val scroll = rememberScrollState()
    val global = mail.prefs.optBoolean("categorizationEnabled")
    val enabled = !work.busy && !mail.updatingPrefs
    suspend fun load() {
        val result = mail.api.request("GET", "/categories/sources") as JSONObject
        entries = result.getJSONArray("sources").objects()
        val sets = result.getJSONArray("builtinSets")
        builtins = (0 until sets.length()).map { sets.getString(it) }.associateWith { sourceSets[it] ?: it }
    }
    LaunchedEffect(mail) { work.attempt { load() } }
    LaunchedEffect(socialFocus, work.busy, entries.size) {
        if (!socialFocus || work.busy) return@LaunchedEffect
        var frames = 0
        while (scroll.maxValue == Int.MAX_VALUE && frames < 20) {
            withFrameNanos { }
            frames++
        }
        if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
        socialFocus = false
    }

    if (adding) {
        val used = entries.filter { it.str("source_type") == "builtin" }.map { it.str("value") }
        NewCategorySource(mail, builtins - used, { adding = false }) {
            adding = false
            work.run { load() }
        }
        return
    }
    RulePanel(tr("카테고리"), work, back, scrollState = scroll, actions = {
        IconButton({ work.run { load() } }, enabled = enabled) { Icon(Icons.Outlined.Refresh, tr("새로고침")) }
    }) {
        DirectorySwitch(tr("모든 계정 자동 분류"), global, enabled) { mail.savePrefs(json("categorizationEnabled" to it)) }
        RuleNote(tr("수신 메일을 기본, 뉴스레터, 프로모션, 자동 알림, 소셜로 분류합니다."))
        if (mail.accounts.isNotEmpty()) DirectorySection(tr("계정별 분류"))
        mail.accounts.forEach { account ->
            val active = global || account.optBoolean("categorization_enabled")
            val label = account.str("email_address")
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    DirectorySwitch(label, active, enabled && !global && !mail.api.demo) { next ->
                        work.run {
                            mail.api.request("PUT", "/accounts/${encode(account.id)}", json("categorization_enabled" to next))
                            mail.load()
                        }
                    }
                    if (active && !mail.api.demo) {
                        TextButton({
                            work.ask(tr("기존 메일을 다시 분류할까요?"), tr("{1} 계정의 카테고리가 바뀔 수 있습니다.", label), tr("다시 분류")) {
                                mail.api.request("POST", "/categories/recategorize/${encode(account.id)}")
                                mail.show(tr("서버에서 메일 분류를 시작했습니다."))
                            }
                        }, enabled = enabled) { Text(tr("기존 메일 다시 분류")) }
                    }
                }
            }
        }
        HorizontalDivider()
        DirectorySection(tr("소셜 발신자 목록"))
        RuleNote(tr("이 목록에 있는 도메인과 이메일에서 온 메일을 소셜로 분류합니다."))
        FilledTonalButton({ adding = true }, enabled = enabled) { Text(tr("목록 추가")) }
        entries.forEach { entry ->
            val kind = entry.str("source_type")
            val path = "/categories/sources/${encode(entry.id)}"
            val value = entry.str("value")
            val title = entry.str("label").ifBlank { sourceSets[value] ?: value }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    DirectorySwitch(title, entry.optBoolean("enabled"), enabled) { next ->
                        work.run {
                            mail.api.request("PATCH", path, json("enabled" to next))
                            load()
                        }
                    }
                    if (title != value && kind != "builtin") RuleNote(value)
                    if (entry.str("fetch_error").isNotEmpty()) {
                        Text(entry.str("fetch_error"), color = MaterialTheme.colorScheme.error)
                    }
                    if (kind == "url" && entry.str("last_fetched_at").isNotEmpty()) {
                        RuleNote(tr("도메인 {1}개 · {2}", entry.optInt("domain_count"), messageDate(entry.str("last_fetched_at"), true)))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(sourceTypes[kind].orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        if (kind == "url" && !mail.api.demo) {
                            IconButton({
                                work.ask(tr("구독 목록을 갱신할까요?"), tr("메일 서버에서 {1} 주소로 새 목록을 요청합니다.", value), tr("갱신")) {
                                    val result = mail.api.request("POST", "$path/refresh") as JSONObject
                                    load()
                                    if (result.str("error").isNotBlank()) work.error = result.str("error")
                                    else mail.show(tr("도메인 {1}개를 가져왔습니다.", result.optInt("domainCount")))
                                }
                            }, enabled = enabled) { Icon(Icons.Outlined.Sync, tr("구독 목록 갱신")) }
                        }
                        IconButton({
                            work.ask(tr("목록을 삭제할까요?"), title, tr("삭제")) {
                                mail.api.request("DELETE", path)
                                entries = entries.filterNot { it.id == entry.id }
                            }
                        }, enabled = enabled) { Icon(Icons.Outlined.Delete, tr("목록 삭제")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NewCategorySource(
    mail: Mailbox, sets: Map<String, String>, close: () -> Unit, saved: () -> Unit
) {
    val work = rememberRuleWork(mail)
    var kind by remember { mutableStateOf("manual") }
    var value by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    val types = if (sets.isEmpty()) sourceTypes - "builtin" else sourceTypes
    RulePanel(tr("소셜 목록 추가"), work, close, dirty = value.isNotBlank() || label.isNotBlank(), actions = {
        TextButton({
            val add: suspend () -> Unit = {
                mail.api.request("POST", "/categories/sources", categorySource(kind, value, label, sets.keys))
                saved()
            }
            if (kind == "url" && !mail.api.demo) work.ask(tr("목록을 구독할까요?"),
                tr("메일 서버에서 다음 주소로 도메인 목록을 요청합니다.\n\n{1}", value), tr("구독"), add)
            else work.run(add)
        }, enabled = !work.busy && value.isNotBlank()) { Text(tr("추가")) }
    }) {
        DirectoryChoice(tr("목록 유형"), kind, types, !work.busy) {
            kind = it
            value = if (kind == "builtin") sets.keys.first() else ""
        }
        if (kind == "builtin") DirectoryChoice(tr("기본 목록"), value, sets, !work.busy) { value = it }
        else {
            DirectoryField(if (kind == "url") tr("HTTPS 주소") else tr("도메인 또는 이메일"),
                value, !work.busy, keyboard = if (kind == "url") KeyboardType.Uri else KeyboardType.Email) { value = it }
            if (kind == "url") RuleNote(tr("한 줄에 도메인 하나를 적은 텍스트 파일을 사용하세요. 서버에서 주소를 소문자로 저장합니다."))
        }
        DirectoryField(tr("표시 이름 (선택)"), label, !work.busy) { label = it }
    }
}

internal fun ruleSenderValue(row: JSONObject, scope: String): String {
    val email = row.str("from_email").trim().lowercase()
    require(scope == "sender" || scope == "domain") { tr("적용 범위를 선택하세요.") }
    require(email.matches(directoryAddress)) { tr("보낸 사람의 주소를 확인할 수 없습니다.") }
    return if (scope == "sender") email else email.substring(email.lastIndexOf('@'))
}

@Composable
fun CategorySenderRule(mail: Mailbox, row: JSONObject, close: () -> Unit) {
    val work = rememberRuleWork(mail)
    val actual = row.str("reply_from_email").takeIf { it.isNotBlank() }?.let { row.with("from_email", it) } ?: row
    val sender = runCatching { ruleSenderValue(actual, "sender") }.getOrNull()
    var scope by remember(row.id) { mutableStateOf("sender") }
    var category by remember(row.id) { mutableStateOf(row.str("category").takeIf { it in categories } ?: "primary") }
    AlertDialog(
        onDismissRequest = { if (!work.busy) close() },
        title = { Text(tr("항상 이 카테고리로 분류")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (sender == null) {
                    Text(tr("보낸 사람의 주소를 확인할 수 없습니다."))
                    return@Column
                }
                DirectoryChoice(tr("적용 범위"), scope, mapOf("sender" to sender, "domain" to ruleSenderValue(actual, "domain")),
                    !work.busy) { scope = it }
                DirectoryChoice(tr("카테고리"), category, categories, !work.busy) { category = it }
                Text(tr("모든 계정의 새 메일과 기존 받은편지함에 적용합니다. 같은 조건의 분류 규칙이 있으면 업데이트합니다."))
                if (scope == "domain") RuleNote(tr("이메일 주소에 따로 지정한 분류 규칙은 유지됩니다."))
                if (work.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (work.error.isNotEmpty()) Text(work.error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                work.run {
                    val value = ruleSenderValue(actual, scope)
                    val payload = json("messageId" to row.id, "scope" to scope, "category" to category,
                        "name" to "$value → ${categories[category]}")
                    val result = mail.api.request("POST", "/rules/sender-category", payload) as JSONObject
                    mail.refresh()
                    mail.selection = emptySet()
                    mail.show(tr("분류 규칙을 저장하고 기존 메일 {1}건에 적용했습니다.", result.optInt("updated")))
                    close()
                }
            }, enabled = !work.busy && sender != null) { Text(tr("규칙 저장")) }
        },
        dismissButton = { TextButton(close, enabled = !work.busy) { Text(tr("취소")) } }
    )
}
