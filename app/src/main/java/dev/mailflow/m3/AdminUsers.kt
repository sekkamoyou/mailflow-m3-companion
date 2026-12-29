package dev.mailflow.m3

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

internal val adminEmailPattern = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")

internal fun adminPasswordValid(value: String, confirmation: String) =
    value == confirmation && value.length >= 8 && value.toByteArray().size <= 72

// Compare the same normalized values userChanges() sends, so whitespace or case-only edits
// do not enable a save button that would send no changes at all.
internal fun adminUserDirty(
    current: JSONObject, name: String, recovery: String, admin: Boolean, ai: Boolean
): Boolean {
    val username = name.lowercase().trim()
    val email = recovery.trim().lowercase()
    return username != current.str("username").trim().lowercase() ||
        email != current.str("recoveryEmail").trim().lowercase() ||
        admin != current.optBoolean("isAdmin") ||
        ai != current.optBoolean("aiEnabled")
}

internal fun adminUserErrorText(error: Throwable): String {
    val raw = (error as? ApiError)?.details?.str("error").orEmpty().ifBlank { error.message.orEmpty() }
    return when (raw) {
        "Username already taken" -> tr("이미 사용 중인 사용자 이름입니다.")
        "Invalid email address" -> tr("올바른 이메일 주소가 아닙니다.")
        "Password must be at most 72 bytes" -> tr("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.")
        "Password must be at least 8 characters" -> tr("비밀번호는 8자 이상이어야 합니다.")
        "Cannot remove your own admin status" -> tr("자신의 관리자 권한을 해제할 수 없습니다.")
        "Cannot delete your own account" -> tr("자신의 계정은 삭제할 수 없습니다.")
        "This is the user's only way to sign in. Set a password for them first, with password sign-in turned on." ->
            tr("이 계정의 유일한 로그인 방법입니다. 비밀번호 로그인을 켠 상태에서 먼저 비밀번호를 설정하세요.")
        else -> error.userMessage()
    }
}

internal fun adminAvatarBytes(value: String): ByteArray? {
    if (value.length > 700_000) return null
    val match = Regex("""^data:image/(?:jpeg|png|webp|gif);base64,([A-Za-z0-9+/=]+)$""").matchEntire(value) ?: return null
    return runCatching { Base64.decode(match.groupValues[1], Base64.DEFAULT) }.getOrNull()
}

