package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun IdentityBrowser(api: MailApi, owner: String, label: String) {
    Text(tr("브라우저에서 같은 MailFlow 계정으로 로그인한 후 설정의 보안 메뉴에서 진행하세요."),
        style = MaterialTheme.typography.bodyMedium)
    WebAccessButton(api, label, owner)
}

@Composable
internal fun IdentitySecret(value: String, label: String) {
    val context = LocalContext.current
    var status by remember(value) { mutableStateOf("") }
    Text(value, style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = {
        status = try {
            val clip = ClipData.newPlainText(label, value)
            clip.description.extras = PersistableBundle().apply {
                // ClipDescription.EXTRA_IS_SENSITIVE, also accepted before API 33.
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            tr("복사했습니다")
        } catch (_: Exception) { tr("복사하지 못했습니다") }
    }, enabled = value.isNotBlank()) {
        Icon(Icons.Outlined.ContentCopy, null)
        Spacer(Modifier.width(8.dp))
        Text(if (status.isEmpty()) tr("{1} 복사", label) else status)
    }
}

internal fun identityConfirmation(mode: String, value: String): JSONObject = when (mode) {
    "password" -> {
        require(value.isNotEmpty()) { tr("현재 비밀번호를 입력하세요.") }
        json("password" to value)
    }
    "totp" -> {
        require(value.matches(Regex("[0-9]{6}"))) { tr("인증 앱의 6자리 코드를 입력하세요.") }
        json("totpCode" to value)
    }
    else -> error(tr("서버에서 요구하는 본인 확인을 먼저 완료하세요."))
}

@Composable
internal fun IdentityConfirmation(mode: String, value: String, enabled: Boolean, update: (String) -> Unit) {
    if (mode == "password") AuthSecretField(tr("현재 비밀번호"), value, enabled, onChange = update)
    else DirectoryField(tr("인증 앱 코드"), value, enabled, keyboard = KeyboardType.NumberPassword) {
        if (it.length <= 6 && it.all { ch -> ch in '0'..'9' }) update(it)
    }
}

private fun JSONObject.expiryChoices(): List<Int> {
    val allowed = getJSONArray("expiryChoices")
    return (0 until allowed.length()).map { allowed.getInt(it) }
}

internal fun tokenRequest(policy: JSONObject, name: String, scopes: Set<String>, days: Int, auth: String): JSONObject {
    require(policy.optBoolean("enabled")) { tr("서버에서 API 토큰이 비활성화되었습니다.") }
    require(name.isNotBlank() && name.trim().codePointCount(0, name.trim().length) <= 60 && name.none { it.isISOControl() }) {
        tr("토큰 이름은 1~60자로 입력하세요.")
    }
    require(scopes.isNotEmpty() && tokenScopes.keys.containsAll(scopes)) { tr("권한을 하나 이상 선택하세요.") }
    require(scopes.none { it in tokenDependentScopes } || tokenReadScope in scopes) {
        tr("다른 권한을 선택하면 읽기 권한이 필요합니다.")
    }
    require(days in policy.expiryChoices()) { tr("만료 기간을 다시 선택하세요.") }
    return identityConfirmation(policy.str("reauth"), auth)
        .put("name", name.trim()).put("scopes", JSONArray(scopes)).put("expiresInDays", days)
}

@Composable
private fun TokenEditor(policy: JSONObject, api: MailApi, close: () -> Unit, created: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var scopes by remember { mutableStateOf(defaultTokenScopes()) }
    val choices = policy.expiryChoices()
    var days by remember { mutableIntStateOf(defaultTokenExpiry(choices) ?: 0) }
    var confirmation by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var touched by remember { mutableStateOf(false) }
    val readLocked = scopes.any { it in tokenDependentScopes }
    val ready = tokenFormReady(policy, name, scopes, days, confirmation)
    DirectoryEditor(tr("개인 API 토큰 만들기"), touched, close, { created(secret) }, save = {
        val body = tokenRequest(policy, name, scopes, days, confirmation)
        try {
            secret = (api.request("POST", "/api-tokens", body) as JSONObject).getString("token")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // One-time codes and wrong passwords are not kept for another attempt.
            confirmation = ""
            throw e
        }
    }, saveEnabled = ready, saveLabel = tr("만들기")) { enabled ->
        DirectoryField(tr("토큰 이름"), name, enabled) { touched = true; name = it }
        DirectoryChoice(tr("만료 기간"), days.toString(), choices.associate { it.toString() to tr("{1}일", it) }, enabled) {
            touched = true
            days = it.toInt()
        }
        DirectorySection(tr("허용할 권한"))
        Text(tr("로그아웃한 후에도 토큰은 만료되거나 폐기될 때까지 유효합니다."), style = MaterialTheme.typography.bodyMedium)
        tokenScopes.forEach { (scope, label) ->
            DirectorySwitch(label, scope in scopes, enabled && !(scope == tokenReadScope && readLocked)) {
                touched = true
                scopes = toggleTokenScope(scopes, scope, it)
            }
        }
        if (readLocked) Text(tr("정리, 임시보관, 첨부 파일은 메일을 찾기 위해 읽기가 필요하므로 읽기가 계속 켜져 있습니다."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(tr("읽기 범위는 다른 서비스의 비밀번호 재설정 링크와 로그인 코드를 포함해 모든 메일을 전부 볼 수 있습니다. 신뢰하는 도구에만 토큰을 주세요."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        IdentityConfirmation(policy.str("reauth"), confirmation, enabled) {
            touched = true
            confirmation = it
        }
    }
}

@Composable
internal fun IdentityList(mail: Mailbox, back: () -> Unit) = IdentityScreen(mail.api, mail.user.id, back, tokens = false)

@Composable
internal fun IdentityTokens(mail: Mailbox, back: () -> Unit) = IdentityScreen(mail.api, mail.user.id, back, tokens = true)

@Composable
private fun IdentityScreen(api: MailApi, owner: String, back: () -> Unit, tokens: Boolean) {
    val path = if (tokens) "/api-tokens" else "/auth/oidc/identities"
    var policy by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var secret by retain(api) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) {
        error = ""
        policy = null
        try { policy = api.request("GET", path) as JSONObject }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    val data = policy
    if (adding && data != null) {
        TokenEditor(data, api, { adding = false }) {
            secret = it
            adding = false
            revision++
        }
        return
    }
    val rows = data?.optJSONArray(if (tokens) "tokens" else "identities")?.objects().orEmpty()
    val title = if (tokens) tr("개인 API 토큰") else tr("연결된 로그인 계정")
    Scaffold(topBar = {
        DirectoryBar(title, back) {
            BarIcon(Icons.Outlined.Refresh, tr("새로고침"), !busy) { revision++ }
        }
    }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            if (error.isNotBlank()) item { Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            if (busy || data == null && error.isBlank()) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (data != null) {
                item {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            !tokens -> IdentityBrowser(api, owner, tr("통합 로그인 계정 연결"))
                            !data.optBoolean("enabled") -> Text(tr("서버에서 API 토큰 발급이 꺼져 있습니다."))
                            data.str("reauth") == "totpSetup" -> Text(tr("먼저 2단계 인증 메뉴에서 인증 앱을 연결하세요."))
                            data.str("reauth") == "oidc" -> IdentityBrowser(api, owner, tr("본인 확인 후 토큰 발급"))
                            rows.size >= data.optInt("maxTokens", 20) -> Text(tr("보유 한도에 도달했습니다. 기존 토큰을 폐기한 뒤 다시 시도하세요."))
                            else -> FilledTonalButton({ adding = true }, enabled = !busy) {
                                Icon(Icons.Outlined.Add, null)
                                Spacer(Modifier.width(8.dp))
                                Text(tr("토큰 만들기"))
                            }
                        }
                        if (rows.isEmpty()) Text(if (tokens) tr("발급한 토큰이 없습니다.") else tr("연결된 로그인 계정이 없습니다."))
                    }
                }
                items(rows, key = { it.id }) { row ->
                    val name = row.str(if (tokens) "name" else "provider_name")
                    ListItem(
                        content = { Text(name) },
                        supportingContent = {
                            Column {
                                if (tokens) {
                                    val scopes = row.optJSONArray("scopes") ?: JSONArray()
                                    Text((0 until scopes.length()).joinToString { tokenScopes[scopes.optString(it)] ?: scopes.optString(it) })
                                    val created = row.str("createdAt")
                                    if (created.isNotBlank()) Text(tr("생성  {1}", messageDate(created, true)))
                                    Text(if (row.optBoolean("expired")) tr("만료됨") else tr("만료  {1}", messageDate(row.str("expiresAt"), true)))
                                    if (row.str("lastUsedIp").isNotEmpty()) Text(tr("마지막 IP  {1}", row.str("lastUsedIp")))
                                    val last = row.str("lastUsedAt")
                                    if (last.isNotBlank()) Text(tr("마지막 사용  {1}", messageDate(last, true)))
                                    else Text(tr("사용한 적 없음"))
                                } else {
                                    Text(row.str("email").ifBlank { row.str("issuer") })
                                    val last = row.str("last_used_at")
                                    if (last.isNotBlank()) Text(tr("마지막 사용  {1}", messageDate(last, true)))
                                }
                            }
                        },
                        trailingContent = {
                            BarIcon(if (tokens) Icons.Outlined.Delete else Icons.Outlined.LinkOff,
                                if (tokens) tr("{1} 폐기", name) else tr("{1} 연결 해제", name), !busy) { removing = row }
                        }
                    )
                }
            }
        }
    }

    secret?.let { token ->
        AlertDialog(onDismissRequest = {}, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(tr("개인 API 토큰")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(tr("토큰은 지금 한 번만 표시됩니다. 복사한 뒤 안전하게 보관하세요."))
                    IdentitySecret(token, tr("토큰"))
                }
            },
            confirmButton = { TextButton({ secret = null }) { Text(tr("확인")) } })
    }
    removing?.let { row ->
        val name = row.str(if (tokens) "name" else "provider_name")
        AlertDialog(onDismissRequest = { removing = null },
            title = { Text(if (tokens) tr("토큰을 폐기할까요?") else tr("로그인 계정 연결을 해제할까요?")) },
            text = { Text(if (tokens) tr("{1} 토큰을 사용하는 모든 앱의 접근이 즉시 중단됩니다.", name)
                else tr("{1} 계정으로 더 이상 로그인할 수 없으며 이 제공업체로 발급한 API 토큰도 폐기될 수 있습니다.", name)) },
            confirmButton = {
                TextButton({
                    if (busy) return@TextButton
                    removing = null
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            api.request("DELETE", "$path/${encode(row.id)}")
                            revision++
                        } catch (e: CancellationException) { throw e }
                        catch (e: ApiError) {
                            if (tokens && tokenRevokeGone(e)) revision++ else error = e.userMessage()
                        }
                        catch (e: Exception) { error = e.userMessage() }
                        finally { busy = false }
                    }
                }) { Text(if (tokens) tr("폐기") else tr("연결 해제"), color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { TextButton({ removing = null }) { Text(tr("취소")) } })
    }
}
