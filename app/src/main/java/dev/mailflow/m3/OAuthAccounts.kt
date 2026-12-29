package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

private val accountIdFormat = Regex("""(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""")

internal fun providerLoginUrl(
    origin: String, owner: String, provider: String, repair: String?, reference: String? = null
): String {
    requireBrowserOAuthProvider(provider)
    require(owner.isNotBlank())
    require(repair == null || accountIdFormat.matches(repair))
    require(reference == null || oauthResultReferencePattern.matches(reference))
    val target = if (repair == null) "" else "&accountId=$repair"
    val flow = if (reference == null) "" else "&flow=$reference"
    val hash = MessageDigest.getInstance("SHA-256").digest("$provider:${repair.orEmpty()}:$owner".toByteArray())
    val hint = Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    return "${serverOrigin(origin)}/oauth/android/$provider?owner=$hint$target$flow"
}

internal fun microsoftLoginBody(kind: String?, accountId: String?): JSONObject {
    if (accountId != null) {
        require(accountIdFormat.matches(accountId))
        return json("accountId" to accountId)
    }
    require(kind == "personal" || kind == "work")
    return json("kind" to kind)
}

internal fun signInAgainUsesBrowser(provider: String, oauthPublicClient: Boolean, microsoftWorkRedirect: Boolean): Boolean =
    provider == "google" || (provider == "microsoft" && !oauthPublicClient && microsoftWorkRedirect)

internal fun browserReconnectOutcome(
    report: JSONObject, provider: String, accountId: String, email: String, isAdmin: Boolean = false
): BrowserSignInOutcome {
    val next = json(
        "provider" to provider, "accountId" to accountId, "email" to email,
        "connection" to report.str("connection"), "code" to report.str("code"), "error" to report.str("error")
    )
    val notice = signInResultNotice(next, provider, isAdmin)
    return BrowserSignInOutcome(notice, if (notice?.failed == true) accountId else "", email)
}

internal fun microsoftVerificationPage(url: String): String {
    // A device code is confidential. Only the Microsoft verification page should receive it.
    val uri = runCatching { URI(url) }.getOrNull()
    val valid = uri != null && uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
        uri.query == null && uri.fragment == null &&
        when (uri.host?.lowercase()) {
            "microsoft.com", "www.microsoft.com" -> uri.path in setOf("/devicelogin", "/link")
            "login.microsoftonline.com" -> uri.path == "/common/oauth2/deviceauth"
            else -> false
        }
    return if (valid) url else "https://microsoft.com/devicelogin"
}

internal fun microsoftOutcome(response: JSONObject, expectedId: String?): String {
    if (response.str("status") == "success" && expectedId != null && response.str("accountId") != expectedId)
        return tr("요청한 계정과 인증 결과가 다릅니다. 계정 목록을 확인하세요.")
    return when (response.str("status")) {
        "declined" -> tr("Microsoft 로그인을 취소했습니다.")
        "expired" -> tr("코드가 만료됐습니다. 새 코드를 요청하세요.")
        "wrong_account" -> {
            val signedInAs = response.str("signedInAs")
            val expected = response.str("expected")
            if (signedInAs.isNotBlank() && expected.isNotBlank()) wrongAccountText(signedInAs, expected)
            else tr("연결을 복구하려는 계정과 다른 주소로 로그인했습니다. 기존 주소로 다시 로그인하세요.")
        }
        "lost" -> tr("서버에서 인증 상태를 찾을 수 없습니다. 계정 목록에서 연결 결과를 확인하세요.")
        "success" -> when (response.str("connection")) {
            "connected" -> tr("{1} 계정을 연결했습니다.", response.str("email"))
            "failed" -> when (response.str("code")) {
                "ms_imap_disabled_personal" -> tr("로그인은 완료됐습니다. Outlook 웹 설정에서 IMAP을 켠 후 다시 연결하세요.")
                "ms_imap_disabled_work" -> tr("로그인은 완료됐습니다. 조직의 관리자에게 IMAP 사용 허용을 요청하세요.")
                "oauth_app_config" -> tr("Microsoft 앱 설정을 확인한 후 다시 연결하세요.")
                else -> tr("로그인은 완료됐지만 메일 서버에 연결하지 못했습니다. 이메일 계정에서 다시 연결하세요.")
            }
            else -> tr("{1} 로그인을 완료했습니다. 메일함에 연결하는 중입니다.", response.str("email"))
        }
        else -> response.str("error").ifBlank { tr("Microsoft 로그인에 실패했습니다. 계정과 서버의 OAuth 설정을 확인하세요.") }
    }
}

