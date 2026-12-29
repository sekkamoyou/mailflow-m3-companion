package dev.mailflow.m3

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Keep a single mutation in flight per editor. Never retry a write on recomposition. */
internal class RuleWork(private val scope: CoroutineScope, private val mail: Mailbox) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    var confirmation by mutableStateOf<RulePrompt?>(null)

    suspend fun attempt(action: suspend () -> Unit) {
        busy = true
        error = ""
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        } finally {
            busy = false
        }
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        scope.launch { attempt(action) }
    }

    fun ask(title: String, text: String, label: String, action: suspend () -> Unit) {
        if (!busy) confirmation = RulePrompt(title, text, label, action)
    }

    fun leave(dirty: Boolean, back: () -> Unit) {
        when {
            busy -> mail.show(tr("작업을 완료한 뒤 돌아갈 수 있습니다."))
            dirty -> ask(tr("변경 사항을 버릴까요?"), tr("저장하지 않은 내용은 사라집니다."), tr("버리기")) { back() }
            else -> back()
        }
    }
}

internal data class RulePrompt(val title: String, val text: String, val label: String, val submit: suspend () -> Unit)

/** Shared run state for POST /rules/run; Mailbox.kt forwards rules_run_complete events here. */
internal class RuleRunTracker {
    var running by mutableStateOf(false)
        private set
    var result by mutableStateOf<JSONObject?>(null)
        private set
    var error by mutableStateOf("")
        private set

    fun started() {
        running = true
        result = null
        error = ""
    }

    fun failed(message: String) {
        running = false
        error = message
    }

    fun complete(event: JSONObject) {
        running = false
        val completed = event.opt("ok") == true &&
            ruleRunCount(event, "processed") != null && ruleRunCount(event, "matched") != null
        if (completed) {
            result = event
            error = ""
        } else {
            result = null
            error = when {
                event.opt("ok") == false -> tr("규칙을 실행하지 못했습니다.")
                else -> tr("서버와의 연결이 끊어졌습니다. 작업 결과를 확인하세요.")
            }
        }
    }

    // A reconnect without a completion event cannot prove the server-side run succeeded.
    fun unknown() {
        running = false
        result = null
        error = tr("서버와의 연결이 끊어졌습니다. 작업 결과를 확인하세요.")
    }

    fun reset() {
        running = false
        result = null
        error = ""
    }
}

/** Server + user identity used to keep background rule completions scoped to one signed-in owner. */
internal fun ruleRunOwnerKey(origin: String, userId: String): String? =
    if (origin.isBlank() || userId.isBlank() || origin.contains('\n') || userId.contains('\n')) null
    else "$origin\n$userId"

internal fun ruleRunOwner(mail: Mailbox): String? =
    (mail.api as? HttpMailApi)?.let { ruleRunOwnerKey(it.origin, mail.user.str("id")) }

internal fun ruleRunOwnerFromPrefs(raw: String?, origin: String): String? {
    if (raw == null) return null
    val parts = raw.split('\n')
    if (parts.size != 2 || parts[0] != origin) return null
    return ruleRunOwnerKey(parts[0], parts[1])
}

private fun ruleRunCount(event: JSONObject, key: String): Int? {
    val value = event.opt(key) as? Number ?: return null
    val number = value.toLong()
    return if (number in 0..Int.MAX_VALUE) number.toInt() else null
}

private fun cleanRuleRunEvent(event: JSONObject): JSONObject {
    val out = JSONObject()
    out.put("type", "rules_run_complete")
    val ok = event.opt("ok")
    if (ok is Boolean) out.put("ok", ok)
    ruleRunCount(event, "processed")?.let { out.put("processed", it) }
    ruleRunCount(event, "matched")?.let { out.put("matched", it) }
    return out
}

/**
 * Session-scoped rule run state. Trackers are keyed by Mailbox identity so state never leaks
 * between accounts/sessions; Mailbox.complete(data) keeps working through the bound tracker.
 * Background completions are additionally keyed by exact server origin + user id and consumed
 * once, so a notification service event can never complete another user's run.
 */
internal object RuleRun {
    private val scopes = java.util.WeakHashMap<Any, RuleRunTracker>()
    private val ownerKeys = java.util.WeakHashMap<Any, String>()
    private val pending = mutableMapOf<String, JSONObject>()
    private var active: RuleRunTracker? = null

    @Synchronized
    fun tracker(owner: Any): RuleRunTracker = scopes.getOrPut(owner) { RuleRunTracker() }

