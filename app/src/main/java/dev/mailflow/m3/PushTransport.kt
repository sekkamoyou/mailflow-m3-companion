package dev.mailflow.m3

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import java.util.UUID

// Process callbacks can arrive after logout, re-registration or a cold start.
// Never infer the current recipient from a message body, URL or distributor name.
internal object PushTransport {
    private const val INSTANCE = "up.instance"
    private const val ENDPOINT = "up.endpoint"
    private const val NATIVE = "up.native"
    private const val CHANNEL = "up.channel"
    private const val LAST = "up.last"
    private const val VAPID = "up.vapid"
    private const val PREFERRED = "up.preferred"
    private const val MODE = "up.mode"
    private const val DIRECT = "up.direct"
    private const val NONCE = "up.nonce"
    private const val REFRESH_MS = 6 * 60 * 60 * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connector = Mutex()
    private val subscriptions = Mutex()
    private var registration: Job? = null
    private var deadline: Job? = null
    private var sendTest: Job? = null
    private var reconnect: Job? = null
    private var attempts = 0
    private var receiptJob: Job? = null
    private var currentApi: HttpMailApi? = null
    private var generation = 0L
    var state by mutableStateOf(PushState.OFF)
        private set
    var provider by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var testing by mutableStateOf(false)
        private set
    var testStatus by mutableStateOf("")
        private set
    var legacy by mutableStateOf(false)
        private set

    fun mode(context: Context): PushMode = PushMode.entries.firstOrNull {
        it.name == context.alerts.getString(MODE, null)
    } ?: PushMode.AUTO

    fun rememberChoice(context: Context, previouslyEnabled: Boolean) {
        // Upgrading an existing direct connection must not silently involve a new provider.
        if (!context.alerts.contains(MODE)) {
            val choice = if (previouslyEnabled) PushMode.DIRECT else PushMode.AUTO
            context.alerts.edit { putString(MODE, choice.name) }
        }
    }

    fun selected(context: Context) = context.alerts.getString(PREFERRED, null).orEmpty()

    fun providers(context: Context): Map<String, String> = runCatching {
        UnifiedPush.getDistributors(context).distinct().associateWith { pkg ->
            if (pkg == context.packageName) "Google Play services" else pkg
        }
    }.getOrDefault(emptyMap())

    fun direct(context: Context) = context.alerts.getBoolean(DIRECT, false)

    fun owns(context: Context, slot: String): Boolean =
        slot.isNotBlank() && slot == context.alerts.getString("session", null) &&
            context.alerts.contains("owner") && !SessionStore(context).locked &&
            context.notifications.areNotificationsEnabled()

    fun active(context: Context, slot: String): Boolean =
        owns(context, slot) && !direct(context) && context.alerts.contains(ENDPOINT) &&
            context.alerts.contains(INSTANCE) && mode(context) != PushMode.DIRECT

    fun slot(context: Context, instance: String): String? {
        val slot = context.alerts.getString("session", null) ?: return null
        return slot.takeIf { instance == context.alerts.getString(INSTANCE, null) && owns(context, it) }
    }

    suspend fun client(context: Context, slot: String): HttpMailApi? {
        if (!owns(context, slot)) return null
        val record = withContext(Dispatchers.IO) { SessionStore(context).read() } ?: return null
        if (!owns(context, slot) || context.alerts.getString("owner", null)?.substringBefore('\n') != record.first) return null
        return HttpMailApi(record.first, record.second) {
            scope.launch {
                if (owns(context, slot)) MailNotifications.pause(context)
            }
        }
    }

    fun setMode(context: Context, mail: Mailbox, mode: PushMode) {
        if (mode(context) == mode || mail.api.demo) return
        context.alerts.edit { putString(MODE, mode.name) }
        restart(context, mail)
    }

    fun select(context: Context, mail: Mailbox, packageName: String) {
        if (mail.api.demo || packageName == selected(context)) return
        if (packageName.isNotEmpty() && packageName !in providers(context)) return
        context.alerts.edit { putString(PREFERRED, packageName) }
        restart(context, mail)
    }

