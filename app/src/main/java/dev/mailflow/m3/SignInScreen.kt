@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
fun SignInScreen(vm: MailViewModel) {
    val stage = vm.stage
    val login = stage == SignIn.LOGIN
    val register = stage == SignIn.REGISTER
    val credentials = login || register
    val locked = stage == SignIn.LOCKED
    val policy = vm.policy
    val ssoOnly = credentials && policy?.ssoOnly == true
    val inviteRequired = register && policy?.registrationOpen == false

    var panel by remember(stage, vm.server) { mutableStateOf(AuthPanel.NONE) }
    var forgotSent by remember(stage, vm.server) { mutableStateOf(false) }
    var enrollStep by remember(stage) { mutableStateOf(AuthEnrollStep.INTRO) }
    val secret = remember(stage, vm.server, panel) { TextFieldState() }
    var otp by remember(stage, vm.server, panel, enrollStep) { mutableStateOf("") }
    var visible by remember(stage) { mutableStateOf(false) }
    var invite by remember(stage, vm.server) {
        mutableStateOf(if (stage == SignIn.REGISTER) vm.verifiedInvite?.token.orEmpty() else "")
    }
    var pendingAction by remember { mutableStateOf("") }
    var emailFailed by remember(stage) { mutableStateOf(false) }
    var resending by remember(stage) { mutableStateOf(false) }

    LaunchedEffect(vm.busy) {
        if (!vm.busy) {
            if (resending && stage == SignIn.EMAIL) {
                emailFailed = vm.authError.isNotBlank()
                resending = false
            }
            pendingAction = ""
        }
    }
    LaunchedEffect(vm.authError) {
        if (vm.authError.isNotBlank() && !resending &&
            (stage == SignIn.TOTP || stage == SignIn.EMAIL || stage == SignIn.ENROLL)) otp = ""
    }
    LaunchedEffect(vm.verifiedInvite, stage) {
        val verified = vm.verifiedInvite
        if (stage == SignIn.REGISTER && verified != null &&
            runCatching { authToken(verified.origin, invite, AuthLink.INVITE) }.getOrNull() != verified.token) {
            invite = verified.token
        }
    }
    LaunchedEffect(vm.authEntry) {
        if (vm.authEntry != null) { panel = AuthPanel.NONE; forgotSent = false }
    }
    LaunchedEffect(vm.authReset) {
        if (vm.authReset != null) { panel = AuthPanel.NONE; forgotSent = false }
    }
    LaunchedEffect(policy?.ssoOnly) {
        if (policy?.ssoOnly == true) { panel = AuthPanel.NONE; forgotSent = false }
    }

    val confirmed = vm.verifiedInvite?.takeIf { candidate ->
        register && invite.isNotBlank() &&
            runCatching { authToken(candidate.origin, invite, AuthLink.INVITE) }.getOrNull() == candidate.token
    }
    val credentialText = secret.text.toString()
    val secretOkay = when {
        credentials -> credentialText.isNotBlank()
        locked -> authPinValid(credentialText)
        stage == SignIn.TOTP || stage == SignIn.EMAIL || stage == SignIn.ENROLL -> authCodeValid(otp)
        else -> true
    }
    val valid = !vm.busy && !ssoOnly && secretOkay &&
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
    val access = vm.localServerAccess
    val localPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        access.complete(it)
    }
    LaunchedEffect(access.launchPending) {
        if (Build.VERSION.SDK_INT >= 37 && access.launchPending) {
            access.launched()
            localPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }

    fun submit() {
        if (!valid) return
        focus.clearFocus()
        pendingAction = "primary"
        vm.signIn(if (credentials || locked) credentialText else otp, invite)
    }
    fun resend() {
        if (vm.busy) return
        focus.clearFocus()
        pendingAction = "resend"
        resending = true
        vm.resend()
    }
    fun browser(provider: String? = null) {
        focus.clearFocus()
        vm.startBrowserLogin(provider) { openMailBrowser(context, it) }
    }
    fun checkPolicy(refresh: Boolean = false) {
        if (vm.server.isNotBlank() && (refresh || policy == null && !vm.policyLoading)) {
            vm.checkServer(refresh)
        }
    }
    LaunchedEffect(stage) {
        pendingAction = ""
        resending = false
        emailFailed = stage == SignIn.EMAIL &&
            vm.authError == tr("인증 코드 전송에 실패했습니다. 다시 전송하세요.")
        if (stage != SignIn.ENROLL) enrollStep = AuthEnrollStep.INTRO
        if (stage != SignIn.LOGIN) { panel = AuthPanel.NONE; forgotSent = false }
        if (credentials && vm.server.isNotBlank()) checkPolicy()
    }

    fun closePanel() {
        if (vm.busy) return
        panel = AuthPanel.NONE
        forgotSent = false
        vm.authError = ""
        vm.notice = ""
    }
    fun backToLogin() {
        if (vm.busy) return
        vm.authError = ""
        vm.notice = ""
        panel = AuthPanel.NONE
        forgotSent = false
        enrollStep = AuthEnrollStep.INTRO
        if (stage != SignIn.LOGIN) vm.reset()
    }
    fun openRegister() {
        if (vm.busy) return
        vm.authError = ""
        vm.notice = ""
        panel = AuthPanel.NONE
        forgotSent = false
        vm.stage = SignIn.REGISTER
    }

    BackHandler(panel != AuthPanel.NONE && !locked) { closePanel() }
    BackHandler(stage != SignIn.LOGIN && !locked && stage != SignIn.RESTORE && panel == AuthPanel.NONE) {
        if (vm.busy) return@BackHandler
        when {
            stage == SignIn.ENROLL && enrollStep == AuthEnrollStep.VERIFY -> {
                enrollStep = AuthEnrollStep.SCAN
                otp = ""
            }
            stage == SignIn.ENROLL && enrollStep == AuthEnrollStep.SCAN -> {
                enrollStep = AuthEnrollStep.INTRO
                otp = ""
            }
            else -> backToLogin()
        }
    }

    if (vm.authEntry != null) AuthEntryConfirmDialog(vm)
    if (vm.authReset != null) AuthResetEntryDialog(vm)

    val uri = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().imePadding()
    if (stage == SignIn.RESTORE && vm.busy) {
        Box(uri, contentAlignment = Alignment.Center) { LoadingIndicator() }
        return
    }

    BoxWithConstraints(uri) {
        val layout = authLayoutSpec(maxWidth.value)
        val compact = layout.compact
        Box(
            Modifier.fillMaxSize().padding(
                horizontal = layout.outerHorizontalDp.dp,
                vertical = layout.outerVerticalDp.dp
            ),
            contentAlignment = if (layout.topAligned) Alignment.TopCenter else Alignment.Center
        ) {
            Column(
                Modifier.widthIn(max = AUTH_CARD_MAX_WIDTH_DP.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                M3AuthBrand(authBrandName(policy, vm.server))
                Spacer(Modifier.height(AUTH_BRAND_GAP_DP.dp))
                M3AuthCard(compact) {
                    when {
                        panel == AuthPanel.FORGOT -> ForgotCard(
                            vm, forgotSent, access, context,
                            setSent = { forgotSent = it },
                            openReset = { vm.authError = ""; vm.notice = ""; panel = AuthPanel.RESET },
                            close = { closePanel() }
                        )
                        panel == AuthPanel.RESET -> ResetCard(
                            vm, done = { panel = AuthPanel.RESET_DONE }, close = { closePanel() }
                        )
                        panel == AuthPanel.RESET_DONE -> ResetDoneCard(vm) { closePanel() }
                        ssoOnly -> SsoCard(vm, access, context) { provider -> browser(provider) }
                        login -> LoginCard(
                            vm = vm,
                            secret = secret,
                            visible = visible,
                            toggleVisible = { visible = !visible },
                            valid = valid,
                            pendingAction = pendingAction,
                            access = access,
                            context = context,
                            checkPolicy = { checkPolicy() },
                            submit = { pendingAction = "primary"; submit() },
                            recover = {
                                if (!vm.busy) { vm.authError = ""; vm.notice = ""; panel = AuthPanel.FORGOT; forgotSent = false }
                            },
                            browser = { provider -> browser(provider) },
                            openRegister = { openRegister() }
                        )
                        register -> RegisterCard(vm, secret, visible, { visible = !visible }, invite, { invite = it }, confirmed, inviteRequired, valid, pendingAction, access, context, { checkPolicy() }) {
                            submit()
                        }
                        stage == SignIn.TOTP || stage == SignIn.EMAIL -> OtpCard(
                            vm, stage, otp, { otp = it; vm.authError = "" }, valid, pendingAction,
                            { submit() }, { resend() }, { backToLogin() }, emailFailed
                        )
                        stage == SignIn.ENROLL -> EnrollCard(vm, enrollStep, { step ->
                            enrollStep = step; otp = ""; vm.authError = ""
                        }, otp, { otp = it; vm.authError = "" }, valid, pendingAction,
                            { submit() }, { backToLogin() })
                        locked -> LockCard(vm, secret, visible, { visible = !visible }, valid, pendingAction, access, context, { submit() }, { vm.logout() })
                        else -> RestoreCard(vm, { vm.restore() }, { vm.logout() })
                    }
                }
                if (login && panel == AuthPanel.NONE && !ssoOnly) {
                    Spacer(Modifier.height(20.dp))
                    M3AuthFooterToggle(
                        prompt = tr("계정이 없나요?"),
                        action = if (policy?.registrationOpen == false) tr("초대로 가입") else tr("회원가입"),
                        enabled = !vm.busy
                    ) { openRegister() }
                }
                if (register && panel == AuthPanel.NONE) {
                    Spacer(Modifier.height(20.dp))
                    M3AuthFooterToggle(tr("이미 계정이 있나요?"), tr("로그인"), !vm.busy) { backToLogin() }
                }
                if ((login || ssoOnly) && panel == AuthPanel.NONE) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        vm::preview, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        enabled = !vm.busy, shape = RoundedCornerShape(20.dp)
                    ) {
                        Icon(Icons.Outlined.Inbox, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("샘플 편지함 둘러보기"))
                    }
                    Spacer(Modifier.height(4.dp))
                    LanguagePicker(enabled = !vm.busy)
                }
            }
        }
    }
}