@Composable
private fun AdminAvatar(value: String, name: String) {
    val bitmap = remember(value) {
        adminAvatarBytes(value)?.let { bytes -> runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }
    }
    Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

internal fun adminRelativeTime(iso: String, now: Instant = Instant.now()): String {
    val then = runCatching { Instant.parse(iso) }.getOrNull() ?: return ""
    val seconds = Duration.between(then, now).seconds.coerceAtLeast(0)
    return when {
        seconds < 60 -> tr("방금 전")
        seconds < 3600 -> tr("{1}분 전", seconds / 60)
        seconds < 86400 -> tr("{1}시간 전", seconds / 3600)
        seconds < 30L * 86400 -> tr("{1}일 전", seconds / 86400)
        seconds < 365L * 86400 -> tr("{1}개월 전", seconds / (30L * 86400))
        else -> tr("{1}년 전", seconds / (365L * 86400))
    }
}

internal fun adminLastSeenText(iso: String, now: Instant = Instant.now()): String {
    if (iso.isBlank()) return tr("접속 이력 없음")
    val relative = adminRelativeTime(iso, now)
    val exact = messageDate(iso, true)
    return if (relative.isNotEmpty() && exact.isNotEmpty()) tr("최근 접속 {1} · {2}", relative, exact)
        else tr("최근 접속 {1}", exact.ifBlank { iso })
}

internal fun adminIdentityUsageText(iso: String, now: Instant = Instant.now()): String {
    if (iso.isBlank()) return tr("아직 로그인에 사용하지 않음")
    val relative = adminRelativeTime(iso, now)
    val exact = messageDate(iso, true)
    return if (relative.isNotEmpty() && exact.isNotEmpty()) tr("마지막 사용 {1} · {2}", relative, exact)
        else tr("마지막 사용 {1}", exact.ifBlank { iso })
}

internal fun adminInviteIsPending(item: JSONObject, now: Instant = Instant.now()): Boolean =
    item.str("used_at").isEmpty() &&
        runCatching { Instant.parse(item.str("expires_at")).isAfter(now) }.getOrDefault(false)

internal fun adminInviteLink(origin: String, token: String): String =
    "${origin.trimEnd('/')}/register?invite=${encode(token)}"

internal fun userChanges(
    current: JSONObject, ownId: String, name: String, recovery: String, admin: Boolean, ai: Boolean
): JSONObject {
    require(current.id.isNotBlank() && ownId.isNotBlank())
    val username = name.lowercase().trim()
    require(username.length in 1..120 && username.none { it.code < 32 || it.code == 127 }) { tr("사용자 이름을 확인하세요.") }
    val email = recovery.trim().lowercase()
    require(email.isEmpty() || adminEmailPattern.matches(email)) { tr("복구 이메일 주소를 확인하세요.") }
    require(current.id != ownId || admin) { tr("자신의 관리자 권한을 해제할 수 없습니다.") }
    return JSONObject().apply {
        if (username != current.str("username").trim().lowercase()) put("username", username)
        if (email != current.str("recoveryEmail").trim().lowercase()) put("recoveryEmail", email)
        if (admin != current.optBoolean("isAdmin")) put("isAdmin", admin)
        if (ai != current.optBoolean("aiEnabled")) put("aiEnabled", ai)
    }
}

@Composable
private fun AdminRecords(
    api: MailApi, actions: AdminActions, endpoint: String, keyName: String,
    loadMore: Boolean = true,
    row: @Composable (JSONObject) -> Unit
) {
    AdminLoad(actions, { api.getAdmin("/admin/$endpoint?limit=100&offset=0") }) { data ->
        val initial = remember(data) { data.optJSONArray(keyName)?.objects().orEmpty() }
        var items by remember { mutableStateOf(initial) }
        var total by remember { mutableIntStateOf(data.optInt("total", initial.size)) }
        var loadingMore by remember { mutableStateOf(false) }
        var moreError by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        if (items.isEmpty()) AdminNote(tr("표시할 항목이 없습니다."))
        items.forEach { row(it) }
        if (loadMore && items.size < total) {
            if (moreError.isNotBlank()) AdminNote(moreError, true)
            OutlinedButton({
                if (loadingMore) return@OutlinedButton
                loadingMore = true
                moreError = ""
                scope.launch {
                    try {
                        val next = api.getAdmin("/admin/$endpoint?limit=100&offset=${items.size}")
                        val more = next.optJSONArray(keyName)?.objects().orEmpty()
                        items = items + more
                        total = next.optInt("total", total)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        moreError = e.userMessage()
                    } finally {
                        loadingMore = false
                    }
                }
            }, enabled = !loadingMore && !actions.busy) {
                Text(if (loadingMore) tr("불러오는 중…") else tr("더 보기 ({1}/{2})", items.size, total))
            }
        }
    }
}

@Composable
private fun AdminUserRow(user: JSONObject, self: Boolean, onClick: () -> Unit) {
    val username = user.str("username")
    val badges = listOfNotNull(
        tr("관리자").takeIf { user.optBoolean("isAdmin") },
        tr("2단계 인증").takeIf { user.optBoolean("totpEnabled") },
        "AI".takeIf { user.optBoolean("aiEnabled") },
        tr("본인").takeIf { self }
    )
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AdminAvatar(user.str("avatar"), username)
            Column(Modifier.weight(1f)) {
                Text(username, style = MaterialTheme.typography.titleMedium)
                if (badges.isNotEmpty()) AdminNote(badges.joinToString(" · "))
                val joined = messageDate(user.str("created_at"), true)
                if (joined.isNotEmpty()) AdminNote(tr("가입일 {1}", joined))
                AdminNote(adminLastSeenText(user.str("lastSeenAt")))
            }
        }
    }
}

@Composable
internal fun AdminUsers(mail: Mailbox, back: () -> Unit) {
    var target by remember { mutableStateOf<JSONObject?>(null) }
    val current = target
    if (current != null) {
        UserEditor(mail, current) { target = null }
        return
    }
    val actions = rememberAdminActions()
    AdminFrame(tr("사용자"), back, actions) {
        Button({ target = JSONObject() }) { Text(tr("사용자 추가")) }
        AdminRecords(mail.api, actions, "users", "users") { user ->
            AdminUserRow(user, user.id == mail.user.id) { target = user }
        }
    }
}

