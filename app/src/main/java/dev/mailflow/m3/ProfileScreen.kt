package dev.mailflow.m3

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.core.graphics.scale
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal enum class ProfilePage { DETAILS, PASSWORD, RECOVERY, TWO_FACTOR, TOKENS, IDENTITIES }

@Composable
fun ProfileScreen(mail: Mailbox, back: () -> Unit) {
    val requestedEntry = LocalSettingsEntry.current
    var pendingEntry by rememberSaveable { mutableStateOf(requestedEntry) }
    val hasPassword = mail.user.optBoolean("hasPassword", true)
    var page by retain(mail.api) {
        mutableStateOf(profileEntryPage(pendingEntry, mail.api.demo, hasPassword))
    }
    LaunchedEffect(Unit) {
        if (pendingEntry.isNotEmpty()) {
            page = profileEntryPage(pendingEntry, mail.api.demo, hasPassword)
            pendingEntry = ""
        }
    }
    val home = { page = null }
    val user = mail.user
    fun changed(message: String) {
        home()
        mail.show(message)
        mail.scope.launch {
            try {
                mail.user = (mail.api.request("GET", "/auth/me") as JSONObject).getJSONObject("user")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mail.show(e.userMessage()) }
        }
    }
    when (page) {
        ProfilePage.DETAILS -> ProfileDetails(mail, home) { changed(tr("프로필을 저장했습니다.")) }
        ProfilePage.PASSWORD -> PasswordEditor(mail.api, home) { changed(tr("비밀번호를 변경했습니다.")) }
        ProfilePage.RECOVERY -> RecoveryEditor(mail.api, mail.user.id, home) { changed(tr("복구 이메일을 저장했습니다.")) }
        ProfilePage.TWO_FACTOR -> TwoFactor(mail, home) { changed(tr("2단계 인증 설정을 변경했습니다.")) }
        ProfilePage.TOKENS -> IdentityTokens(mail, home)
        ProfilePage.IDENTITIES -> IdentityList(mail, home)
        null -> Scaffold(topBar = { DirectoryBar(tr("프로필 및 보안"), back) }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ProfileImage(user.str("avatar"), user.str("username"))
                    Spacer(Modifier.height(12.dp))
                    Text(user.str("displayName").ifBlank { user.str("username") }, style = MaterialTheme.typography.headlineSmall)
                    Text((mail.api as? HttpMailApi)?.origin ?: tr("체험 모드"), style = MaterialTheme.typography.bodyMedium)
                }
                if (!mail.api.demo) {
                    DirectoryAction(tr("프로필 수정"), Icons.Outlined.Person, description = user.str("username")) {
                        page = ProfilePage.DETAILS
                    }
                    HorizontalDivider()
                    if (user.optBoolean("hasPassword", true)) {
                        DirectoryAction(tr("비밀번호 변경"), Icons.Outlined.Lock) { page = ProfilePage.PASSWORD }
                    }
                    DirectoryAction(tr("복구 이메일"), Icons.Outlined.AlternateEmail) { page = ProfilePage.RECOVERY }
                    DirectoryAction(tr("2단계 인증"), Icons.Outlined.Security,
                        description = if (user.optBoolean("totpEnabled")) tr("인증 앱 사용 중") else tr("인증 앱 설정")) {
                        page = ProfilePage.TWO_FACTOR
                    }
                    DirectoryAction(tr("연결된 로그인 계정"), Icons.Outlined.Link) { page = ProfilePage.IDENTITIES }
                    DirectoryAction(tr("개인 API 토큰"), Icons.Outlined.Key) { page = ProfilePage.TOKENS }
                    HorizontalDivider()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        SessionLengthChoice(mail)
                    }
                    Text(tr("마지막으로 사용한 후 이 기간이 지나면 다시 로그인해야 합니다."),
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private enum class SessionSavePhase { IDLE, SAVING, SAVED, FAILED }

@Composable
internal fun SessionLengthChoice(mail: Mailbox, label: String = tr("로그인 유지 기간")) {
    val selectedDays = mail.prefs.optInt("sessionDays", 0)
    var target by remember(mail.api) { mutableStateOf<Int?>(null) }
    var phase by remember(mail.api) { mutableStateOf(SessionSavePhase.IDLE) }
    val pendingSession = mail.pendingPrefs?.has("sessionDays") == true
    val sessionFailed = m3NoticeShowPrefsError(pendingSession, mail.updatingPrefs, mail.api.demo)
    LaunchedEffect(target, mail.updatingPrefs, pendingSession, selectedDays) {
        val goal = target ?: return@LaunchedEffect
        when {
            mail.updatingPrefs -> phase = SessionSavePhase.SAVING
            pendingSession -> phase = SessionSavePhase.FAILED
            selectedDays == goal -> {
                phase = SessionSavePhase.SAVED
                target = null
            }
        }
    }
    val failed = phase == SessionSavePhase.FAILED || sessionFailed
    DirectoryChoice(
        label, selectedDays.toString(),
        sessionDayOptions(mail.prefs.optInt("sessionDaysDefault", 0)),
        enabled = !mail.updatingPrefs
    ) { value ->
        val days = value.toInt()
        if (days != selectedDays) {
            target = days
            phase = SessionSavePhase.SAVING
            mail.savePrefs(json("sessionDays" to days))
        }
    }
    when {
        failed -> {
            Text(tr("저장하지 못했습니다. 변경 내용은 유지됩니다. 다시 시도하세요."),
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            TextButton({
                target = mail.pendingPrefs?.takeIf { it.has("sessionDays") }
                    ?.optInt("sessionDays", selectedDays) ?: target
                phase = SessionSavePhase.SAVING
                mail.retryPrefs()
            }, enabled = !mail.updatingPrefs) {
                Text(tr("다시 시도"))
            }
        }
        phase == SessionSavePhase.SAVING || mail.updatingPrefs && target != null -> {
            Text(tr("저장 중…"), Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        phase == SessionSavePhase.SAVED -> {
            Text(tr("기간을 저장했습니다."), Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun profileBitmap(source: String): Bitmap? {
    if (!source.startsWith("data:image/") || source.length > 512 * 1024) return null
    return runCatching {
        val bytes = Base64.decode(source.substringAfter("base64,"), Base64.DEFAULT)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth !in 1..2048 || opts.outHeight !in 1..2048) null
        else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

@Composable
private fun ProfileImage(avatar: String, username: String) {
    val image = rememberProfilePhoto(avatar)
    if (image == null) {
        Surface(Modifier.size(88.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
            Box(contentAlignment = Alignment.Center) {
                Text(initial(username), style = MaterialTheme.typography.displaySmall)
            }
        }
    } else Image(image, tr("프로필 사진"), Modifier.size(88.dp).clip(CircleShape), contentScale = ContentScale.Crop)
}

private fun ContentResolver.avatarData(uri: Uri): String {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    fun stream() = checkNotNull(openInputStream(uri)) { tr("사진을 열 수 없습니다.") }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    stream().use { BitmapFactory.decodeStream(it, null, options) }
    val side = maxOf(options.outWidth, options.outHeight)
    require(side in 1..65536) { tr("지원하지 않는 사진입니다.") }
    while (side / options.inSampleSize.coerceAtLeast(1) > 768)
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    options.inJustDecodeBounds = false
    val bitmap = requireNotNull(stream().use { BitmapFactory.decodeStream(it, null, options) }) { tr("사진을 읽지 못했습니다.") }
    val orientation = runCatching { stream().use { ExifInterface(it) } }.getOrNull()
    val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
        Matrix().apply {
            if (orientation?.isFlipped == true) postScale(-1f, 1f)
            postRotate(orientation?.rotationDegrees?.toFloat() ?: 0f)
        }, true)
    val (width, height) = avatarSize(oriented.width, oriented.height)
    val output = ByteArrayOutputStream()
    check(oriented.scale(width, height).compress(Bitmap.CompressFormat.JPEG, 88, output))
    return "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
}

@Composable
private fun ProfileDetails(mail: Mailbox, back: () -> Unit, saved: () -> Unit) {
    val user = mail.user
    var name by retain(mail.api) { mutableStateOf(user.str("displayName")) }
    var avatar by retain(mail.api) { mutableStateOf(user.str("avatar")) }
    var imageError by remember { mutableStateOf("") }
    var processing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val select = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            processing = true
            imageError = ""
            try { avatar = withContext(Dispatchers.IO) { resolver.avatarData(uri) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { imageError = e.userMessage() }
            finally { processing = false }
        }
    }
    DirectoryEditor(tr("프로필 수정"), name != user.str("displayName") || avatar != user.str("avatar"), back, saved,
        save = {
            check(!processing) { tr("사진을 처리하고 있습니다.") }
            if (name != user.str("displayName")) {
                mail.api.request("PATCH", "/auth/profile", json("displayName" to name.trim()))
                mail.user = mail.user.with("displayName", name.trim())
            }
            if (avatar != user.str("avatar")) {
                if (avatar.isEmpty()) mail.api.request("DELETE", "/auth/avatar")
                else mail.api.request("POST", "/auth/avatar", json("avatar" to avatar))
                mail.user = mail.user.with("avatar", avatar)
            }
        }) { enabled ->
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ProfileImage(avatar, user.str("username")) }
        if (processing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (imageError.isNotBlank()) Text(imageError, color = MaterialTheme.colorScheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ select.launch("image/*") }, enabled = enabled && !processing) { Text(tr("사진 선택")) }
            if (avatar.isNotBlank()) TextButton({ avatar = "" }, enabled = enabled && !processing) { Text(tr("사진 삭제")) }
        }
        DirectoryField(tr("사용자 이름"), user.str("username"), false) {}
        DirectoryField(tr("표시 이름"), name, enabled) { if (it.length <= 100) name = it }
    }
}

internal fun passwordChange(current: String, password: String, repeat: String): JSONObject {
    require(current.isNotEmpty()) { tr("현재 비밀번호를 입력하세요.") }
    require(password.length >= 8 && password.toByteArray(Charsets.UTF_8).size <= 72) { tr("비밀번호는 8자 이상, 72바이트 이하여야 합니다.") }
    require(password == repeat) { tr("두 비밀번호가 일치하지 않습니다.") }
    return json("currentPassword" to current, "newPassword" to password)
}

@Composable
private fun PasswordEditor(api: MailApi, back: () -> Unit, saved: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    DirectoryEditor(tr("비밀번호 변경"), current.isNotEmpty() || next.isNotEmpty() || repeat.isNotEmpty(), back, saved,
        save = {
            try { api.request("POST", "/auth/change-password", passwordChange(current, next, repeat)) }
            catch (e: ApiError) {
                val message = passwordChangeErrorText(e)
                if (message != null) throw IllegalArgumentException(message)
                throw e
            }
        }) { enabled ->
        Text(tr("비밀번호를 변경하면 다른 모든 기기에서 로그아웃되며 신뢰하는 기기 설정이 해제됩니다."))
        DirectoryField(tr("현재 비밀번호"), current, enabled, keyboard = KeyboardType.Password) { current = it }
        DirectoryField(tr("새 비밀번호"), next, enabled, keyboard = KeyboardType.Password) { next = it }
        DirectoryField(tr("새 비밀번호 확인"), repeat, enabled, keyboard = KeyboardType.Password) { repeat = it }
        Text(tr("8자 이상, 최대 72바이트"), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun RecoveryEditor(api: MailApi, owner: String, back: () -> Unit, saved: () -> Unit) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var initialized by remember { mutableStateOf(false) }
    val url = "/auth/profile/recovery-email"
    LaunchedEffect(revision) {
        error = ""
        try {
            val next = api.request("GET", url) as JSONObject
            data = next
            // Only the first load fills the field. A reload after a refused confirmation updates
            // the reauth state without erasing what the user typed.
            if (!initialized) {
                address = next.str("email").orEmpty()
                initialized = true
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    val fetched = data
    val reauth = fetched?.str("reauth").orEmpty()
    val native = fetched != null && reauth in setOf("totp", "password")
    val emailChanged = fetched != null && address.trim() != fetched.str("email").orEmpty()
    DirectoryEditor(tr("복구 이메일"), emailChanged || confirmation.isNotEmpty(), back, saved,
        save = if (native) suspend {
            val email = address.trim()
            require(email.isEmpty() || email.matches(directoryAddress)) { tr("복구 이메일 주소를 확인하세요.") }
            val payload = recoveryEmailPayload(email, reauth, confirmation)
            try {
                api.request("PATCH", url, payload)
                Unit
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // A confirmation can be spent by a refused save; fetch the current requirement
                // again and require a fresh answer, as the web security form does.
                confirmation = ""
                revision++
                throw e
            }
        } else null,
        saveEnabled = native && recoveryChangeReady(reauth, emailChanged, confirmation)) { enabled ->
        if (fetched == null) {
            if (error.isNotEmpty()) {
                Text(error, color = MaterialTheme.colorScheme.error)
                TextButton({ revision++ }) { Text(tr("다시 시도")) }
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            if (error.isNotEmpty()) {
                Text(error, color = MaterialTheme.colorScheme.error)
                TextButton({ revision++ }) { Text(tr("다시 시도")) }
            }
            Text(tr("비밀번호 재설정 링크와 이메일 인증 코드를 받을 주소입니다. 주소를 지우고 저장하면 복구 이메일이 삭제됩니다."))
            DirectoryField(tr("복구 이메일"), address, enabled, keyboard = KeyboardType.Email) { address = it }
            if (native) IdentityConfirmation(fetched.str("reauth"), confirmation, enabled) { confirmation = it }
            else IdentityBrowser(api, owner, tr("본인 확인 후 변경"))
        }
    }
}

@Composable
private fun TwoFactor(mail: Mailbox, back: () -> Unit, saved: () -> Unit) {
    val active = mail.user.optBoolean("totpEnabled")
    var confirm by remember { mutableStateOf("") }
    var setup by remember { mutableStateOf<JSONObject?>(null) }
    var dialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var setupAttempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val close = {
        if (!busy) {
            if (!active && setup != null) mail.scope.launch { runCatching { mail.api.request("POST", "/totp/cancel") } }
            dialog = false
            setup = null
            confirm = ""
            error = ""
        }
    }
    Scaffold(topBar = { DirectoryBar(tr("2단계 인증"), back) }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (active) tr("인증 앱이 연결되어 있습니다.") else tr("로그인 시 인증 앱에서 생성한 일회용 코드를 사용합니다."))
            if (active && !mail.user.optBoolean("hasPassword")) {
                Text(tr("통합 로그인 계정은 관리자에게 인증 해제를 요청하세요."))
            } else FilledTonalButton({ dialog = true }) { Text(if (active) tr("인증 앱 해제") else tr("인증 앱 연결")) }
        }
    }
    if (!dialog) return
    LaunchedEffect(setupAttempt) {
        if (!active) {
            busy = true
            error = ""
            try { setup = mail.api.request("GET", "/totp/setup") as JSONObject }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = close,
        title = { Text(if (active) tr("인증 앱 해제") else tr("인증 앱 연결")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (active) {
                    Text(tr("이 인증 앱으로 확인한 개인 API 토큰도 폐기됩니다."))
                    DirectoryField(tr("비밀번호"), confirm, !busy, keyboard = KeyboardType.Password) { confirm = it }
                } else setup?.let { info ->
                    Text(tr("인증 앱으로 QR 코드를 스캔하거나 아래 키를 입력한 뒤 6자리 코드를 확인하세요."))
                    remember(info) { profileBitmap(info.str("qrCode")) }?.let {
                        Image(it.asImageBitmap(), tr("인증 앱 QR 코드"), Modifier.size(180.dp).align(Alignment.CenterHorizontally))
                    }
                    IdentitySecret(info.str("secret"), tr("설정 키"))
                    DirectoryField(tr("인증 코드"), confirm, !busy, keyboard = KeyboardType.NumberPassword) {
                        if (it.length <= 6 && it.all { ch -> ch in '0'..'9' }) confirm = it
                    }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            if (!active && setup == null) {
                TextButton({
                    if (!busy) {
                        error = ""
                        setupAttempt++
                    }
                }, enabled = !busy && error.isNotBlank()) {
                    Text(if (error.isNotBlank()) tr("다시 시도") else tr("연결"))
                }
            } else TextButton({
                if (busy) return@TextButton
                busy = true
                error = ""
                scope.launch {
                    try {
                        if (active) mail.api.request("POST", "/totp/disable", json("password" to confirm))
                        else mail.api.request("POST", "/totp/enable", json("code" to confirm))
                        mail.user = mail.user.with("totpEnabled", !active)
                        saved()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        error = e.userMessage()
                        confirm = ""
                    }
                    finally { busy = false }
                }
            }, enabled = !busy && if (active) confirm.isNotEmpty() else confirm.length == 6) {
                Text(if (active) tr("해제") else tr("연결"))
            }
        }, dismissButton = { TextButton(close, enabled = !busy) { Text(tr("취소")) } })
}