@Composable
private fun AuthServerBlock(vm: MailViewModel, enabled: Boolean, checkPolicy: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        M3AuthServerField(
            vm.server, enabled, vm.policyLoading, vm::editServer, checkPolicy,
            isError = vm.policyError.isNotBlank()
        )
        if (vm.policyError.isNotBlank()) M3AuthError(vm.policyError)
    }
}

@Composable
private fun LocalAccessNotice(access: LocalServerAccess, vm: MailViewModel, context: android.content.Context) {
    if (access.denied) {
        M3AuthTextButton(
            tr("시스템 설정 열기"), !vm.busy,
            Modifier.fillMaxWidth()
        ) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)))
        }
    }
}

@Composable
private fun AuthMessages(vm: MailViewModel) {
    if (vm.authError.isNotBlank()) M3AuthError(vm.authError)
    else if (vm.notice.isNotBlank()) M3AuthNotice(vm.notice)
}

@Composable
private fun AuthStatus(
    vm: MailViewModel,
    access: LocalServerAccess,
    context: android.content.Context
) {
    if (vm.authError.isNotBlank() || vm.notice.isNotBlank() || access.denied) {
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AuthMessages(vm)
            LocalAccessNotice(access, vm, context)
        }
    }
}

@Composable
private fun ForgotCard(
    vm: MailViewModel,
    forgotSent: Boolean,
    access: LocalServerAccess,
    context: android.content.Context,
    setSent: (Boolean) -> Unit,
    openReset: () -> Unit,
    close: () -> Unit
) {
    var email by remember(vm.server) { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf("") }
    LaunchedEffect(vm.busy) { if (!vm.busy) pendingAction = "" }
    M3AuthHeading(tr("비밀번호 찾기"), Icons.Outlined.Mail)
    Spacer(Modifier.height(6.dp))
    if (forgotSent) {
        M3AuthDescription(vm.notice.ifBlank { tr("등록된 복구 주소라면 비밀번호 재설정 링크가 전송됩니다.") })
        Spacer(Modifier.height(20.dp))
        M3AuthBackLink(tr("← 로그인으로 돌아가기"), !vm.busy) {
            setSent(false)
            close()
        }
        return
    }
    M3AuthDescription(tr("복구 이메일 주소를 입력하시면 재설정 링크를 보내드립니다."))
    Spacer(Modifier.height(20.dp))
    AuthServerBlock(vm, !vm.busy) {
        if (vm.server.isNotBlank() && !vm.policyLoading) vm.checkServer(true)
    }
    Spacer(Modifier.height(16.dp))
    M3AuthTextField(
        email, { email = it; vm.authError = "" }, tr("복구 이메일"),
        enabled = !vm.busy,
        isError = vm.authError.isNotBlank(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done)
    )
    AuthStatus(vm, access, context)
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(
        tr("메일 보내기"), vm.busy && pendingAction == "forgot", tr("보내는 중…"),
        !vm.busy && vm.server.isNotBlank() && email.isNotBlank()
    ) {
        pendingAction = "forgot"
        vm.recover(email, "", "", "") { setSent(true) }
    }
    M3AuthTextButton(
        label = tr("재설정 링크 또는 코드 입력"), enabled = !vm.busy,
        modifier = Modifier.fillMaxWidth(), onClick = openReset
    )
    M3AuthBackLink(
        label = tr("← 로그인으로 돌아가기"), enabled = !vm.busy,
        modifier = Modifier.fillMaxWidth(), onClick = close
    )
}