    @Synchronized
    fun bind(owner: Any) {
        val target = tracker(owner)
        active = target
        if (owner is Mailbox) {
            val key = ruleRunOwner(owner)
            if (key != null) {
                ownerKeys[owner] = key
                pending[key]?.let { target.complete(it) }
            } else ownerKeys.remove(owner)
        }
    }

    @Synchronized
    fun start(owner: Mailbox) {
        ruleRunOwner(owner)?.let { pending.remove(it) }
        tracker(owner).started()
    }

    @Synchronized
    fun complete(event: JSONObject, owner: Any? = null) {
        val target = if (owner != null) tracker(owner) else active ?: return
        target.complete(cleanRuleRunEvent(event))
        if (owner is Mailbox) ruleRunOwner(owner)?.let { pending.remove(it) }
    }

    /** Called by NotificationService for an authenticated rules_run_complete event. */
    @Synchronized
    fun backgroundComplete(owner: String?, event: JSONObject) {
        if (owner == null || ruleRunOwnerFromPrefs(owner, owner.substringBefore('\n')) == null) return
        val clean = cleanRuleRunEvent(event)
        var found = false
        var wasRunning = false
        for ((key, tracker) in scopes) {
            if (ownerKeys[key] == owner) {
                found = true
                if (tracker.running) wasRunning = true
                tracker.complete(clean)
            }
        }
        // Store only when it completed a live run, or when no Mailbox is currently bound.
        // This avoids replaying the same event after the foreground Mailbox already handled it.
        if (!found || wasRunning) pending[owner] = clean
    }

    /** Deliver a background completion once to the matching Mailbox, or null when none is pending. */
    @Synchronized
    fun takePending(owner: Mailbox): JSONObject? {
        val key = ruleRunOwner(owner) ?: return null
        val event = pending.remove(key) ?: return null
        tracker(owner).complete(event)
        return event
    }

    /** Unblock a run only when its outcome is unknown; never fabricate a successful result. */
    @Synchronized
    fun unknownIfRunning(owner: Mailbox): Boolean {
        val tracker = scopes[owner] ?: return false
        if (!tracker.running) return false
        tracker.unknown()
        return true
    }

    @Synchronized
    fun reset(owner: Any? = null) {
        if (owner == null) {
            scopes.values.forEach { it.reset() }
            scopes.clear()
            ownerKeys.clear()
            pending.clear()
            active = null
        } else {
            val removed = scopes.remove(owner)
            removed?.reset()
            if (owner is Mailbox) ruleRunOwner(owner)?.let { key -> pending.remove(key) }
            ownerKeys.remove(owner)
            if (active === removed) active = null
        }
    }
}

internal fun ruleRunFailure(error: Throwable): String =
    if (error is ApiError && (error.status == 409 || error.details.str("error") == "Rules are already running"))
        tr("규칙이 이미 실행 중입니다.")
    else error.userMessage()

internal fun ruleRunMessage(event: JSONObject): String {
    val processed = ruleRunCount(event, "processed")
    val matched = ruleRunCount(event, "matched")
    return when {
        event.opt("ok") == true && processed != null && matched != null ->
            tr("완료 — {1}/{2} 메시지가 일치함", matched, processed)
        event.opt("ok") == false -> tr("규칙을 실행하지 못했습니다.")
        else -> tr("서버와의 연결이 끊어졌습니다. 작업 결과를 확인하세요.")
    }
}

@Composable
internal fun rememberRuleWork(mail: Mailbox): RuleWork {
    val scope = rememberCoroutineScope()
    return remember(mail) { RuleWork(scope, mail) }
}

@Composable
internal fun RulePanel(
    title: String, work: RuleWork, back: () -> Unit,
    dirty: Boolean = false,
    scrollState: ScrollState = rememberScrollState(),
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold(
        topBar = { DirectoryBar(title, { work.leave(dirty, back) }, actions) }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (work.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (work.error.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(work.error, Modifier.weight(1f).padding(16.dp), maxLines = 5,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        IconButton({ work.error = "" }) { Icon(Icons.Outlined.Close, tr("오류 닫기")) }
                    }
                }
            }
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f)
                    .verticalScroll(scrollState).padding(start = 16.dp, end = 16.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    }

    work.confirmation?.let { prompt ->
        val dismiss = { work.confirmation = null }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(prompt.title) },
            text = { Text(prompt.text, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ dismiss(); work.run(prompt.submit) }) { Text(prompt.label) } },
            dismissButton = { TextButton(dismiss) { Text(tr("취소")) } }
        )
    }
}

@Composable
internal fun RuleNote(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun Mailbox.ruleAccounts(all: Boolean = true) = buildMap {
    if (all) put("", tr("모든 계정"))
    for (account in accounts) put(account.id, account.str("email_address").ifBlank { account.str("name") })
}
