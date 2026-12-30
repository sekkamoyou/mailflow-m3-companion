package dev.mailflow.m3

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SignIn { LOGIN, REGISTER, TOTP, EMAIL, ENROLL, LOCKED, RESTORE }

class MailViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
    internal val localServerAccess = LocalServerAccess()
    private var connection: HttpMailApi? = null
    var server by mutableStateOf(store.lastServer)
        private set
    internal var policy by mutableStateOf<AuthPolicy?>(null)
        private set
    internal var policyLoading by mutableStateOf(false)
        private set
    internal var policyError by mutableStateOf("")
        private set
    internal var verifiedInvite by mutableStateOf<VerifiedInvite?>(null)
        private set
    internal var authEntry by mutableStateOf<AuthEntryLink?>(null)
        private set
    internal var authReset by mutableStateOf<AuthEntryLink?>(null)
        private set
    private var deferredAuthEntry: AuthEntryLink? = null
    private var deferredAuthProblem: String? = null
    internal var enrollmentQr by mutableStateOf("")
        private set
    private var policyJob: Job? = null
    var username by mutableStateOf("")
    var stage by mutableStateOf(SignIn.RESTORE)
    var authError by mutableStateOf("")
    var hint by mutableStateOf("")
    var trustOffered by mutableStateOf(false)
    var rememberDevice by mutableStateOf(false)
    var notice by mutableStateOf("")
    var share by mutableStateOf<ComposeSeed?>(null)
    var logoutUrl by mutableStateOf<String?>(null)
        private set
    private var browserLogin: BrowserLogin? = null
    var busy by mutableStateOf(false)
    var mailbox by mutableStateOf<Mailbox?>(null)
        private set
    private var lockJob: Job? = null
    private var lockDraftJob: Job? = null
    private var lockDraftPending: LockDraftPending? = null
    private val lockDraftStore by lazy { LockDraftStore(getApplication<Application>()) }
    private var logoutJob: Job? = null
    private var lastInteraction = SystemClock.elapsedRealtime()

    init { restore() }

    fun handle(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            val pending = browserLogin
            if (pending != null) {
                val code = intent.data?.let(pending::codeFromCallback)
                if (code != null) {
                    if (mailbox != null || busy) return
                    browserLogin = null
                    attempt {
                        val api = client(pending.origin)
                        api.request("POST", "/auth/android/exchange", json("code" to code, "verifier" to pending.verifier))
                        finishLogin(api)
                    }
                    return
                }
            }
            when (val parsed = parseAuthEntryDeepLink(intent.data?.toString())) {
                is AuthDeepLinkResult.Entry -> offerAuthEntry(parsed.entry)
                AuthDeepLinkResult.Malformed -> reportAuthEntryProblem(tr("유효한 초대 또는 재설정 링크가 아닙니다."))
                AuthDeepLinkResult.NotAuth -> Unit
            }
            return
        }
        if (intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SENDTO, Intent.ACTION_SEND_MULTIPLE)) {
            val text = textOnlyShareText(intent)
            viewModelScope.launch {
                try {
                    if (text != null) {
                        when (val result = withContext(Dispatchers.Default) { classifyAuthShareText(text) }) {
                            is AuthShareResult.Entry -> {
                                offerAuthEntry(result.entry)
                                return@launch
                            }
                            is AuthShareResult.Rejected -> {
                                val message = when (result.problem) {
                                    AuthShareProblem.MULTIPLE -> tr("초대 또는 재설정 링크는 한 번에 하나만 공유하세요.")
                                    AuthShareProblem.MALFORMED -> tr("공유한 텍스트에 유효한 초대 또는 재설정 링크가 없습니다.")
                                    AuthShareProblem.TOKEN -> tr("초대 또는 재설정 코드는 로그인 화면의 입력란에 직접 붙여넣으세요.")
                                }
                                reportAuthEntryProblem(message)
                                return@launch
                            }
                            AuthShareResult.Ordinary -> Unit
                        }
                    }
                    share = sharedMail(getApplication(), intent)
                    if (mailbox?.composing != null) mailbox?.show(tr("현재 메일 작성을 마친 뒤 공유한 내용이 열립니다."))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    mailbox?.show(e.userMessage()) ?: run { authError = e.userMessage() }
                }
            }
        }
    }

    private fun textOnlyShareText(intent: Intent): String? {
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null
        val hasStream = when (action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) != null
            Intent.ACTION_SEND_MULTIPLE -> !IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).isNullOrEmpty()
            else -> false
        }
        if (hasStream) return null
        val clipUris = intent.clipData?.let { clip ->
            (0 until clip.itemCount).any { clip.getItemAt(it).uri != null }
        } == true
        if (clipUris) return null
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: return null
        if (text.isBlank() || text.length > 2_000_000) return null
        return text
    }

    private fun offerAuthEntry(entry: AuthEntryLink) {
        val deferred = deferredAuthEntry
        if (deferred != null && deferred.type == entry.type && deferred.origin == entry.origin && deferred.link == entry.link) return
        if (stage == SignIn.RESTORE) {
            if (deferredAuthEntry == null) deferredAuthEntry = entry
            return
        }
        if (stage == SignIn.LOCKED) {
            notice = tr("초대 또는 재설정 링크는 잠금을 해제하고 로그아웃한 뒤 확인하세요.")
            return
        }
        if (mailbox != null) {
            mailbox?.show(tr("초대 또는 재설정 링크는 로그아웃 후 로그인 화면에서 확인하세요."))
            return
        }
        if (stage != SignIn.LOGIN && stage != SignIn.REGISTER) {
            notice = tr("로그인을 마친 뒤 초대 또는 재설정 링크를 다시 열어 주세요.")
            return
        }
        if (busy || authReset != null) {
            if (deferredAuthEntry == null) deferredAuthEntry = entry
            return
        }
        if (authEntry != null) return
        authError = ""
        notice = ""
        authEntry = entry
    }

    private fun reportAuthEntryProblem(message: String) {
        when {
            stage == SignIn.RESTORE -> if (deferredAuthProblem == null) deferredAuthProblem = message
            stage == SignIn.LOCKED -> notice = message
            mailbox != null -> mailbox?.show(message)
            else -> authError = message
        }
    }

    private fun drainDeferredAuthEntry() {
        if (busy || stage == SignIn.RESTORE) return
        val problem = deferredAuthProblem
        deferredAuthProblem = null
        if (problem != null) reportAuthEntryProblem(problem)
        val next = deferredAuthEntry ?: return
        deferredAuthEntry = null
        offerAuthEntry(next)
    }

    internal fun authEntryMatchesServer(entry: AuthEntryLink): Boolean =
        runCatching { serverOrigin(server) }.getOrNull() == entry.origin

    internal fun dismissAuthEntry() {
        if (busy) return
        authEntry = null
        authError = ""
        drainDeferredAuthEntry()
    }

    internal fun confirmAuthEntry() {
        val entry = authEntry ?: return
        if (busy || mailbox != null || (stage != SignIn.LOGIN && stage != SignIn.REGISTER)) return
        val origin = runCatching { serverOrigin(server) }.getOrNull()
        if (origin == null || origin != entry.origin) {
            authError = tr("이 링크는 {1} 서버용입니다. 서버 주소를 직접 입력해 확인하세요.", entry.origin)
            return
        }
        attempt {
            require(serverOrigin(server) == entry.origin) {
                tr("이 링크는 {1} 서버용입니다. 서버 주소를 직접 입력해 확인하세요.", entry.origin)
            }
            val api = signInApi(origin)
            val current = policy?.takeIf { it.origin == origin } ?: api.authPolicy(origin).also { policy = it }
            require(!current.ssoOnly) { tr("이 서버에서는 통합 로그인만 사용할 수 있습니다.") }
            when (entry.type) {
                AuthLink.INVITE -> {
                    val verified = api.validateInvite(origin, entry.link)
                    verifiedInvite = verified
                    authEntry = null
                    if (deferredAuthEntry?.type == entry.type && deferredAuthEntry?.origin == entry.origin &&
                        deferredAuthEntry?.link == entry.link) deferredAuthEntry = null
                    stage = SignIn.REGISTER
                }
                AuthLink.RESET -> {
                    authToken(origin, entry.link, AuthLink.RESET)
                    verifiedInvite = null
                    authEntry = null
                    if (deferredAuthEntry?.type == entry.type && deferredAuthEntry?.origin == entry.origin &&
                        deferredAuthEntry?.link == entry.link) deferredAuthEntry = null
                    if (stage == SignIn.REGISTER) stage = SignIn.LOGIN
                    authReset = entry
                }
            }
        }
    }

    internal fun dismissAuthReset() {
        if (busy) return
        authReset = null
        authError = ""
        drainDeferredAuthEntry()
    }

    internal fun submitAuthReset(password: String, confirmation: String) {
        val entry = authReset ?: return
        if (busy) return
        recover("", entry.link, password, confirmation) {
            authReset = null
        }
    }

    fun editServer(value: String) {
        if (value == server) return
        localServerAccess.clearDenial()
        policyJob?.cancel()
        policyLoading = false
        policyError = ""
        policy = null
        browserLogin = null
        verifiedInvite = null
        val nextOrigin = runCatching { serverOrigin(value) }.getOrNull()
        if (authReset != null && nextOrigin != authReset?.origin) authReset = null
        authError = ""
        notice = ""
        server = value
    }

    fun checkServer(refresh: Boolean = false) {
        if (busy || server.isBlank() || (!refresh && (policyLoading || policy != null))) return
        policyJob?.cancel()
        policyLoading = true
        policyError = ""
        policyJob = viewModelScope.launch {
            try {
                val origin = serverOrigin(server)
                val api = signInApi(origin)
                val current = api.authPolicy(origin)
                policy = current
                if (current.ssoOnly && stage == SignIn.REGISTER && !busy) stage = SignIn.LOGIN
                policy = current.copy(providers = api.authProviders())
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { policyError = e.userMessage() }
            finally { if (isActive) policyLoading = false }
        }
    }

    fun checkInvite(value: String) = attempt {
        verifiedInvite = null
        val origin = serverOrigin(server)
        val api = signInApi(origin)
        val current = policy?.takeIf { it.origin == origin } ?: api.authPolicy(origin).also { policy = it }
        require(!current.ssoOnly) { tr("이 서버에서는 통합 로그인만 사용할 수 있습니다.") }
        verifiedInvite = api.validateInvite(origin, value)
    }

    fun startBrowserLogin(provider: String? = null, open: (String) -> Unit) = attempt {
        val origin = serverOrigin(server)
        val current = policy?.takeIf { it.origin == origin }
        require(provider == null || current?.providers?.any { it.slug == provider } == true) {
            tr("지원하지 않는 통합 로그인 제공자입니다.")
        }
        val api = signInApi(origin)
        when (api.androidAuthSupport(origin)) {
            AndroidAuthSupport.SUPPORTED -> Unit
            AndroidAuthSupport.UNSUPPORTED ->
                throw IllegalStateException(androidPkceUnsupportedMessage(current?.ssoOnly != true))
        }
        val pending = BrowserLogin(origin, provider)
        browserLogin = pending
        server = origin
        try { open(pending.url) } catch (e: Exception) {
            if (e is CancellationException) throw e
            browserLogin = null
            throw IllegalStateException(tr("웹 브라우저를 열 수 없습니다."))
        }
    }

    fun recover(email: String, token: String, newPassword: String, confirmation: String, completed: () -> Unit) = attempt {
        browserLogin = null
        val api = signInApi(serverOrigin(server))
        if (token.isBlank()) {
            require(email.trim().matches(directoryAddress)) { tr("복구 이메일 주소를 확인하세요.") }
            api.request("POST", "/auth/forgot-password", json("email" to email.trim()))
            notice = tr("등록된 복구 주소라면 비밀번호 재설정 링크가 전송됩니다.")
        } else {
            require(policy?.takeIf { it.origin == api.origin }?.ssoOnly != true) {
                tr("이 서버에서는 통합 로그인만 사용할 수 있습니다.")
            }
            val code = authToken(api.origin, token, AuthLink.RESET)
            newPasswordCheck(newPassword, confirmation)
            api.request("POST", "/auth/reset-password", json("token" to code, "password" to newPassword))
            notice = tr("새 비밀번호로 로그인하세요.")
            completed()
        }
    }

    private suspend fun finishLogin(api: HttpMailApi, result: JSONObject? = null) {
        val cookie = checkNotNull(api.cookie) { tr("로그인 쿠키가 없습니다. 서버 설정을 확인하세요.") }
        val user = result?.optJSONObject("user")?.takeIf { it.has("hasLockPin") }
            ?: (api.request("GET", "/auth/me") as JSONObject).getJSONObject("user")
        withContext(Dispatchers.IO) { store.save(api.origin, cookie, api.trusted) }
        connect(api, user)
    }

    private suspend fun ensureServerAccess(origin: String) {
        if (localServerAccess.denied) {
            localServerAccess.clearDenial()
            policyError = ""
            authError = ""
        }
        localServerAccess.ensure(getApplication(), origin)
    }

    private suspend fun signInApi(origin: String): HttpMailApi {
        ensureServerAccess(origin)
        return HttpMailApi(origin)
    }

    private suspend fun client(origin: String, cookie: String? = null): HttpMailApi {
        ensureServerAccess(origin)
        lateinit var api: HttpMailApi
        val trust = withContext(Dispatchers.IO) { store.trusted(origin) }
        api = HttpMailApi(origin, cookie, trust) { error ->
            viewModelScope.launch {
                if (connection === api && (mailbox != null || stage == SignIn.LOCKED)) {
                    if (error.status == 423) lock(false)
                    else {
                        reset(forgetDevice = error.details.optBoolean("signedOut"))
                        authError = tr("로그인 세션이 만료되었습니다. 다시 로그인하세요.")
                    }
                }
            }
        }
        connection = api
        return api
    }

    private fun attempt(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        authError = ""
        notice = ""
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stage == SignIn.RESTORE && e is ApiError && e.status == 401) {
                    val carriedEntry = deferredAuthEntry
                    val carriedProblem = deferredAuthProblem
                    reset(forgetDevice = false)
                    deferredAuthEntry = carriedEntry
                    deferredAuthProblem = carriedProblem
                }
                authError = e.userMessage()
            } finally {
                busy = false
                if (stage != SignIn.RESTORE) drainDeferredAuthEntry()
            }
        }
    }

    fun restore() = attempt {
        val record = withContext(Dispatchers.IO) { store.read() }
        if (record == null) {
            withContext(Dispatchers.IO) { store.setLocked(false) }
            stage = SignIn.LOGIN
        } else {
            server = record.first
            val api = client(record.first, record.second)
            connect(api, (api.request("GET", "/auth/me") as JSONObject).getJSONObject("user"))
        }
    }

    fun signIn(secret: String, invite: String) = attempt {
        browserLogin = null
        val api = if (stage == SignIn.LOGIN || stage == SignIn.REGISTER) {
            client(serverOrigin(server)).also { server = it.origin }
        } else checkNotNull(connection)
        val code = json("code" to secret.trim(), "rememberDevice" to (trustOffered && rememberDevice))
        val credentials = json("username" to username.trim(), "password" to secret)
        // An IME submit can arrive before the asynchronous policy lookup finishes.
        // Never post a password to a server that has disabled password authentication.
        suspend fun currentPolicy() = policy?.takeIf { it.origin == api.origin }
            ?: api.authPolicy(api.origin).also { policy = it }
        val result = when (stage) {
            SignIn.LOGIN -> {
                require(!currentPolicy().ssoOnly) { tr("이 서버에서는 통합 로그인만 사용할 수 있습니다.") }
                api.request("POST", "/auth/login", credentials)
            }
            SignIn.REGISTER -> {
                val current = currentPolicy()
                api.request("POST", "/auth/register", current.registrationBody(username, secret, invite, verifiedInvite))
            }
            SignIn.EMAIL -> api.request("POST", "/auth/2fa/verify-email-otp", code)
            SignIn.TOTP -> api.request("POST", "/auth/2fa/challenge", code)
            SignIn.ENROLL -> api.request("POST", "/auth/2fa/enrollment/enable", code)
            SignIn.LOCKED -> {
                try {
                    api.request("POST", "/auth/unlock", json("pin" to secret))
                } catch (e: ApiError) {
                    if (e.status == 401 && (e.details.optBoolean("signedOut") || e.details.str("error") == "Not authenticated")) {
                        reset(forgetDevice = e.details.optBoolean("signedOut"))
                        authError = tr("로그인 세션이 만료되었습니다. 다시 로그인하세요.")
                        return@attempt
                    }
                    throw e
                }
                val me = api.request("GET", "/auth/me") as JSONObject
                val outcome = restoreLockDraftAfterUnlock(api, me)
                if (connection !== api || stage != SignIn.LOCKED) return@attempt
                when (outcome) {
                    LockDraftRestoreResult.StillLocked -> {
                        authError = tr("잠금을 해제하지 못했습니다. 다시 시도하세요.")
                        return@attempt
                    }
                    LockDraftRestoreResult.Retry -> {
                        authError = tr("요청을 완료하지 못했습니다. 연결을 확인한 후 다시 시도하세요.")
                        return@attempt
                    }
                    else -> {
                        withContext(Dispatchers.IO) { store.setLocked(false) }
                        finishLogin(api, me)
                        when (outcome) {
                            is LockDraftRestoreResult.Restored -> restoreLockedComposer(outcome.seed)
                            LockDraftRestoreResult.Lost -> mailbox?.show(tr("메시지를 복원할 수 없습니다"))
                            else -> Unit
                        }
                    }
                }
                return@attempt
            }
            SignIn.RESTORE -> return@attempt
        } as JSONObject
        if (stage == SignIn.LOGIN) {
            rememberDevice = false
            trustOffered = result.optBoolean("deviceTrustAvailable")
        }
        when {
            result.optBoolean("requiresTOTP") -> stage = SignIn.TOTP
            result.optBoolean("requiresEmailOTP") -> {
                stage = SignIn.EMAIL
                hint = result.str("emailHint")
                if (result.optBoolean("emailSendFailed")) authError = tr("인증 코드 전송에 실패했습니다. 다시 전송하세요.")
            }
            result.optBoolean("requiresMFAEnrollment") -> {
                val setup = api.request("GET", "/auth/2fa/enrollment/setup") as JSONObject
                hint = setup.getString("secret")
                enrollmentQr = setup.str("qrCode")
                stage = SignIn.ENROLL
            }
            else -> finishLogin(api, result)
        }
    }

    fun resend() = attempt {
        hint = (connection!!.request("POST", "/auth/2fa/send-email-otp") as JSONObject).str("emailHint")
        notice = tr("인증 코드를 다시 보냈습니다.")
    }

    private suspend fun connect(api: HttpMailApi, user: JSONObject) {
        policyJob?.cancel()
        policyLoading = false
        verifiedInvite = null
        authEntry = null
        authReset = null
        enrollmentQr = ""
        username = user.str("username")
        browserLogin = null
        hint = ""
        val localLocked = withContext(Dispatchers.IO) { store.locked }
        val serverLocked = user.optBoolean("locked")
        if (serverLocked || localLocked) {
            MailNotifications.pause(getApplication())
            withContext(Dispatchers.IO) { store.setLocked(true) }
            stage = SignIn.LOCKED
            authError = ""
            mailbox?.pause()
            if (!serverLocked) {
                // The lock request never reached the server (offline or restarting). Keep the local
                // lock and send it again rather than lifting the lock or signing the user out.
                try { api.request("POST", "/auth/lock") }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (api === connection && stage == SignIn.LOCKED) {
                        authError = tr("서버에 잠금을 요청하지 못했습니다. 연결이 복구되면 다시 시도합니다.")
                    }
                }
            }
            return
        }
        withContext(Dispatchers.IO) { store.setLocked(false) }
        clearLockDraft()
        stage = SignIn.LOGIN
        lastInteraction = SystemClock.elapsedRealtime()
        if (mailbox == null) mailbox = Mailbox(api, user, viewModelScope)
        else mailbox?.let {
            it.user = user
            it.hasPin = user.optBoolean("hasLockPin")
        }
        mailbox?.load()
    }

    fun preview() {
        if (busy) return
        browserLogin = null
        authEntry = null
        authReset = null
        deferredAuthEntry = null
        deferredAuthProblem = null
        policyJob?.cancel()
        policyLoading = false
        val sample = SampleMailbox(getApplication<Application>().resources.openRawResource(R.raw.sample_mail).use { it.readBytes() })
        mailbox = Mailbox(sample, sample.user, viewModelScope).also { it.load() }
    }

    fun interacted() { lastInteraction = SystemClock.elapsedRealtime() }

    fun watchIdle() {
        lockJob?.cancel()
        val mail = mailbox ?: return
        if (!mail.hasPin || stage == SignIn.LOCKED) return
        lockJob = viewModelScope.launch {
            while (mail === mailbox) {
                val minutes = mail.prefs.optInt("autoLockMinutes", 0)
                if (minutes > 0 && SystemClock.elapsedRealtime() - lastInteraction >= minutes * 60_000L) {
                    lock()
                    break
                }
                delay(1000)
            }
        }
    }

    fun lock(notifyServer: Boolean = true) {
        if (stage == SignIn.LOCKED) return
        mailbox?.clearComposerHistory()
        val pending = captureLockDraftForLock()
        MailNotifications.pause(getApplication())
        if (connection != null) store.setLocked(true)
        stage = SignIn.LOCKED
        authError = ""
        notice = ""
        mailbox?.pause()
        if (pending != null) startLockDraftUpload(pending)
        if (!notifyServer) return
        val api = connection ?: return
        viewModelScope.launch {
            try {
                api.request("POST", "/auth/lock")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (api === connection && stage == SignIn.LOCKED) {
                    authError = tr("서버에 잠금을 요청하지 못했습니다. 연결이 복구되면 다시 시도합니다.")
                }
            }
        }
    }

    // Only an active, unsent composer is handed to the server. Sending, queued, scheduled,
    // demo and completed states stay untouched; their composer is not detached from the mailbox.
    private fun captureLockDraftForLock(): LockDraftPending? {
        val mail = mailbox ?: return null
        val api = connection ?: return null
        if (api.demo) return null
        val seed = mail.composing ?: return null
        val session = seed.session ?: return null
        if (!lockDraftEligible(seed, session)) return null
        val userId = mail.user.str("id")
        val owner = lockDraftOwner(api.origin, userId, api.cookie) ?: return null
        lockDraftJob?.cancel()
        lockDraftJob = null
        lockDraftPending?.clear()
        val pending = LockDraftPending(
            token = newLockDraftToken(),
            owner = owner,
            origin = api.origin,
            userId = userId,
            seed = seed,
            form = session.form,
            savedCopy = session.savedCopy?.let { JSONObject(it.toString()) },
            dirty = session.dirty,
            uncertainSave = session.uncertainSave,
            deferredNames = session.deferredNames,
            draftParts = session.draftParts.toMap()
        )
        lockDraftPending = pending
        mail.composing = null
        return pending
    }

    private fun startLockDraftUpload(pending: LockDraftPending) {
        val api = connection ?: return
        lockDraftJob?.cancel()
        lockDraftJob = viewModelScope.launch {
            withContext(Dispatchers.IO) { lockDraftStore.save(pending.owner, pending.token) }
            if (stage != SignIn.LOCKED || lockDraftPending !== pending || connection !== api) return@launch
            val data = withContext(Dispatchers.IO) {
                val source = pending.seed
                val form = pending.form
                if (source == null || form == null) null
                else captureLockDraftPayload(
                    token = pending.token,
                    source = source,
                    form = form,
                    savedCopy = pending.savedCopy,
                    dirty = pending.dirty,
                    uncertainSave = pending.uncertainSave,
                    deferredNames = pending.deferredNames,
                    draftParts = pending.draftParts,
                    readFile = { file, limit ->
                        val uri = file.uri
                        if (uri == null) null
                        else readLockDraftUri(getApplication<Application>().contentResolver, uri, limit)
                    }
                )
            }
            if (stage != SignIn.LOCKED || lockDraftPending !== pending || connection !== api) return@launch
            if (data == null) {
                pending.markRefused()
                return@launch
            }
            pending.data = data
            var attempt = 0
            while (true) {
                if (stage != SignIn.LOCKED || lockDraftPending !== pending || connection !== api) return@launch
                when (uploadLockDraftStash(api, pending.token, data)) {
                    LockDraftUploadResult.Stored -> {
                        if (lockDraftPending === pending) pending.markStored()
                        return@launch
                    }
                    LockDraftUploadResult.Refused -> {
                        if (lockDraftPending === pending) pending.markRefused()
                        return@launch
                    }
                    LockDraftUploadResult.Retry -> {
                        val wait = LOCK_DRAFT_RETRY_MS[minOf(attempt, LOCK_DRAFT_RETRY_MS.lastIndex)]
                        attempt++
                        delay(wait)
                    }
                }
            }
        }
    }

    // Runs after the PIN unlock succeeds and before the mailbox is shown. GET is always asked
    // even when a memory copy exists: the server consumes the slot once and 423 keeps us locked.
    private suspend fun restoreLockDraftAfterUnlock(api: HttpMailApi, me: JSONObject): LockDraftRestoreResult {
        lockDraftJob?.cancel()
        lockDraftJob = null
        val userId = me.optJSONObject("user")?.str("id").orEmpty()
        val owner = lockDraftOwner(api.origin, userId, api.cookie)
        val pending = lockDraftPending?.takeIf {
            owner != null && it.owner == owner && it.origin == api.origin && it.userId == userId
        }
        if (lockDraftPending != null && pending == null) {
            lockDraftPending?.clear()
            lockDraftPending = null
        }
        val storedToken = if (owner != null) {
            withContext(Dispatchers.IO) { lockDraftStore.read(owner) }
        } else null
        val token = pending?.token ?: storedToken
        if (owner == null || token == null) {
            val fallback = pending?.takeMemorySeed()
            lockDraftPending?.clear()
            lockDraftPending = null
            withContext(Dispatchers.IO) { lockDraftStore.clear() }
            return if (fallback != null) LockDraftRestoreResult.Restored(fallback) else LockDraftRestoreResult.None
        }
        if (pending != null && storedToken != pending.token) {
            withContext(Dispatchers.IO) { lockDraftStore.save(owner, pending.token) }
        }
        if (!LOCK_DRAFT_TOKEN_RE.matches(token)) {
            val fallback = pending?.takeMemorySeed()
            lockDraftPending?.clear()
            lockDraftPending = null
            withContext(Dispatchers.IO) { lockDraftStore.clear() }
            return if (fallback != null) LockDraftRestoreResult.Restored(fallback) else LockDraftRestoreResult.None
        }
        return when (val fetched = fetchLockDraftStash(api, token)) {
            LockDraftFetchResult.Locked -> LockDraftRestoreResult.StillLocked
            LockDraftFetchResult.Retry -> LockDraftRestoreResult.Retry
            is LockDraftFetchResult.Found -> {
                val decoded = decodeLockDraft(fetched.data)
                val fallback = if (decoded == null) pending?.takeMemorySeed() else null
                lockDraftPending?.clear()
                lockDraftPending = null
                withContext(Dispatchers.IO) { lockDraftStore.clear() }
                when {
                    decoded != null -> LockDraftRestoreResult.Restored(decoded)
                    fallback != null -> LockDraftRestoreResult.Restored(fallback)
                    else -> LockDraftRestoreResult.Lost
                }
            }
            LockDraftFetchResult.NotFound, LockDraftFetchResult.Invalid -> {
                val fallback = pending?.takeMemorySeed()
                lockDraftPending?.clear()
                lockDraftPending = null
                withContext(Dispatchers.IO) { lockDraftStore.clear() }
                if (fallback != null) LockDraftRestoreResult.Restored(fallback) else LockDraftRestoreResult.Lost
            }
        }
    }

    private fun restoreLockedComposer(seed: ComposeSeed) {
        val mail = mailbox ?: return
        if (stage != SignIn.LOGIN) return
        if (mail.composing == null) {
            mail.composing = seed
        } else if (mail.composing !== seed && mail.editors.none { it === seed }) {
            mail.editors.add(seed)
        }
    }

    private fun clearLockDraft() {
        lockDraftJob?.cancel()
        lockDraftJob = null
        lockDraftPending?.clear()
        lockDraftPending = null
        lockDraftStore.clear()
    }

    fun reset(forgetDevice: Boolean = false) {
        policyJob?.cancel()
        policyLoading = false
        localServerAccess.clearDenial()
        clearLockDraft()
        logoutJob?.cancel()
        logoutJob = null
        logoutUrl = null
        MailNotifications.clear(getApplication())
        browserLogin = null
        share = null
        lockJob?.cancel()
        mailbox?.close()
        mailbox = null
        connection = null
        hint = ""
        enrollmentQr = ""
        verifiedInvite = null
        authEntry = null
        authReset = null
        deferredAuthEntry = null
        deferredAuthProblem = null
        notice = ""
        authError = ""
        store.clear(forgetDevice)
        trustOffered = false
        rememberDevice = false
        stage = SignIn.LOGIN
    }

    fun consumedLogoutUrl() { logoutUrl = null }

    fun logout() {
        val api = connection
        val push = PushTransport.logoutEndpoint(getApplication(), api)
        reset(forgetDevice = true)
        if (api == null) return
        logoutJob = viewModelScope.launch {
            try {
                val endpoint = withContext(Dispatchers.IO) { push?.invoke() }
                val response = api.request("POST", "/auth/logout", endpoint?.let { json("pushEndpoint" to it) }) as? JSONObject
                val raw = response?.str("endSessionUrl")
                val target = oidcLogoutUrl(raw)
                if (connection != null || stage != SignIn.LOGIN) return@launch
                if (target != null) logoutUrl = target
                else if (!raw.isNullOrBlank()) {
                    authError = tr("제공자 로그아웃 주소가 안전하지 않아 로컬에서만 로그아웃했습니다.")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (connection == null && stage == SignIn.LOGIN) {
                    authError = tr("기기에서 로그아웃했지만 서버 세션을 종료하지 못했습니다.")
                }
            }
        }
    }
}