@Composable
private fun ResetCard(vm: MailViewModel, done: () -> Unit, close: () -> Unit) {
    var code by remember(vm.server) { mutableStateOf("") }
    var password by remember(vm.server) { mutableStateOf("") }
    var confirmation by remember(vm.server) { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    M3AuthHeading(tr("새 비밀번호 설정"), Icons.Outlined.Lock)
    Spacer(Modifier.height(6.dp))
    M3AuthDescription(tr("아래에 새 비밀번호를 입력하세요."))
    Spacer(Modifier.height(20.dp))
    AuthServerBlock(vm, !vm.busy) {
        if (vm.server.isNotBlank() && !vm.policyLoading) vm.checkServer(true)
    }
    Spacer(Modifier.height(16.dp))
    M3AuthTextField(
        code, {
            code = it; problem = ""; vm.authError = ""
        }, tr("재설정 링크 또는 코드"),
        enabled = !vm.busy,
        isError = problem.isNotBlank() || vm.authError.isNotBlank(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next)
    )
    Spacer(Modifier.height(16.dp))
    M3AuthSecretField(
        tr("새 비밀번호"), password, !vm.busy,
        isError = problem.isNotBlank() || vm.authError.isNotBlank()
    ) { password = it; problem = ""; vm.authError = "" }
    Spacer(Modifier.height(16.dp))
    M3AuthSecretField(
        tr("새 비밀번호 확인"), confirmation, !vm.busy,
        isError = problem.isNotBlank() || vm.authError.isNotBlank()
    ) { confirmation = it; problem = ""; vm.authError = "" }
    if (problem.isNotBlank() || vm.authError.isNotBlank()) {
        Spacer(Modifier.height(16.dp))
        if (problem.isNotBlank()) M3AuthError(problem) else M3AuthError(vm.authError)
    }
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(tr("변경"), vm.busy, tr("저장 중…"),
        !vm.busy && vm.server.isNotBlank() && code.isNotBlank() && password.isNotBlank() && confirmation.isNotBlank()) {
        val issue = authPasswordProblem(password, confirmation)
        if (issue != null) {
            problem = authPasswordProblemText(issue)
        } else {
            problem = ""
            vm.recover("", code, password, confirmation) { done() }
        }
    }
    M3AuthBackLink(tr("← 로그인으로 돌아가기"), !vm.busy, Modifier.fillMaxWidth(), close)
}

@Composable
private fun ResetDoneCard(vm: MailViewModel, close: () -> Unit) {
    M3AuthHeading(tr("새 비밀번호 설정"), Icons.Outlined.Lock)
    Spacer(Modifier.height(6.dp))
    M3AuthDescription(vm.notice.ifBlank { tr("새 비밀번호로 로그인하세요.") })
    Spacer(Modifier.height(20.dp))
    M3AuthBackLink(tr("← 로그인으로 돌아가기"), !vm.busy, Modifier.fillMaxWidth()) {
        vm.authError = ""
        vm.notice = ""
        close()
    }
}

@Composable
private fun SsoCard(
    vm: MailViewModel,
    access: LocalServerAccess,
    context: android.content.Context,
    browser: (String?) -> Unit
) {
    M3AuthHeading(tr("통합 로그인"))
    Spacer(Modifier.height(20.dp))
    M3AuthDescription(tr("이 서버에서는 통합 로그인만 사용할 수 있습니다."))
    Spacer(Modifier.height(20.dp))
    AuthServerBlock(vm, !vm.busy) {
        if (vm.server.isNotBlank() && !vm.policyLoading) vm.checkServer(true)
    }
    AuthStatus(vm, access, context)
    Spacer(Modifier.height(16.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        vm.policy?.providers?.forEach { provider ->
            M3AuthProviderButton(tr("{1} 로그인", provider.name), !vm.busy) { browser(provider.slug) }
        }
        M3AuthBrowserButton(tr("브라우저에서 로그인 · SSO"), !vm.busy && vm.server.isNotBlank()) { browser(null) }
    }
}

@Composable
private fun LoginCard(
    vm: MailViewModel,
    secret: TextFieldState,
    visible: Boolean,
    toggleVisible: () -> Unit,
    valid: Boolean,
    pendingAction: String,
    access: LocalServerAccess,
    context: android.content.Context,
    checkPolicy: () -> Unit,
    submit: () -> Unit,
    recover: () -> Unit,
    browser: (String?) -> Unit,
    openRegister: () -> Unit
) {
    val hasError = vm.authError.isNotBlank()
    M3AuthHeading(tr("로그인"))
    Spacer(Modifier.height(20.dp))
    AuthServerBlock(vm, !vm.busy, { if (!vm.policyLoading) vm.checkServer(true) })
    Spacer(Modifier.height(16.dp))
    M3AuthTextField(
        vm.username, { vm.username = it }, tr("사용자 이름"),
        modifier = Modifier.onFocusChanged { if (it.isFocused) checkPolicy() },
        enabled = !vm.busy,
        isError = hasError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next)
    )
    Spacer(Modifier.height(16.dp))
    M3AuthPasswordField(
        secret, tr("비밀번호"), !vm.busy, visible, toggleVisible,
        isError = hasError, imeAction = ImeAction.Done, onAction = submit
    )
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        M3AuthTextButton(tr("비밀번호 찾기"), !vm.busy, onClick = recover)
    }
    Spacer(Modifier.height(4.dp))
    AuthStatus(vm, access, context)
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(
        tr("로그인"), vm.busy && pendingAction == "primary", tr("잠시 기다려 주세요…"), valid, onClick = submit
    )
    val providers = vm.policy?.providers.orEmpty()
    if (providers.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        M3AuthDivider(tr("또는 다음으로 계속"))
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            providers.forEach { provider ->
                M3AuthProviderButton(tr("{1} 로그인", provider.name), !vm.busy) { browser(provider.slug) }
            }
            M3AuthBrowserButton(tr("브라우저에서 로그인 · SSO"), !vm.busy && vm.server.isNotBlank()) { browser(null) }
        }
    } else {
        Spacer(Modifier.height(16.dp))
        M3AuthBrowserButton(tr("브라우저에서 로그인 · SSO"), !vm.busy && vm.server.isNotBlank()) { browser(null) }
    }
}