@Composable
private fun UserEditor(mail: Mailbox, target: JSONObject, back: () -> Unit) {
    val actions = rememberAdminActions()
    val api = mail.api
    val creating = target.id.isEmpty()
    val self = target.id == mail.user.id
    val path = "/admin/users/${encode(target.id)}"
    var saved by remember(target) { mutableStateOf(JSONObject(target.toString())) }
    val old = saved.str("username")
    var username by remember { mutableStateOf(old) }
    var recovery by remember { mutableStateOf(saved.str("recoveryEmail")) }
    var admin by remember { mutableStateOf(saved.optBoolean("isAdmin")) }
    var ai by remember { mutableStateOf(saved.optBoolean("aiEnabled")) }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val enabled = !actions.busy
    val dirtyInfo = adminUserDirty(saved, username, recovery, admin, ai)
    val passwordTouched = password.isNotEmpty() || confirmation.isNotEmpty()
    val validPassword = adminPasswordValid(password, confirmation)
    val passwordOk = !passwordTouched || validPassword
    val canSubmit = if (creating) enabled && validPassword && username.isNotBlank()
        else enabled && username.isNotBlank() && passwordOk && (dirtyInfo || passwordTouched)
    val saveLabel = when {
        creating -> tr("사용자 추가")
        dirtyInfo && passwordTouched -> tr("정보 및 비밀번호 저장")
        dirtyInfo -> tr("변경 사항 저장")
        else -> tr("비밀번호 재설정")
    }
    AdminFrame(if (creating) tr("사용자 추가") else tr("{1} 편집", old), back, actions,
        dirty = dirtyInfo || passwordTouched) {
        if (!creating) {
            val joined = messageDate(saved.str("created_at"), true)
            if (joined.isNotEmpty()) AdminNote(tr("가입일 {1}", joined))
            if (self) AdminNote(tr("현재 로그인한 관리자입니다."))
        }
        AdminField(tr("사용자 이름"), username, enabled) { username = it.take(120) }
        AdminNote(tr("MailFlow에 로그인할 때 사용합니다."))
        if (!creating) {
            AdminField(tr("복구 이메일"), recovery, enabled, KeyboardType.Email) { recovery = it }
            AdminNote(tr("\"비밀번호를 잊으셨나요?\" 링크를 받습니다. 비워 두면 삭제됩니다."))
            AdminSwitch(tr("관리자 권한"), admin, !self && enabled) { admin = it }
            AdminSwitch(tr("AI 사용 허용"), ai, enabled) { ai = it }
            HorizontalDivider()
        }
        AdminHeading(if (creating) tr("초기 비밀번호") else tr("비밀번호 재설정"))
        AdminNote(tr("8자 이상, UTF-8 기준 72바이트 이하로 입력하세요."))
        AdminNote(if (self) {
            tr("비워 두면 현재 비밀번호가 유지됩니다. 다른 기기에서는 로그아웃되고 이 기기는 로그인 상태로 유지됩니다. 내 API 토큰도 함께 삭제됩니다.")
        } else {
            tr("비워 두면 현재 비밀번호가 유지됩니다. 새 비밀번호를 저장하면 모든 기기에서 로그아웃됩니다. 해당 사용자의 API 토큰도 함께 삭제됩니다.")
        })
        AdminPasswordField(tr("새 비밀번호"), password, enabled) { password = it }
        AdminPasswordField(tr("새 비밀번호 확인"), confirmation, enabled) { confirmation = it }
        if (password.isNotEmpty() && password.length < 8) AdminNote(tr("비밀번호는 8자 이상이어야 합니다."), true)
        if (password.isNotEmpty() && password.toByteArray().size > 72) AdminNote(tr("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다."), true)
        if (confirmation.isNotBlank() && confirmation != password) AdminNote(tr("비밀번호가 일치하지 않습니다."), true)
        if (!creating && dirtyInfo) AdminNote(tr("저장하면 계정 정보와 비밀번호를 한 번에 적용합니다."))
        Button({
            val label = saveLabel
            val both = dirtyInfo && passwordTouched
            val detail = when {
                creating -> tr("{1} 사용자를 일반 계정으로 추가합니다.", username.trim())
                both -> tr("{1} 계정의 정보와 비밀번호를 함께 변경합니다. 비밀번호를 변경하면 다른 세션, 신뢰 기기와 API 토큰이 폐기되고 비밀번호 로그인을 사용하는 서버에서는 연결된 통합 로그인 계정도 해제됩니다.", old)
                dirtyInfo -> tr("{1} 계정의 로그인 정보와 권한에 변경 사항을 적용합니다.", old)
                else -> tr("{1} 계정의 다른 세션, 신뢰 기기와 API 토큰을 폐기합니다. 비밀번호 로그인을 사용하는 서버에서는 연결된 통합 로그인 계정도 해제됩니다.", old)
            }
            actions.confirm(label, detail, destructive = !creating && passwordTouched) {
                if (creating) {
                    try {
                        api.request("POST", "/admin/users", json("username" to username.trim(), "password" to password))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw IllegalArgumentException(adminUserErrorText(e))
                    }
                    password = ""
                    confirmation = ""
                    mail.show(tr("사용자를 추가했습니다."))
                    back()
                    return@confirm
                }
                var infoSaved = false
                var passwordSaved = false
                if (dirtyInfo) {
                    val changes = userChanges(saved, mail.user.id, username, recovery, admin, ai)
                    if (changes.length() > 0) {
                        try {
                            api.request("PATCH", path, changes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            throw IllegalArgumentException(adminUserErrorText(e))
                        }
                        if (self && changes.has("username")) mail.user = mail.user.with("username", changes.str("username"))
                        val updated = JSONObject(saved.toString())
                        changes.keys().forEach { updated.put(it, changes.get(it)) }
                        saved = updated
                        username = updated.str("username")
                        recovery = updated.str("recoveryEmail")
                        admin = updated.optBoolean("isAdmin")
                        ai = updated.optBoolean("aiEnabled")
                        infoSaved = true
                    }
                }
                if (passwordTouched) {
                    try {
                        api.request("POST", "$path/password", json("password" to password))
                        passwordSaved = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (infoSaved) mail.show(tr("사용자 정보를 저장했습니다."))
                        throw IllegalArgumentException(tr("사용자 정보는 저장했지만 비밀번호를 변경하지 못했습니다. {1}", adminUserErrorText(e)))
                    }
                }
                password = ""
                confirmation = ""
                mail.show(when {
                    infoSaved && passwordSaved -> tr("사용자 정보와 비밀번호를 저장했습니다.")
                    infoSaved -> tr("사용자 정보를 저장했습니다.")
                    else -> tr("비밀번호를 재설정했습니다.")
                })
                back()
            }
        }, enabled = canSubmit) { Text(saveLabel) }

        if (!creating) {
            val available = enabled && !dirtyInfo && !passwordTouched
            AdminHeading(tr("연결된 통합 로그인 계정"))
            AdminLoad(actions, { api.getAdmin("$path/identities") }) { data ->
                val identities = data.getJSONArray("identities").objects()
                if (identities.isEmpty()) AdminNote(tr("연결된 계정이 없습니다."))
                else AdminNote(tr("비밀번호 로그인이 켜져 있는 동안 새 비밀번호를 설정하면 아래의 SSO 계정 연결도 해제됩니다."))
                identities.forEach { identity ->
                    val provider = identity.str("provider_name")
                    val email = identity.str("email").ifBlank { identity.str("issuer") }
                    Text(provider, style = MaterialTheme.typography.titleMedium)
                    AdminNote(email)
                    AdminNote(adminIdentityUsageText(identity.str("last_used_at")))
                    AdminDelete(tr("연결 해제"), available) {
                        actions.confirm(tr("연결 해제"), tr("{1} 계정에서 {2} 계정({3})을 해제합니다. 다른 로그인 세션과 해당 제공업체의 API 토큰이 종료될 수 있습니다.", old, provider, email), true) {
                            try {
                                api.request("DELETE", "$path/identities/${encode(identity.id)}")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                throw IllegalArgumentException(adminUserErrorText(e))
                            }
                            actions.reload()
                        }
                    }
                }
                if (identities.isNotEmpty()) AdminNote(tr("이 사용자가 로그인에 사용할 수 있는 로그인 제공자 계정입니다. 사용자가 모르는 계정은 연결을 해제하세요. 모든 기기에서 로그아웃도 됩니다."))
            }
            if (!self) {
                HorizontalDivider()
                if (saved.optBoolean("totpEnabled")) {
                    AdminDelete(tr("2단계 인증 해제"), available) {
                        actions.confirm(tr("2단계 인증 해제"), tr("{1} 사용자의 인증 앱 연결을 해제하고 모든 API 토큰을 폐기합니다.", old), true) {
                            api.request("POST", "$path/totp/disable")
                            mail.show(tr("2단계 인증을 해제했습니다."))
                            back()
                        }
                    }
                }
                AdminDelete(tr("사용자 삭제"), available) {
                    actions.confirm(tr("사용자 삭제"), tr("{1} 계정과 서버에 저장된 이 사용자의 메일, 예약 메일, 연락처, 설정을 영구 삭제합니다.", old), true) {
                        api.request("DELETE", path)
                        mail.show(tr("사용자를 삭제했습니다."))
                        back()
                    }
                }
            }
        }
    }
}

@Composable
internal fun AdminInvites(api: MailApi, back: () -> Unit) {
    val actions = rememberAdminActions()
    var email by remember { mutableStateOf("") }
    var invitation by remember { mutableStateOf("") }
    AdminFrame(tr("초대"), back, actions) {
        AdminField(tr("초대할 이메일"), email, !actions.busy, KeyboardType.Email) { email = it }
        Button({
            actions.confirm(tr("초대 만들기"), tr("7일간 유효한 가입 링크를 만듭니다. 시스템 메일이 설정된 경우 {1} 주소로 초대장을 보냅니다.", email.trim())) {
                val result = api.request("POST", "/admin/invites", json("email" to email.trim())) as JSONObject
                invitation = result.str("inviteUrl")
                actions.notice = if (result.optBoolean("emailSent")) tr("초대 메일을 보냈습니다.")
                    else tr("링크를 만들었습니다. 메일은 발송되지 않았습니다. ") + result.str("emailError")
                email = ""
                actions.reload()
            }
        }, enabled = !actions.busy && adminEmailPattern.matches(email.trim())) { Text(tr("초대 만들기")) }
        AdminLoad(actions, { api.getAdmin("/admin/invites?limit=100&offset=0") }) { data ->
            val initial = remember(data) { data.optJSONArray("invites")?.objects().orEmpty() }
            var items by remember { mutableStateOf(initial) }
            var total by remember { mutableIntStateOf(data.optInt("total", initial.size)) }
            var loadingMore by remember { mutableStateOf(false) }
            var moreError by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()
            val now = Instant.now()
            val pending = items.filter { adminInviteIsPending(it, now) }
            val history = items.filterNot { adminInviteIsPending(it, now) }
            val origin = (api as? HttpMailApi)?.origin.orEmpty()
            if (items.isEmpty()) AdminNote(tr("표시할 항목이 없습니다."))
            if (pending.isNotEmpty()) {
                AdminHeading(tr("대기 중인 초대"))
                pending.forEach { item ->
                    val address = item.str("email")
                    Text(address, style = MaterialTheme.typography.titleMedium)
                    AdminNote(tr("만료 예정 · {1}", messageDate(item.str("expires_at"), true)))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val token = item.str("token")
                        if (origin.isNotBlank() && token.isNotBlank()) {
                            AdminCopyButton(adminInviteLink(origin, token), tr("링크 복사"), !actions.busy)
                        }
                        AdminDelete(tr("초대 취소"), !actions.busy) {
                            actions.confirm(tr("초대 삭제"), tr("{1} 주소의 초대를 취소합니다. 가입 링크가 더 이상 유효하지 않습니다.", address), true) {
                                api.request("DELETE", "/admin/invites/${encode(item.id)}")
                                actions.reload()
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (history.isNotEmpty()) {
                AdminHeading(tr("사용·만료된 초대"))
                history.forEach { item ->
                    val address = item.str("email")
                    val usedAt = item.str("used_at")
                    Text(address, style = MaterialTheme.typography.titleMedium)
                    AdminNote(if (usedAt.isNotEmpty()) {
                        tr("가입 완료 · {1} · {2}", item.str("used_by_username").ifBlank { tr("알 수 없음") }, messageDate(usedAt, true))
                    } else {
                        tr("만료됨 · {1}", messageDate(item.str("expires_at"), true))
                    })
                    AdminDelete(tr("기록 삭제"), !actions.busy) {
                        actions.confirm(tr("초대 기록 삭제"), tr("{1} 주소의 초대 기록을 삭제합니다.", address), true) {
                            api.request("DELETE", "/admin/invites/${encode(item.id)}")
                            actions.reload()
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (items.size < total) {
                if (moreError.isNotBlank()) AdminNote(moreError, true)
                OutlinedButton({
                    if (loadingMore) return@OutlinedButton
                    loadingMore = true
                    moreError = ""
                    scope.launch {
                        try {
                            val next = api.getAdmin("/admin/invites?limit=100&offset=${items.size}")
                            val more = next.optJSONArray("invites")?.objects().orEmpty()
                            items = items + more
                            total = next.optInt("total", total)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            moreError = e.userMessage()
                        } finally {
                            loadingMore = false
                        }
                    }
                }, enabled = !loadingMore && !actions.busy) {
                    Text(if (loadingMore) tr("불러오는 중…") else tr("더 보기 ({1}/{2})", items.size, total))
                }
            }
        }
    }
    if (invitation.isNotEmpty()) AlertDialog(
        onDismissRequest = { invitation = "" },
        title = { Text(tr("가입 링크")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AdminNote(tr("이 링크로 가입할 수 있습니다. 초대를 받은 사람에게만 전달하세요."))
                SelectionContainer { Text(invitation) }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AdminCopyButton(invitation, tr("복사"))
                TextButton({ invitation = "" }) { Text(tr("닫기")) }
            }
        }
    )
}

internal val adminEventNames get() = mapOf(
    "login_success" to tr("로그인"), "login_fail" to tr("로그인 실패"), "logout" to tr("로그아웃"),
    "totp_success" to tr("2단계 인증"), "totp_fail" to tr("2단계 인증 실패"),
    "sso_login" to tr("통합 로그인"),
    "admin_password_set" to tr("비밀번호 재설정"), "admin_user_create" to tr("사용자 추가"),
    "password_changed" to tr("비밀번호 변경"), "password_change_fail" to tr("비밀번호 변경 실패"),
    "admin_user_update" to tr("사용자 설정 변경"), "admin_totp_disable" to tr("2단계 인증 해제"),
    "admin_user_delete" to tr("사용자 삭제"), "identity_linked" to tr("통합 로그인 연결"),
    "identity_unlinked" to tr("통합 로그인 연결 해제"),
    "api_token_created" to tr("API 토큰 생성"), "api_token_revoked" to tr("API 토큰 폐기"),
    "api_token_auth_fail" to tr("API 토큰 인증 실패"), "admin_sign_in_code" to tr("로그인 코드 발급"),
    "sso_match_refused" to tr("SSO 로그인 거부됨: 사용자 이름이 확인되지 않음"),
    "admin_username_confirm" to tr("SSO용 사용자 이름 확인됨"),
    "android_login" to tr("Android 로그인"), "carddav_auth_fail" to tr("CardDAV 인증 실패")
)

internal fun adminEventLabel(type: String): String = adminEventNames[type] ?: type

@Composable
internal fun AdminEvents(api: MailApi, back: () -> Unit) {
    val actions = rememberAdminActions()
    AdminFrame(tr("보안 기록"), back, actions) {
        OutlinedButton(actions::reload) { Text(tr("새로고침")) }
        AdminRecords(api, actions, "auth-events", "events", loadMore = false) { event ->
            val type = event.str("event_type")
            val success = event.optBoolean("success")
            val name = event.str("username").ifBlank { tr("사용자 미확인") }
            Text("${adminEventLabel(type)} · $name", style = MaterialTheme.typography.titleSmall,
                color = if (success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            val actor = event.str("actor_username")
            if (actor.isNotBlank()) AdminNote(tr("처리자 {1}", actor))
            AdminNote("${if (success) tr("성공") else tr("실패")} · ${messageDate(event.str("created_at"), true)} · ${event.str("ip")}")
            HorizontalDivider()
        }
    }
}
