@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import java.net.URI

@Composable
fun SignInScreen(vm: MailViewModel) {
    val stage = vm.stage
    val login = stage == SignIn.LOGIN
    val register = stage == SignIn.REGISTER
    val credentials = login || register
    val locked = stage == SignIn.LOCKED
    val secret = remember(stage, vm.server) { TextFieldState() }
    var invite by remember(stage, vm.server) {
        mutableStateOf(if (stage == SignIn.REGISTER) vm.verifiedInvite?.token.orEmpty() else "")
    }
    var visible by remember(stage, vm.server) { mutableStateOf(false) }
    var recovery by remember(stage) { mutableStateOf(false) }
    LaunchedEffect(vm.verifiedInvite, stage) {
        val verified = vm.verifiedInvite
        if (stage == SignIn.REGISTER && verified != null &&
            runCatching { authToken(verified.origin, invite, AuthLink.INVITE) }.getOrNull() != verified.token) {
            invite = verified.token
        }
    }
    LaunchedEffect(vm.authEntry) { if (vm.authEntry != null) recovery = false }
    val policy = vm.policy
    val ssoOnly = credentials && policy?.ssoOnly == true
    val inviteRequired = register && policy?.registrationOpen == false
    val confirmed = vm.verifiedInvite?.takeIf { candidate ->
        register && invite.isNotBlank() &&
            runCatching { authToken(candidate.origin, invite, AuthLink.INVITE) }.getOrNull() == candidate.token
    }
    val valid = !vm.busy && !ssoOnly && secret.text.isNotBlank() &&
        (!credentials || vm.server.isNotBlank() && vm.username.isNotBlank()) &&
        (!register || (!inviteRequired && invite.isBlank()) || confirmed != null)
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val logoutTarget = vm.logoutUrl
    LaunchedEffect(logoutTarget) {
        if (logoutTarget != null) {
            vm.consumedLogoutUrl()
            try { openMailBrowser(context, logoutTarget) }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                vm.authError = tr("제공자 로그아웃 페이지를 열지 못했습니다. 브라우저에서 제공자 로그아웃을 마무리하세요.")
            }
        }
    }
    var afterPermission by remember(vm) { mutableStateOf<(() -> Unit)?>(null) }
    val localPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val proceed = afterPermission
        afterPermission = null
        if (granted) proceed?.invoke()
        else vm.authError = tr("로컬 서버에 연결하려면 기기 설정에서 로컬 네트워크 접근을 허용하세요.")
    }
    fun withPermission(proceed: () -> Unit) {
        if (afterPermission != null || vm.busy) return
        val host = runCatching { URI(serverOrigin(vm.server)).host }.getOrNull().orEmpty()
        val local = host.endsWith(".local") ||
            host.matches(Regex("""(?:192\.168|169\.254|10\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}""")) ||
            host.matches(Regex("""\[(?:f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):.+]"""))
        if (Build.VERSION.SDK_INT >= 37 && credentials && local &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            afterPermission = proceed
            localPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else proceed()
    }
    fun submit() {
        if (!valid) return
        focus.clearFocus()
        withPermission { vm.signIn(secret.text.toString(), invite) }
    }
    fun browser(provider: String? = null) {
        focus.clearFocus()
        withPermission { vm.startBrowserLogin(provider) { openMailBrowser(context, it) } }
    }
    fun checkPolicy(refresh: Boolean = false) {
        if (vm.server.isNotBlank() && (refresh || policy == null && !vm.policyLoading)) {
            withPermission { vm.checkServer(refresh) }
        }
    }
    LaunchedEffect(stage) {
        if (credentials && vm.server.isNotBlank()) checkPolicy()
    }

    val action = when (stage) {
        SignIn.LOGIN -> tr("로그인")
        SignIn.REGISTER -> tr("가입하기")
        SignIn.TOTP, SignIn.EMAIL -> tr("인증하기")
        SignIn.ENROLL -> tr("인증 앱 등록")
        SignIn.LOCKED -> tr("잠금 해제")
        SignIn.RESTORE -> tr("다시 시도")
    }
    BackHandler(!login && !locked && stage != SignIn.RESTORE) { if (!vm.busy) vm.reset() }
    if (recovery && vm.authEntry == null && vm.authReset == null) {
        RecoveryDialog(vm, ::withPermission) { recovery = false }
    }
    if (vm.authEntry != null) AuthEntryConfirmDialog(vm)
    if (vm.authReset != null) AuthResetEntryDialog(vm)
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        if (stage == SignIn.RESTORE && vm.busy) {
            LoadingIndicator()
            return@Box
        }
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(shape = MaterialShapes.Cookie12Sided.toShape(), color = MaterialTheme.colorScheme.primary) {
                Icon(if (locked) Icons.Outlined.Lock else Icons.Filled.Email, null, Modifier.padding(24.dp).size(44.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text(when {
                login -> policy?.displayName?.ifBlank { null } ?: "MailFlow M3"
                register -> tr("회원가입")
                locked -> tr("화면 잠금")
                stage == SignIn.RESTORE -> tr("서버 연결")
                else -> tr("2단계 인증")
            }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(when (stage) {
                SignIn.LOGIN -> if (ssoOnly) tr("이 서버에서는 통합 로그인만 사용할 수 있습니다.") else tr("사용 중인 MailFlow 서버에 로그인하세요.")
                SignIn.REGISTER -> tr("MailFlow 서버에 새 사용자를 등록하세요.")
                SignIn.EMAIL -> tr("{1} 주소로 전송한 인증 코드를 입력하세요.", vm.hint)
                SignIn.TOTP -> tr("인증 앱의 6자리 코드를 입력하세요.")
                SignIn.ENROLL -> tr("다음 키를 인증 앱에 등록한 뒤 코드를 입력하세요.")
                SignIn.LOCKED -> tr("{1} 계정의 PIN을 입력하세요.", vm.username)
                SignIn.RESTORE -> vm.server
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center)
            if (stage == SignIn.ENROLL) {
                rememberProfilePhoto(vm.enrollmentQr)?.let {
                    Image(it, tr("인증 앱 QR 코드"), Modifier.padding(top = 16.dp).size(180.dp))
                }
                IdentitySecret(vm.hint, tr("설정 키"))
            }
            Spacer(Modifier.height(28.dp))
            val field = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            if (credentials) {
                OutlinedTextField(vm.server, vm::editServer, field, enabled = !vm.busy, singleLine = true,
                    label = { Text(tr("서버 주소")) }, placeholder = { Text("https://mail.example.com") },
                    leadingIcon = { Icon(Icons.Outlined.Language, null) },
                    trailingIcon = {
                        if (vm.policyLoading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else IconButton({ checkPolicy(true) }, enabled = !vm.busy && vm.server.isNotBlank()) {
                            Icon(Icons.Outlined.Sync, tr("서버 로그인 설정 확인"))
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    shape = MaterialTheme.shapes.medium)
                if (vm.policyError.isNotBlank()) Text(vm.policyError, field,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (credentials && !ssoOnly) {
                OutlinedTextField(vm.username, { vm.username = it }, field.onFocusChanged { if (it.isFocused) checkPolicy() },
                    enabled = !vm.busy, singleLine = true,
                    label = { Text(tr("사용자 이름")) }, leadingIcon = { Icon(Icons.Outlined.Person, null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    shape = MaterialTheme.shapes.medium)
            }
            if (stage != SignIn.RESTORE && !ssoOnly) {
                OutlinedSecureTextField(secret, field, enabled = !vm.busy,
                    label = { Text(if (credentials) tr("비밀번호") else if (locked) "PIN" else tr("인증 코드")) },
                    leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                    textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton({ visible = !visible }) {
                            Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                if (visible) tr("입력 내용 숨기기") else tr("입력 내용 표시"))
                        }
                    },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (credentials) KeyboardType.Password else KeyboardType.NumberPassword,
                        imeAction = if (register) ImeAction.Next else ImeAction.Done),
                    onKeyboardAction = { if (register) it() else submit() }, shape = MaterialTheme.shapes.medium)
            }
            if (register && !ssoOnly) {
                DirectoryField(if (inviteRequired) tr("초대 링크 또는 코드") else tr("초대 링크 또는 코드 (선택)"),
                    invite, !vm.busy, keyboard = KeyboardType.Password) { invite = it }
                if (confirmed != null) {
                    Text(confirmed.email.ifBlank { tr("초대를 확인했습니다.") }, field,
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                } else if (inviteRequired || invite.isNotBlank()) {
                    TextButton({ withPermission { vm.checkInvite(invite) } },
                        enabled = !vm.busy && vm.server.isNotBlank() && invite.isNotBlank()) {
                        Icon(Icons.Outlined.Key, null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("초대 확인"))
                    }
                }
            }
            if (vm.trustOffered && (stage == SignIn.TOTP || stage == SignIn.EMAIL)) {
                DirectorySwitch(tr("이 기기 기억"), vm.rememberDevice, !vm.busy) { vm.rememberDevice = it }
            }
            AnimatedVisibility(vm.authError.isNotBlank() || vm.notice.isNotBlank()) {
                Text(vm.authError.ifBlank { vm.notice }, field, color = if (vm.authError.isNotBlank())
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(8.dp))
            if (!ssoOnly) Button({ if (stage == SignIn.RESTORE) vm.restore() else submit() }, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = valid || stage == SignIn.RESTORE && !vm.busy) {
                if (vm.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text(action)
            }
            if (stage == SignIn.EMAIL) TextButton(vm::resend, enabled = !vm.busy) { Text(tr("인증 코드 다시 보내기")) }
            if (login || ssoOnly) {
                Spacer(Modifier.height(10.dp))
                if (login) policy?.ssoMatchGuidance()?.let { guidance ->
                    Text(guidance, field, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                policy?.providers?.forEach { provider ->
                    Button({ browser(provider.slug) }, field.heightIn(min = 48.dp), enabled = !vm.busy) {
                        Text(tr("{1} 로그인", provider.name))
                    }
                }
                FilledTonalButton({ browser() }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = !vm.busy && vm.server.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("브라우저에서 로그인 · SSO"))
                }
                if (!ssoOnly) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({
                        vm.stage = SignIn.REGISTER
                        vm.authError = ""
                        vm.notice = ""
                    }, enabled = !vm.busy) { Text(if (policy?.registrationOpen == false) tr("초대로 가입") else tr("회원가입")) }
                    TextButton({ vm.authError = ""; vm.notice = ""; recovery = true }, enabled = !vm.busy) { Text(tr("비밀번호 찾기")) }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(vm::preview, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !vm.busy) {
                    Icon(Icons.Outlined.Inbox, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("샘플 편지함 둘러보기"))
                }
                LanguagePicker(enabled = !vm.busy)
            } else TextButton({ if (locked || stage == SignIn.RESTORE) vm.logout() else vm.reset() },
                enabled = !vm.busy) { Text(if (locked) tr("로그아웃") else tr("로그인 화면으로")) }
        }
    }
}

@Composable
private fun RecoveryDialog(vm: MailViewModel, submit: (() -> Unit) -> Unit, close: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var code by remember(vm.server) { mutableStateOf("") }
    var password by remember(vm.server) { mutableStateOf("") }
    var confirmation by remember(vm.server) { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!vm.busy) close() },
        title = { Text(tr("비밀번호 찾기")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DirectoryField(tr("서버 주소"), vm.server, !vm.busy, keyboard = KeyboardType.Uri, onChange = vm::editServer)
                if (reset) {
                    DirectoryField(tr("재설정 링크 또는 코드"), code, !vm.busy, keyboard = KeyboardType.Password) { code = it }
                    AuthSecretField(tr("새 비밀번호"), password, !vm.busy) { password = it }
                    AuthSecretField(tr("새 비밀번호 확인"), confirmation, !vm.busy) { confirmation = it }
                } else DirectoryField(tr("복구 이메일"), email, !vm.busy, keyboard = KeyboardType.Email) { email = it }
                TextButton({ reset = !reset; vm.authError = ""; vm.notice = "" }, enabled = !vm.busy) {
                    Text(if (reset) tr("복구 메일 요청") else tr("재설정 링크 또는 코드 입력"))
                }
                if (vm.notice.isNotEmpty()) Text(vm.notice)
                if (vm.authError.isNotEmpty()) Text(vm.authError, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(close, enabled = !vm.busy) { Text(tr("닫기")) } },
        confirmButton = {
            TextButton({ submit { vm.recover(email, if (reset) code else "", password, confirmation, close) } },
                enabled = !vm.busy && vm.server.isNotBlank() && if (reset) code.isNotBlank() && password.isNotBlank() &&
                    confirmation.isNotBlank() else email.isNotBlank()
            ) { Text(if (reset) tr("변경") else tr("메일 보내기")) }
        }
    )
}