@Composable
private fun RegisterCard(
    vm: MailViewModel,
    secret: TextFieldState,
    visible: Boolean,
    toggleVisible: () -> Unit,
    invite: String,
    setInvite: (String) -> Unit,
    confirmed: VerifiedInvite?,
    inviteRequired: Boolean,
    valid: Boolean,
    pendingAction: String,
    access: LocalServerAccess,
    context: android.content.Context,
    checkPolicy: () -> Unit,
    submit: () -> Unit
) {
    val hasError = vm.authError.isNotBlank()
    M3AuthHeading(tr("가입하기"))
    if (confirmed != null) {
        Spacer(Modifier.height(4.dp))
        Text(
            if (confirmed.email.isNotBlank()) tr("초대받은 이메일") + " " + confirmed.email
            else tr("초대를 확인했습니다."),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
    } else {
        Spacer(Modifier.height(20.dp))
    }
    AuthServerBlock(vm, !vm.busy, { if (!vm.policyLoading) vm.checkServer(true) })
    Spacer(Modifier.height(16.dp))
    M3AuthTextField(
        vm.username, { vm.username = it }, tr("사용자 이름"),
        modifier = Modifier.onFocusChanged { if (it.isFocused) checkPolicy() },
        enabled = !vm.busy,
        isError = hasError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next)
    )
    Spacer(Modifier.height(16.dp))
    M3AuthPasswordField(
        secret, tr("비밀번호"), !vm.busy, visible, toggleVisible,
        isError = hasError, imeAction = ImeAction.Next
    )
    Spacer(Modifier.height(16.dp))
    M3AuthTextField(
        invite, { setInvite(it); vm.authError = ""; vm.notice = "" },
        if (inviteRequired) tr("초대 링크 또는 코드") else tr("초대 링크 또는 코드 (선택)"),
        enabled = !vm.busy,
        isError = hasError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
    )
    if (confirmed == null && (inviteRequired || invite.isNotBlank())) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            CompositionLocalProvider(androidx.compose.material3.LocalMinimumInteractiveComponentSize provides 40.dp) {
                TextButton(
                    { vm.checkInvite(invite) },
                    Modifier.heightIn(min = 40.dp),
                    enabled = !vm.busy && vm.server.isNotBlank() && invite.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(Icons.Outlined.Key, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("초대 확인"), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
    AuthStatus(vm, access, context)
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(
        tr("가입하기"), vm.busy && pendingAction == "primary", tr("잠시 기다려 주세요…"), valid, onClick = submit
    )
}

@Composable
private fun OtpCard(
    vm: MailViewModel,
    stage: SignIn,
    code: String,
    setCode: (String) -> Unit,
    valid: Boolean,
    pendingAction: String,
    submit: () -> Unit,
    resend: () -> Unit,
    back: () -> Unit,
    emailFailed: Boolean
) {
    val title = if (stage == SignIn.TOTP) tr("2단계 인증") else tr("이메일을 확인하세요")
    M3AuthHeading(title, if (stage == SignIn.TOTP) Icons.Outlined.Lock else Icons.Outlined.Mail)
    Spacer(Modifier.height(6.dp))
    if (stage == SignIn.TOTP) {
        M3AuthDescription(tr("인증 앱의 6자리 코드를 입력하세요."))
    } else {
        emailOtpSentDescription(vm.hint, emailFailed)?.let { M3AuthDescription(it) }
    }
    Spacer(Modifier.height(20.dp))
    M3AuthCodeField(code, !vm.busy, setCode)
    if (vm.trustOffered) {
        Spacer(Modifier.height(16.dp))
        DirectorySwitch(tr("이 기기 기억"), vm.rememberDevice, !vm.busy) { vm.rememberDevice = it }
    }
    if (vm.authError.isNotBlank() || vm.notice.isNotBlank()) {
        Spacer(Modifier.height(16.dp))
        AuthMessages(vm)
    }
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(
        tr("확인"), vm.busy && pendingAction == "primary", tr("확인 중…"), valid, onClick = submit
    )
    if (stage == SignIn.EMAIL) {
        M3AuthTextButton(
            if (vm.busy && pendingAction == "resend") tr("보내는 중…") else tr("인증 코드 다시 보내기"),
            !vm.busy, Modifier.fillMaxWidth(), resend
        )
    }
    M3AuthBackLink(tr("← 로그인으로 돌아가기"), !vm.busy, Modifier.fillMaxWidth(), back)
}

@Composable
private fun EnrollCard(
    vm: MailViewModel,
    step: AuthEnrollStep,
    setStep: (AuthEnrollStep) -> Unit,
    code: String,
    setCode: (String) -> Unit,
    valid: Boolean,
    pendingAction: String,
    submit: () -> Unit,
    backToLogin: () -> Unit
) {
    M3AuthHeading(tr("인증 앱 등록"), Icons.Outlined.Shield)
    Spacer(Modifier.height(6.dp))
    when (step) {
        AuthEnrollStep.INTRO -> {
            M3AuthDescription(tr("조직에는 2단계 인증이 필요합니다. 계속하려면 인증 앱을 설정하세요."))
            if (vm.authError.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                M3AuthError(vm.authError)
            }
            Spacer(Modifier.height(20.dp))
            M3AuthPrimaryButton(tr("QR 코드 스캔"), false, "", !vm.busy) { setStep(AuthEnrollStep.SCAN) }
            M3AuthBackLink(tr("← 로그인으로 돌아가기"), !vm.busy, Modifier.fillMaxWidth(), backToLogin)
        }
        AuthEnrollStep.SCAN -> {
            M3AuthDescription(tr("인증 앱(예: Google Authenticator, Authy)으로 이 QR 코드를 스캔하세요."))
            Spacer(Modifier.height(16.dp))
            rememberProfilePhoto(vm.enrollmentQr)?.let {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Surface(Modifier.size(160.dp), shape = RoundedCornerShape(8.dp), color = Color.White) {
                        Image(it, tr("인증 앱 QR 코드"), Modifier.padding(8.dp).fillMaxSize())
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Text(
                tr("스캔할 수 없나요? 이 키를 수동으로 입력하세요."),
                Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    IdentitySecret(vm.hint, tr("설정 키"))
                }
            }
            if (vm.authError.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                M3AuthError(vm.authError)
            }
            Spacer(Modifier.height(20.dp))
            M3AuthPrimaryButton(tr("다음: 코드 확인 →"), false, "", !vm.busy) { setStep(AuthEnrollStep.VERIFY) }
        }
        AuthEnrollStep.VERIFY -> {
            M3AuthDescription(tr("인증 앱의 6자리 코드를 입력하여 설정을 확인하세요."))
            Spacer(Modifier.height(20.dp))
            M3AuthCodeField(code, !vm.busy, setCode)
            if (vm.authError.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                M3AuthError(vm.authError)
            }
            Spacer(Modifier.height(16.dp))
            M3AuthPrimaryButton(
                tr("2FA 활성화 및 로그인"), vm.busy && pendingAction == "primary", tr("활성화 중…"), valid, onClick = submit
            )
            M3AuthBackLink(tr("← 뒤로"), !vm.busy, Modifier.fillMaxWidth()) { setStep(AuthEnrollStep.SCAN) }
        }
    }
}

@Composable
private fun LockCard(
    vm: MailViewModel,
    secret: TextFieldState,
    visible: Boolean,
    toggleVisible: () -> Unit,
    valid: Boolean,
    pendingAction: String,
    access: LocalServerAccess,
    context: android.content.Context,
    submit: () -> Unit,
    logout: () -> Unit
) {
    M3AuthHeading(tr("화면 잠금"), Icons.Outlined.Lock)
    Spacer(Modifier.height(6.dp))
    M3AuthDescription(tr("{1} 계정의 PIN을 입력하세요.", vm.username))
    Spacer(Modifier.height(20.dp))
    M3AuthPasswordField(
        secret, "PIN", !vm.busy, visible, toggleVisible,
        isError = vm.authError.isNotBlank(), lockedPin = true, imeAction = ImeAction.Done, onAction = submit
    )
    AuthStatus(vm, access, context)
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(tr("잠금 해제"), vm.busy && pendingAction == "primary", tr("확인 중…"), valid, onClick = submit)
    M3AuthTextButton(tr("로그아웃"), !vm.busy, Modifier.fillMaxWidth(), logout)
}

@Composable
private fun RestoreCard(vm: MailViewModel, retry: () -> Unit, logout: () -> Unit) {
    M3AuthHeading(tr("서버 연결"))
    Spacer(Modifier.height(20.dp))
    M3AuthDescription(vm.server)
    if (vm.authError.isNotBlank() || vm.notice.isNotBlank()) {
        Spacer(Modifier.height(16.dp))
        AuthMessages(vm)
    }
    Spacer(Modifier.height(16.dp))
    M3AuthPrimaryButton(tr("다시 시도"), vm.busy, tr("잠시 기다려 주세요…"), !vm.busy, onClick = retry)
    M3AuthTextButton(tr("로그인 화면으로"), !vm.busy, Modifier.fillMaxWidth(), logout)
}