// One server-side device flow per signed-in user. Keep the short-lived code in memory only.
internal class MicrosoftLogin {
    private var job: Job? = null
    private var changed: (() -> Unit)? = null
    var active by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var challenge by mutableStateOf<JSONObject?>(null)
        private set
    var outcome by mutableStateOf("")
        private set
    var result by mutableStateOf<JSONObject?>(null)
        private set

    fun stop() {
        job?.cancel()
        job = null
        active = false
        challenge = null
        checking = false
        outcome = ""
        result = null
        changed = null
    }

    fun start(mail: Mailbox, kind: String?, accountId: String?) =
        start(mail.api, mail.scope, kind, accountId) { mail.load() }

    fun start(api: MailApi, scope: CoroutineScope, kind: String?, accountId: String?, onChanged: () -> Unit = {}) {
        if (active || api.demo) return
        active = true
        outcome = ""
        result = null
        challenge = null
        checking = false
        changed = onChanged
        job = scope.launch {
            try {
                val body = microsoftLoginBody(kind, accountId)
                val code = api.request("POST", "/oauth/microsoft/device", body) as JSONObject
                check(code.str("userCode").matches(Regex("[a-zA-Z0-9-]{4,32}"))) { tr("인증 코드가 올바르지 않습니다.") }
                challenge = code
                val interval = code.optLong("interval", 5).coerceIn(1L, 60L) * 1000L
                val deadline = android.os.SystemClock.elapsedRealtime() + code.optLong("expiresIn", 900).coerceIn(1L, 1800L) * 1000L
                var wait = interval
                while (true) {
                    delay(wait)
                    if (android.os.SystemClock.elapsedRealtime() >= deadline + (if (checking) 60000L else 0L)) {
                        outcome = tr("코드가 만료됐습니다. 새 코드를 요청하세요.")
                        if (checking) onChanged()
                        break
                    }
                    val answer = api.request("GET", "/oauth/microsoft/device/poll") as JSONObject
                    when (answer.str("status")) {
                        "pending" -> wait = interval
                        "checking" -> {
                            challenge = null
                            wait = if (checking) interval else 0L
                            checking = true
                        }
                        else -> {
                            result = answer
                            outcome = microsoftOutcome(answer, accountId)
                            if (answer.str("status") in setOf("success", "lost")) onChanged()
                            break
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { outcome = e.userMessage() }
            finally {
                // stop() already cleared a cancelled request. Its network call can return
                // after a new sign-in has begun and must not dismiss the new challenge.
                if (isActive) {
                    active = false
                    checking = false
                    challenge = null
                }
            }
        }
    }

    fun updateOutcome(answer: JSONObject, expectedId: String?) {
        result = answer
        outcome = microsoftOutcome(answer, expectedId)
    }
}

internal data class BrowserSignInOutcome(
    val notice: SignInNotice?, val retryAccountId: String = "", val email: String = ""
)

// The system browser has its own MailFlow session. A browser flow started by the app carries an
// opaque one-time reference; its outcome is consumed via POST /oauth/android/result/consume under
// the app session that started it. /oauth/result (the web session slot) is only a legacy fallback,
// followed by account-list inspection when the result endpoint is unavailable.
internal suspend fun settleBrowserSignIn(
    api: MailApi, provider: String, repairId: String?, beforeIds: Set<String>, isAdmin: Boolean,
    reference: String? = null, pollDelayMs: Long = 250, pollAttempts: Int = 12,
    canInferNewAccount: Boolean = true
): BrowserSignInOutcome {
    requireBrowserOAuthProvider(provider)
    fun outcomeFor(value: JSONObject): BrowserSignInOutcome? {
        val email = value.str("email")
        if (value.str("error").isNotEmpty()) {
            val wrong = trustedWrongAccount(value, repairId != null)
            val notice = when {
                wrong != null -> SignInNotice(wrongAccountText(wrong.first, wrong.second), true)
                value.str("error") == "wrong_account" ->
                    SignInNotice(tr("연결을 복구하려는 계정과 다른 주소로 로그인했습니다. 기존 주소로 다시 로그인하세요."), true)
                else -> SignInNotice(tr("로그인하지 못했습니다"), true)
            }
            return BrowserSignInOutcome(notice, email = email)
        }
        val notice = signInResultNotice(value, provider, isAdmin)
        return if (notice != null) BrowserSignInOutcome(
            notice, if (notice.failed) value.str("accountId").ifBlank { repairId.orEmpty() } else "", email
        ) else null
    }

    if (reference != null && oauthResultReferencePattern.matches(reference)) {
        var attempts = 0
        while (true) {
            val reply = try {
                api.request("POST", "/oauth/android/result/consume",
                    oauthResultConsumeBody(reference, provider, repairId)) as? JSONObject
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (reply == null) break // endpoint unavailable -> legacy/account fallback
            when (reply.str("status")) {
                "done" -> {
                    val result = reply.optJSONObject("result")
                        ?: return BrowserSignInOutcome(SignInNotice(tr("로그인하지 못했습니다"), true))
                    return outcomeFor(result) ?: BrowserSignInOutcome(SignInNotice(tr("로그인하지 못했습니다"), true))
                }
                "pending" -> {
                    attempts++
                    if (attempts >= pollAttempts) {
                        return BrowserSignInOutcome(
                            SignInNotice(tr("인증 결과를 확인하는 중입니다. 잠시 후 계정 목록을 확인하세요."), false)
                        )
                    }
                    if (pollDelayMs > 0) delay(pollDelayMs)
                }
                else -> break // missing/expired/replayed: fall through to bounded fallback
            }
        }
    }

    val legacy = (try { api.request("GET", "/oauth/result") as? JSONObject }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null })?.optJSONObject("result")
    if (legacy != null) outcomeFor(legacy)?.let { return it }

    val accounts = try { (api.request("GET", "/accounts") as JSONArray).objects() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { emptyList() }
    val target = if (repairId != null) accounts.find { it.str("id") == repairId }
    else if (canInferNewAccount) accounts.find { it.str("id") !in beforeIds && it.str("oauth_provider").equals(provider, true) }
    else null
    if (target == null) {
        return BrowserSignInOutcome(
            SignInNotice(tr("로그인 결과를 확인할 수 없습니다. 계정 목록을 확인하고 브라우저에서 같은 MailFlow 계정으로 로그인했는지 확인하세요."), true),
            repairId.orEmpty()
        )
    }
    val email = target.str("email_address")
    val id = target.str("id")
    if (target.str("sync_error").isNotEmpty()) {
        val synthetic = json(
            "provider" to provider, "accountId" to id, "email" to email, "connection" to "failed",
            "code" to target.str("sync_error_code"), "error" to target.str("sync_error")
        )
        return BrowserSignInOutcome(
            signInResultNotice(synthetic, provider, isAdmin) ?: SignInNotice(tr("로그인하지 못했습니다"), true), id, email
        )
    }
    val synthetic = json("provider" to provider, "accountId" to id, "email" to email, "connection" to "connecting")
    return BrowserSignInOutcome(signInResultNotice(synthetic, provider, isAdmin), email = email)
}

@Composable
internal fun OAuthBrowserLauncher(
    api: MailApi,
    provider: String,
    repairAccount: JSONObject?,
    onChanged: () -> Unit,
    onDone: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    header: @Composable () -> Unit = {},
    footer: @Composable () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repairId = repairAccount?.str("id")?.takeIf { it.isNotEmpty() }
    var launched by rememberSaveable(provider, repairId) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var isAdmin by remember { mutableStateOf(false) }
    var beforeIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var snapshotTaken by remember { mutableStateOf(false) }
    var activeReference by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<BrowserSignInOutcome?>(null) }

    fun launchBrowser() {
        if (busy) return
        busy = true
        error = ""
        outcome = null
        scope.launch {
            try {
                val remote = api as? HttpMailApi
                    ?: error(tr("메일 서버에 로그인하면 계정을 연결할 수 있습니다."))
                val origin = requireCompanionOrigin(remote.origin)
                requireBrowserOAuthProvider(provider)
                when (api.androidAuthSupport(origin)) {
                    AndroidAuthSupport.SUPPORTED -> Unit
                    AndroidAuthSupport.UNSUPPORTED -> error(androidBrowserOAuthUnsupportedMessage(provider))
                }
                val me = api.request("GET", "/auth/me") as JSONObject
                val user = me.optJSONObject("user") ?: error(tr("로그인 정보를 확인할 수 없습니다."))
                val owner = user.str("id")
                require(owner.isNotBlank()) { tr("로그인 정보를 확인할 수 없습니다.") }
                isAdmin = user.optBoolean("isAdmin")
                beforeIds = (api.request("GET", "/accounts") as JSONArray).objects().map { it.str("id") }.toSet()
                snapshotTaken = true
                // Optional one-time outcome reference; an older/unavailable server simply falls
                // back to the legacy browser-open URL and account-list inspection.
                val started = try {
                    api.request("POST", "/oauth/android/result/start",
                        oauthResultStartBody(provider, repairId)) as? JSONObject
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                val reference = oauthResultReference(started)
                activeReference = reference
                val url = providerLoginUrl(remote.origin, owner, provider, repairId, reference)
                openMailBrowser(context, url)
                launched = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }

    fun retry(accountId: String, email: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val report = api.request("POST", "/accounts/${encode(accountId)}/reconnect?wait=1") as JSONObject
                outcome = browserReconnectOutcome(report, provider, accountId, email, isAdmin)
                onChanged()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { outcome = BrowserSignInOutcome(SignInNotice(e.userMessage(), true), accountId, email) }
            finally { busy = false }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (launched) {
            launched = false
            busy = true
            val reference = activeReference
            activeReference = null
            scope.launch {
                try {
                    outcome = settleBrowserSignIn(api, provider, repairId, beforeIds, isAdmin,
                        reference = reference, canInferNewAccount = snapshotTaken)
                    onChanged()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { outcome = BrowserSignInOutcome(SignInNotice(e.userMessage(), true), repairId.orEmpty()) }
                finally { busy = false }
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val current = outcome
        val notice = current?.notice
        if (notice == null) header()
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (notice != null) {
            val retryId = current?.retryAccountId.orEmpty()
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                color = if (notice.failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(notice.message)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        if (notice.failed && retryId.isNotBlank()) {
                            val retryEmail = current?.email.orEmpty().ifBlank { repairAccount?.str("email_address").orEmpty() }
                            FilledTonalButton({ retry(retryId, retryEmail) }, enabled = !busy) { Text(tr("다시 시도")) }
                        }
                        if (onDone != null) TextButton({ onDone?.invoke() }, enabled = !busy) { Text(tr("완료")) }
                        if (onCancel != null && notice.failed) TextButton({ onCancel?.invoke() }, enabled = !busy) { Text(tr("취소")) }
                    }
                }
            }
        } else {
            if (launched || busy) Text(
                if (provider == "google") tr("Google 페이지에서 로그인을 마친 다음 여기로 돌아오세요.")
                else tr("열린 Microsoft 페이지에서 로그인을 마친 다음 여기로 돌아오세요."),
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                FilledTonalButton({ launchBrowser() }, enabled = !busy) {
                    Text(if (provider == "google") tr("Google로 계속") else tr("Microsoft로 계속"))
                }
                if (onCancel != null) OutlinedButton({ if (!busy) onCancel?.invoke() }, enabled = !busy) { Text(tr("취소")) }
            }
        }
        footer()
    }
}

@Composable
private fun PersonalMicrosoftGuide() {
    val context = LocalContext.current
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr("시작하기 전에"), style = MaterialTheme.typography.titleSmall)
            Text(tr("Outlook.com에서 메일 앱을 허용해야 합니다. 아직 한 적이 없다면:"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("1. Outlook.com을 열고 로그인합니다.\n2. 설정 > 메일 > 전달 및 IMAP으로 이동합니다.\n3. '디바이스 및 앱에서 IMAP 사용 허용'을 켠 다음 저장을 선택합니다."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ runCatching { openMailBrowser(context, OUTLOOK_WEB_URL) } }) { Text(tr("Outlook.com 열기")) }
        }
    }
}

@Composable
internal fun MicrosoftSignInPanel(
    api: MailApi,
    caps: IntegrationCaps,
    mode: String,
    onChanged: () -> Unit,
    onDone: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val flow = remember(mode) { MicrosoftLogin() }
    var attempt by remember(mode) { mutableIntStateOf(0) }
    val redirect = caps.microsoftRedirect(mode)
    var useCode by remember(mode, redirect) { mutableStateOf(!redirect) }
    DisposableEffect(mode) { onDispose { flow.stop() } }
    LaunchedEffect(mode, useCode, attempt) {
        if (useCode) flow.start(api, scope, mode, null, onChanged)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (mode == "work") tr("회사 또는 학교 계정으로 로그인") else tr("Microsoft로 로그인"), style = MaterialTheme.typography.titleLarge)
        if (useCode) {
            DeviceCodeContent(
                flow = flow, api = api, scope = scope, accountId = null,
                onChanged = onChanged, onDone = onDone, onCancel = onCancel,
                onRestart = { attempt++ }
            )
        } else {
            OAuthBrowserLauncher(
                api = api, provider = "microsoft", repairAccount = null,
                onChanged = onChanged, onDone = onDone, onCancel = onCancel,
                header = { if (mode == "personal") PersonalMicrosoftGuide() }
            )
        }
        if (redirect) TextButton({
            flow.stop()
            useCode = !useCode
        }, enabled = !flow.active) {
            Text(if (useCode) tr("대신 Microsoft 페이지에서 로그인") else tr("대신 코드 사용"))
        }
        if (useCode && mode == "personal") PersonalMicrosoftGuide()
        Text(
            if (caps.microsoftSharedApp(mode))
                tr("Microsoft에서 MailFlow를 확인되지 않은 앱으로 표시할 수 있습니다. 정상입니다. MailFlow 공용 앱은 Microsoft에 MailFlow를 알리는 역할만 합니다. Microsoft 페이지에서 직접 로그인하며, Microsoft는 접근 권한을 이 서버로 바로 보냅니다.")
            else tr("Microsoft 페이지에서 직접 로그인하며, Microsoft는 접근 권한을 이 서버로 바로 보냅니다."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun GoogleSignInPanel(
    api: MailApi,
    caps: IntegrationCaps,
    onChanged: () -> Unit,
    onDone: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("Google로 로그인"), style = MaterialTheme.typography.titleLarge)
        OAuthBrowserLauncher(
            api = api, provider = "google", repairAccount = null,
            onChanged = onChanged, onDone = onDone, onCancel = onCancel,
            footer = {
                Text(tr("Google 페이지에서 직접 로그인하며, Google은 접근 권한을 이 서버로 바로 보냅니다."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        )
    }
}

@Composable
private fun DeviceCodeContent(
    flow: MicrosoftLogin,
    api: MailApi,
    scope: CoroutineScope,
    accountId: String?,
    onChanged: () -> Unit,
    onDone: (() -> Unit)?,
    onCancel: (() -> Unit)?,
    onRestart: (() -> Unit)?
) {
    val context = LocalContext.current
    var copied by remember(flow.challenge?.str("userCode")) { mutableStateOf(false) }
    var retrying by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(2000); copied = false }
    }
    if (flow.outcome.isNotEmpty()) {
        val current = flow.result
        val failed = current != null && (
            current.str("connection") == "failed" || current.str("status") in setOf("declined", "expired", "wrong_account", "error", "lost")
        )
        val id = current?.str("accountId").orEmpty()
        val outcomeEmail = current?.str("email").orEmpty()
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
            color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(flow.outcome)
                if (retrying) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (failed && current?.str("code") == "ms_imap_disabled_personal") {
                        OutlinedButton({ runCatching { openMailBrowser(context, OUTLOOK_WEB_URL) } }, enabled = !retrying) {
                            Text(tr("Outlook.com 열기"))
                        }
                    }
                    if (failed && id.isNotBlank()) FilledTonalButton({
                        if (!retrying) {
                            retrying = true
                            scope.launch {
                                try {
                                    val report = api.request("POST", "/accounts/${encode(id)}/reconnect?wait=1") as JSONObject
                                    val next = JSONObject().apply {
                                        put("status", "success"); put("accountId", id)
                                        if (outcomeEmail.isNotEmpty()) put("email", outcomeEmail)
                                        put("connection", report.str("connection"))
                                        if (report.has("code")) put("code", report.str("code"))
                                        if (report.has("error")) put("error", report.str("error"))
                                    }
                                    flow.updateOutcome(next, accountId)
                                    if (report.str("connection") != "failed") onChanged()
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) {
                                    val next = JSONObject().apply {
                                        put("status", "success"); put("accountId", id)
                                        if (outcomeEmail.isNotEmpty()) put("email", outcomeEmail)
                                        put("connection", "failed"); put("error", e.userMessage())
                                    }
                                    flow.updateOutcome(next, accountId)
                                } finally { retrying = false }
                            }
                        }
                    }, enabled = !retrying) { Text(if (retrying) tr("확인 중…") else tr("다시 시도")) }
                    if (onRestart != null) OutlinedButton({ flow.stop(); onRestart?.invoke() }, enabled = !retrying) {
                        Text(if (current?.str("status") == "expired") tr("새 코드 받기") else tr("처음부터 다시"))
                    }
                    if (failed && onDone != null) TextButton({ flow.stop(); onDone?.invoke() }, enabled = !retrying) { Text(tr("완료")) }
                    if (onCancel != null) TextButton({ flow.stop(); onCancel?.invoke() }, enabled = !retrying) { Text(tr("닫기")) }
                }
            }
        }
        return
    }
    val challenge = flow.challenge
    if (challenge != null) {
        Text(tr("본인이 시작한 요청만 승인하세요. 아래 코드를 다른 사람에게 보내지 마세요."), style = MaterialTheme.typography.bodySmall)
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
            SelectionContainer {
                Text(challenge.str("userCode"), Modifier.padding(20.dp), style = MaterialTheme.typography.headlineMedium)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Button({
                runCatching { openMailBrowser(context, microsoftVerificationPage(challenge.str("verificationUri"))) }
            }) { Text(tr("Microsoft에서 코드 입력")) }
            OutlinedButton({
                val manager = context.getSystemService(ClipboardManager::class.java)
                if (manager != null) {
                    manager.setPrimaryClip(ClipData.newPlainText("device-code", challenge.str("userCode")))
                    copied = true
                }
            }) { Text(if (copied) tr("복사됨") else tr("코드 복사")) }
        }
        Text(tr("인증을 마치면 이 화면으로 돌아오세요."), style = MaterialTheme.typography.bodySmall)
    } else {
        Text(if (flow.checking) tr("메일함에 연결하는 중입니다.") else tr("인증 코드를 요청하고 있습니다."))
    }
    LinearProgressIndicator(Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ flow.stop(); onCancel?.invoke() }) { Text(tr("대기 중지")) }
        if (flow.checking) Text(tr("Microsoft 페이지에서 로그인을 마칠 때까지 기다리는 중…"), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun AccountSignInAgainScreen(
    api: MailApi,
    account: JSONObject,
    caps: IntegrationCaps,
    onClose: () -> Unit,
    onChanged: () -> Unit
) {
    val provider = account.str("oauth_provider")
    val publicClient = account.optBoolean("oauth_public_client", true)
    val lookupMicrosoft = provider == "microsoft" && !publicClient
    val scope = rememberCoroutineScope()
    val flow = remember(account.str("id")) { MicrosoftLogin() }
    var attempt by remember(account.str("id")) { mutableIntStateOf(0) }
    // A confidential Microsoft account can only use the browser flow when this server
    // has redirect support. Resolve that before starting either flow, as the web dialog does.
    var microsoftRedirect by remember(account.str("id")) {
        mutableStateOf<Boolean?>(if (lookupMicrosoft) null else false)
    }
    LaunchedEffect(api, account.str("id"), lookupMicrosoft) {
        if (!lookupMicrosoft) return@LaunchedEffect
        microsoftRedirect = try {
            IntegrationCaps.parse(api.request("GET", "/integrations/status") as JSONObject).microsoftWorkRedirect
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            caps.microsoftWorkRedirect
        }
    }
    DisposableEffect(account.str("id")) { onDispose { flow.stop() } }
    val useBrowser = signInAgainUsesBrowser(provider, publicClient, microsoftRedirect == true)
    val useCode = provider == "microsoft" && microsoftRedirect == false
    Scaffold(topBar = { DirectoryBar(tr("다시 로그인"), onClose) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(tr("이 계정을 다시 연결하려면 {1}(으)로 로그인하세요.", account.str("email_address")),
                style = MaterialTheme.typography.bodyLarge)
            if (useBrowser) {
                OAuthBrowserLauncher(
                    api = api, provider = provider, repairAccount = account,
                    onChanged = onChanged, onDone = onClose, onCancel = onClose,
                    footer = {
                        Text(
                            if (provider == "google") tr("Google 페이지에서 직접 로그인하며, Google은 접근 권한을 이 서버로 바로 보냅니다.")
                            else tr("Microsoft 페이지에서 직접 로그인하며, Microsoft는 접근 권한을 이 서버로 바로 보냅니다."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                )
            } else if (useCode) {
                LaunchedEffect(attempt) { flow.start(api, scope, null, account.str("id"), onChanged) }
                DeviceCodeContent(
                    flow = flow, api = api, scope = scope, accountId = account.str("id"),
                    onChanged = onChanged, onDone = onClose, onCancel = onClose,
                    onRestart = { attempt++ }
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun OAuthAccounts(mail: Mailbox, back: () -> Unit) {
    val actions = rememberAdminActions()
    val api = mail.api
    var caps by remember { mutableStateOf(IntegrationCaps()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf<String?>(null) }
    var repair by remember { mutableStateOf<JSONObject?>(null) }

    LaunchedEffect(api, revision) {
        loading = true
        error = ""
        try { caps = IntegrationCaps.parse(api.request("GET", "/integrations/status") as JSONObject) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage(); caps = IntegrationCaps() }
        finally { loading = false }
    }

    repair?.let { account ->
        AccountSignInAgainScreen(api, account, caps, onClose = { repair = null }, onChanged = { mail.load() })
        return
    }

    AdminFrame(tr("Google 및 Microsoft 연결"), back, actions) {
        if (api.demo) {
            AdminNote(tr("메일 서버에 로그인하면 계정을 연결할 수 있습니다."))
            return@AdminFrame
        }
        when (val selected = mode) {
            "google" -> {
                TextButton({ mode = null }, enabled = !actions.busy) { Text(tr("뒤로")) }
                GoogleSignInPanel(api, caps, onChanged = { mail.load() }, onDone = { mode = null; mail.load() }, onCancel = { mode = null })
                return@AdminFrame
            }
            "personal", "work" -> {
                val kind = if (selected == "work") "work" else "personal"
                TextButton({ mode = null }, enabled = !actions.busy) { Text(tr("뒤로")) }
                MicrosoftSignInPanel(api, caps, kind, onChanged = { mail.load() }, onDone = { mode = null; mail.load() }, onCancel = { mode = null })
                return@AdminFrame
            }
        }
        if (loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@AdminFrame
        }
        if (error.isNotBlank()) {
            AdminNote(error, danger = true)
            OutlinedButton({ revision++ }) { Text(tr("다시 시도")) }
        }
        if (caps.googleSignIn || caps.microsoftRedirectAny) {
            AdminNote(tr("브라우저 로그인을 사용하려면 웹에서도 같은 MailFlow 계정으로 로그인하세요. 기기 코드는 별도 로그인이 필요 없습니다."))
            WebAccessButton(api, tr("브라우저에서 MailFlow 로그인 확인"))
        }
        AdminHeading("Google")
        if (caps.googleSignIn) FilledTonalButton({ mode = "google" }, enabled = !actions.busy) { Text(tr("Google 로그인")) }
        else AdminNote(tr("서버에 Google OAuth 앱이 설정되지 않았습니다."))
        AdminHeading("Microsoft")
        if (caps.microsoftPersonal) {
            AdminNote(tr("개인 계정은 Outlook 웹의 메일 설정에서 IMAP 사용을 허용하세요."))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (caps.microsoftPersonal) FilledTonalButton({ mode = "personal" }, enabled = !actions.busy) {
                Text(tr("개인 계정 연결"))
            }
            if (caps.microsoftWork) FilledTonalButton({ mode = "work" }, enabled = !actions.busy) {
                Text(tr("회사 또는 학교 계정 연결"))
            }
        }
        if (!caps.microsoftPersonal && !caps.microsoftWork && !caps.microsoftRedirectAny) {
            AdminNote(tr("서버에 Microsoft 로그인이 설정되지 않았습니다."))
        }
        AdminHeading(tr("기존 계정 다시 인증"))
        val accounts = mail.accounts.filter { it.str("oauth_provider") in setOf("google", "microsoft") }
        if (accounts.isEmpty()) AdminNote(tr("Google 또는 Microsoft로 연결한 계정이 없습니다."))
        accounts.forEach { account ->
            val provider = account.str("oauth_provider")
            val useBrowser = signInAgainUsesBrowser(provider, account.optBoolean("oauth_public_client", true),
                caps.microsoftWorkRedirect)
            val label = if (useBrowser) tr("브라우저 로그인") else tr("Microsoft 기기 코드")
            AdminRow(account.str("email_address"), label, Icons.Outlined.ManageAccounts) { repair = account }
        }
        OutlinedButton({ mail.load(); actions.reload(); revision++ }, enabled = !mail.loading) { Text(tr("계정 새로고침")) }
    }
}