    private fun restart(context: Context, mail: Mailbox) {
        if (MailNotifications.owner(mail) != context.alerts.getString("owner", null)) return
        // Invalidate old actions before opening a second delivery path.
        MailNotifications.pause(context)
        MailNotifications.start(context, mail)
    }

    fun retry(context: Context, mail: Mailbox) {
        if (mail.api.demo || MailNotifications.owner(mail) != context.alerts.getString("owner", null)) return
        registration?.cancel()
        reconnect?.cancel()
        deadline?.cancel()
        sendTest?.cancel()
        sendTest = null
        // Cancelling an in-flight test must not leave the button and status stuck waiting.
        testing = false
        testStatus = ""
        attempts = 0
        context.alerts.edit {
            remove(LAST)
            remove(NONCE)
        }
        MailNotifications.start(context, mail)
    }

    fun resume(context: Context, mail: Mailbox, slot: String) {
        val app = context.applicationContext
        val api = mail.api as? HttpMailApi ?: return
        if (!owns(app, slot)) return
        currentApi = api
        val prefs = app.alerts
        val mode = mode(app)
        if (mode == PushMode.DIRECT) {
            switchToDirect(app, slot, PushState.DIRECT)
            return
        }
        val choices = providers(app)
        val channel = choosePushProvider(choices.keys, selected(app), app.packageName)
        if (channel == null) {
            revoke(app, api)
            fail(app, slot, tr("이 기기에서 사용할 수 있는 푸시 서비스가 없습니다."))
            return
        }
        provider = choices.getValue(channel)
        if (registration?.isActive == true || deadline?.isActive == true || reconnect?.isActive == true) return
        attempts = 0
        val ready = active(app, slot)
        val elapsed = System.currentTimeMillis() - prefs.getLong(LAST, 0L)
        if (ready && channel == prefs.getString(CHANNEL, null) && elapsed in 0 until REFRESH_MS) {
            success(app)
            return
        }
        val ticket = ++generation
        error = ""
        if (!ready) state = PushState.REGISTERING
        fun valid() = generation == ticket && owns(app, slot)
        registration = scope.launch {
            try {
                val capabilities = withTimeoutOrNull(15000) {
                    pushCapability(api.request("GET", "/auth/push/vapid-key") as JSONObject)
                }
                if (!valid()) return@launch
                if (capabilities == null) {
                    fail(app, slot, tr("서버가 웹 푸시를 지원하지 않습니다."))
                    return@launch
                }
                val old = prefs.getString(INSTANCE, null)
                val rotate = old != null && (prefs.getString(VAPID, null) != capabilities.vapid ||
                    prefs.getString(CHANNEL, null) != channel || prefs.getBoolean(NATIVE, false) != capabilities.native)
                if (rotate) revoke(app, api)
                val instance = old?.takeUnless { rotate } ?: UUID.randomUUID().toString()
                prefs.edit {
                    putString(INSTANCE, instance)
                    putString(CHANNEL, channel)
                    putString(VAPID, capabilities.vapid)
                    putBoolean(NATIVE, capabilities.native)
                }
                deadline = scope.launch {
                    delay(30000)
                    if (valid() && slot(app, instance) == slot) fail(app, slot, tr("푸시 서비스에 등록하지 못했습니다."))
                }
                withContext(Dispatchers.IO) {
                    connector.withLock {
                        if (slot(app, instance) != slot) return@withLock
                        if (UnifiedPush.getSavedDistributor(app) != channel) UnifiedPush.saveDistributor(app, channel)
                        UnifiedPush.register(app, instance = instance, messageForDistributor = "MailFlow M3", vapid = capabilities.vapid)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (valid()) fail(app, slot, if (e is ApiError && e.status in listOf(404, 503))
                    tr("서버가 웹 푸시를 지원하지 않습니다.") else tr("푸시 서비스에 등록하지 못했습니다."))
            }
        }
    }

    private fun switchToDirect(context: Context, slot: String, next: PushState) {
        context.alerts.edit { putBoolean(DIRECT, true) }
        state = next
        MailNotifications.startDirect(context, slot)
    }

    private fun fail(context: Context, slot: String, reason: String) {
        if (!owns(context, slot)) return
        deadline?.cancel()
        if (active(context, slot)) {
            success(context)
            error = tr("푸시 구독을 갱신하지 못했습니다.")
            return
        }
        error = reason
        val next = pushRoute(mode(context), false)
        if (next == PushState.FALLBACK || next == PushState.DIRECT) switchToDirect(context, slot, next)
        else state = PushState.ERROR
    }

    private fun success(context: Context) {
        deadline?.cancel()
        reconnect?.cancel()
        attempts = 0
        val prefs = context.alerts
        prefs.edit { remove(DIRECT) }
        context.stopService(Intent(context, NotificationService::class.java))
        state = PushState.READY
        provider = prefs.getString(CHANNEL, null)?.let { if (it == context.packageName) "Google Play services" else it }.orEmpty()
        legacy = !prefs.getBoolean(NATIVE, false)
        error = ""
        MailNotifications.startError = ""
        MailNotifications.connection = tr("푸시 알림을 수신할 준비가 됐습니다.")
    }

    fun endpoint(context: Context, instance: String, endpoint: PushEndpoint) {
        val app = context.applicationContext
        val slot = slot(app, instance) ?: return
        val prefs = app.alerts
        val data = pushSubscription(endpoint.url, endpoint.pubKeySet?.pubKey, endpoint.pubKeySet?.auth,
            prefs.getString(CHANNEL, null) == app.packageName, prefs.getBoolean(NATIVE, false))
        if (data == null) return fail(app, slot, tr("푸시 서비스에 등록하지 못했습니다."))
        scope.launch {
            subscriptions.withLock {
                if (slot(app, instance) != slot) return@withLock
                val api = client(app, slot) ?: return@withLock
                try {
                    val old = readEndpoint(app, slot)
                    val sealed = withContext(Dispatchers.IO) { SessionStore(app).sealPush(slot, endpoint.url) }
                    if (slot(app, instance) != slot) return@withLock
                    api.request("POST", "/auth/push/subscribe", data)
                    if (slot(app, instance) != slot) {
                        unsubscribe(api, endpoint.url)
                        return@withLock
                    }
                    prefs.edit {
                        putString(ENDPOINT, sealed)
                        putLong(LAST, System.currentTimeMillis())
                    }
                    success(app)
                    PushDelivery.reconcile(app, slot)
                    if (old != null && old != endpoint.url) unsubscribe(api, old)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (slot(app, instance) == slot) fail(app, slot, tr("서버에 푸시 구독을 저장하지 못했습니다."))
                }
            }
        }
    }

    fun failed(context: Context, instance: String, disconnected: Boolean, retryable: Boolean = false) {
        val app = context.applicationContext
        val slot = slot(app, instance) ?: return
        // Play services may temporarily refuse a request after an APK update. Retry
        // the same registration, never a new account or an unselected distributor.
        val vapid = app.alerts.getString(VAPID, null)
        val delayMs = pushRetryDelay(attempts)
        if (retryable && delayMs != null && vapid != null && deadline?.isActive == true) {
            if (reconnect?.isActive == true) return
            attempts++
            reconnect = scope.launch {
                delay(delayMs)
                if (slot(app, instance) != slot || deadline?.isActive != true) return@launch
                try {
                    withContext(Dispatchers.IO) {
                        connector.withLock {
                            if (slot(app, instance) == slot) {
                                UnifiedPush.register(app, instance = instance, messageForDistributor = "MailFlow M3", vapid = vapid)
                            }
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (slot(app, instance) == slot) fail(app, slot, tr("푸시 서비스에 등록하지 못했습니다."))
                }
            }
            return
        }
        if (disconnected) {
            revoke(app, currentApi)
            PushDelivery.reset(app)
        }
        fail(app, slot, tr("푸시 서비스에 등록하지 못했습니다."))
    }

    private suspend fun unsubscribe(api: HttpMailApi, url: String) {
        try {
            api.request("POST", "/auth/push/unsubscribe", json("endpoint" to url))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Android leases also expire with the session. */ }
    }

    private suspend fun readEndpoint(context: Context, slot: String): String? {
        val sealed = context.alerts.getString(ENDPOINT, null) ?: return null
        return withContext(Dispatchers.IO) { SessionStore(context).openPush(slot, sealed) }
    }

    fun logoutEndpoint(context: Context, api: HttpMailApi?): (() -> String?)? {
        val app = context.applicationContext
        if (api == null || app.alerts.getString("owner", null)?.substringBefore('\n') != api.origin) return null
        val slot = app.alerts.getString("session", null) ?: return null
        val sealed = app.alerts.getString(ENDPOINT, null) ?: return null
        return { SessionStore(app).openPush(slot, sealed) }
    }

    private fun revoke(context: Context, api: HttpMailApi?) {
        val instance = context.alerts.getString(INSTANCE, null)
        val endpoint = logoutEndpoint(context, api)
        context.alerts.edit {
            remove(INSTANCE)
            remove(ENDPOINT)
            remove(NATIVE)
            remove(CHANNEL)
            remove(LAST)
            remove(VAPID)
            remove(NONCE)
        }
        if (instance != null) scope.launch(Dispatchers.IO) {
            connector.withLock { runCatching { UnifiedPush.unregister(context, instance) } }
        }
        if (endpoint != null && api != null) scope.launch {
            subscriptions.withLock {
                val url = withContext(Dispatchers.IO) { endpoint() } ?: return@withLock
                unsubscribe(api, url)
            }
        }
    }

    fun stop(context: Context, clearOwner: Boolean) {
        val app = context.applicationContext
        generation++
        registration?.cancel()
        deadline?.cancel()
        sendTest?.cancel()
        reconnect?.cancel()
        attempts = 0
        receiptJob?.cancel()
        revoke(app, currentApi)
        currentApi = null
        PushDelivery.reset(app)
        app.alerts.edit {
            remove(DIRECT)
            if (clearOwner) remove("up.receipt")
        }
        state = PushState.OFF
        provider = ""
        error = ""
        legacy = false
        testStatus = ""
        testing = false
    }

    fun acknowledge(context: Context, slot: String) {
        val app = context.applicationContext
        if (!active(app, slot)) return
        receiptJob?.cancel()
        receiptJob = scope.launch {
            delay(150)
            val endpoint = readEndpoint(app, slot) ?: return@launch
            val api = client(app, slot) ?: return@launch
            if (!active(app, slot)) return@launch
            val ids = PushDelivery.visibleIds(app, slot).distinct().takeLast(25)
            val receipt = if (ids.isEmpty()) app.alerts.getString("up.receipt", null) ?: return@launch
                else UUID.randomUUID().toString()
            app.alerts.edit { putString("up.receipt", receipt) }
            runCatching { api.request("POST", "/auth/push/notification-receipt", pushReceipt(endpoint, receipt, ids)) }
        }
    }

    fun test(context: Context, mail: Mailbox) {
        val app = context.applicationContext
        val slot = app.alerts.getString("session", null) ?: return
        if (testing || !active(app, slot) || app.alerts.getString("owner", null) != MailNotifications.owner(mail)) return
        if (!app.alerts.getBoolean(NATIVE, false)) {
            testStatus = tr("테스트 알림은 최신 컴패니언 서버에서 지원됩니다.")
            return
        }
        val nonce = UUID.randomUUID().toString()
        app.alerts.edit { putString(NONCE, nonce) }
        testing = true
        testStatus = tr("테스트 알림을 기다리는 중")
        sendTest = scope.launch {
            try {
                withTimeoutOrNull(60000) {
                    val url = readEndpoint(app, slot) ?: return@withTimeoutOrNull
                    if (!active(app, slot)) return@withTimeoutOrNull
                    mail.api.request("POST", "/auth/push/test", json("endpoint" to url, "nonce" to nonce))
                    delay(60000)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Acknowledgement is the only success condition. */ }
            if (owns(app, slot) && nonce == app.alerts.getString(NONCE, null)) {
                app.alerts.edit { remove(NONCE) }
                testStatus = tr("테스트 알림을 받지 못했습니다.")
                testing = false
            }
        }
    }

    fun receivedTest(app: Context, slot: String, nonce: String): Boolean {
        if (!active(app, slot) || nonce != app.alerts.getString(NONCE, null)) return false
        app.alerts.edit { remove(NONCE) }
        sendTest?.cancel()
        testing = false
        testStatus = tr("테스트 알림을 받았습니다.")
        return true
    }
}
