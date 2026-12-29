package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray?.strings(): List<String> = if (this == null) emptyList()
    else (0 until length()).mapNotNull { opt(it) as? String }

internal fun readerAllowed(prefs: JSONObject, sender: String): Boolean {
    if (!prefs.optBoolean("blockRemoteImages", true)) return true
    val list = prefs.optJSONObject("imageWhitelist") ?: return false
    val email = sender.lowercase()
    if (email.isBlank()) return false
    if (list.optJSONArray("addresses").strings().any { it.equals(email, true) }) return true
    val domain = email.substringAfterLast('@', "")
    return domain.isNotBlank() && list.optJSONArray("domains").strings().any {
        val item = it.lowercase()
        item.isNotEmpty() && (domain == item || domain.endsWith(".$item"))
    }
}

internal data class RemoteImagePolicy(
    val blocked: Boolean,
    val addresses: Set<String>,
    val domains: Set<String>
)

internal data class RemoteImagePolicyDelta(val tightened: Boolean, val loosened: Boolean) {
    val changed: Boolean get() = tightened || loosened
}

internal fun remoteImagePolicy(prefs: JSONObject): RemoteImagePolicy {
    val whitelist = prefs.optJSONObject("imageWhitelist")
    fun normalized(kind: String): Set<String> = whitelist?.optJSONArray(kind).strings()
        .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    return RemoteImagePolicy(
        blocked = prefs.optBoolean("blockRemoteImages", true),
        addresses = normalized("addresses"),
        domains = normalized("domains")
    )
}

internal fun remoteImagePolicyDelta(before: RemoteImagePolicy, after: RemoteImagePolicy): RemoteImagePolicyDelta {
    val tightened = (!before.blocked && after.blocked) ||
        before.addresses.any { it !in after.addresses } ||
        before.domains.any { it !in after.domains }
    val loosened = (before.blocked && !after.blocked) ||
        after.addresses.any { it !in before.addresses } ||
        after.domains.any { it !in before.domains }
    return RemoteImagePolicyDelta(tightened, loosened)
}

internal fun remoteImageResponseBlocked(body: JSONObject): Boolean =
    body.optBoolean("remoteImagesBlocked") || body.optBoolean("hasBlockedRemoteImages")

internal fun remoteImageResponseUnblocked(body: JSONObject): Boolean =
    body.optBoolean("remoteImagesProxied") && !body.optBoolean("remoteImagesBlocked")

internal fun remoteImageBodyStale(body: JSONObject, prefs: JSONObject, sender: String, oneTime: Boolean): Boolean {
    val blocked = remoteImageResponseBlocked(body)
    val unblocked = remoteImageResponseUnblocked(body)
    if (!blocked && !unblocked) return false
    val allowed = readerAllowed(prefs, sender)
    return if (blocked) allowed || oneTime else !allowed && !oneTime
}

internal fun remoteImageProxyAllowed(prefs: JSONObject, sender: String, oneTime: Boolean): Boolean =
    readerAllowed(prefs, sender) || oneTime

@Composable
internal fun MessageImageControls(
    api: MailApi, mail: Mailbox?, message: JSONObject, body: JSONObject, loaded: (JSONObject) -> Unit
) {
    val address = message.str("from_email").lowercase()
    val domain = address.substringAfterLast('@', "")
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val trackers = body.optInt("trackersBlocked")
    if (trackers > 0) Text(tr("추적 이미지 {1}개가 차단되었습니다.", trackers), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (api.demo || !body.optBoolean("hasBlockedRemoteImages")) return
    LaunchedEffect(mail?.showImageConfirm) {
        if (mail != null && mail.showImageConfirm == message.id) {
            confirm = true
            mail.showImageConfirm = ""
        }
    }
    fun show(type: String = "", value: String = "") {
        confirm = false
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val box = mail
                val response = if (box == null) {
                    if (type.isNotBlank()) {
                        api.request("POST", "/auth/preferences/whitelist-add", json("type" to type, "value" to value))
                    }
                    api.request("GET", "/mail/messages/${encode(message.id)}/body?remoteImages=1") as JSONObject
                } else if (type.isNotBlank()) {
                    box.addRemoteImageWhitelist(type, value)
                    box.show(tr("이미지 허용 목록에 추가했습니다."))
                    box.loadReaderBodyForPolicy(message)
                } else {
                    box.loadRemoteImagesOnce(message)
                }
                check(remoteImageResponseUnblocked(response)) {
                    tr("서버에서 안전하게 이미지를 표시할 수 없습니다.")
                }
                loaded(response)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("외부 이미지 차단됨"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ confirm = true }, enabled = !busy) { Text(tr("이미지 표시")) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr("외부 이미지를 표시할까요?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("MailFlow 서버를 통해 이미지를 불러옵니다. 발신자가 열람 사실을 알 수 있습니다."))
                FilledTonalButton({ show() }, Modifier.fillMaxWidth()) { Text(tr("이 메일에만 표시")) }
                if (address.matches(directoryAddress)) {
                    OutlinedButton({ show("address", address) }, Modifier.fillMaxWidth()) { Text(tr("{1} 항상 허용", address)) }
                    if (domain.isNotBlank()) {
                        OutlinedButton({ show("domain", domain) }, Modifier.fillMaxWidth()) { Text(tr("{1} 및 하위 도메인 항상 허용", domain)) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ confirm = false }) { Text(tr("취소")) } })
}

@Composable
fun MessageContentPrivacy(mail: Mailbox, showAllowlist: Boolean = true) {
    val blocked = mail.prefs.optBoolean("blockRemoteImages", true)
    val whitelist = mail.prefs.optJSONObject("imageWhitelist")
    var allow by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }
    DirectorySwitch(tr("외부 이미지 차단"), blocked, !mail.updatingPrefs) {
        if (!it) allow = true else mail.savePrefs(json("blockRemoteImages" to true))
    }
    if (allow) AlertDialog(
        onDismissRequest = { allow = false },
        title = { Text(tr("모든 발신자의 이미지를 표시할까요?")) },
        text = { Text(tr("MailFlow 서버를 통해 이미지를 불러옵니다. 발신자가 열람 사실을 알 수 있습니다.")) },
        confirmButton = { TextButton({ allow = false; mail.savePrefs(json("blockRemoteImages" to false)) }) { Text(tr("허용")) } },
        dismissButton = { TextButton({ allow = false }) { Text(tr("취소")) } }
    )
    if (showAllowlist && !mail.api.demo) {
        val count = listOf("addresses", "domains").sumOf { whitelist?.optJSONArray(it)?.length() ?: 0 }
        DirectoryAction(tr("이미지 허용 목록"), Icons.Outlined.Image, !mail.updatingPrefs, tr("주소 및 도메인 {1}개", count)) { edit = true }
    }
    if (edit) ImageAllowlist(mail) { edit = false }
}

@Composable
private fun ImageAllowlist(mail: Mailbox, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var value by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun update(refresh: Boolean = true, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                block()
                if (refresh) mail.refreshPrefsFromServer()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(tr("이미지 허용 목록")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr("허용한 주소와 도메인(하위 도메인 포함)의 이미지를 항상 표시합니다."))
                DirectoryField(tr("이메일 주소 또는 도메인"), value, !busy, keyboard = KeyboardType.Email) { value = it }
                FilledTonalButton({
                    update(refresh = false) {
                        val type = if ('@' in value) "address" else "domain"
                        mail.addRemoteImageWhitelist(type, value.trim())
                        value = ""
                    }
                }, enabled = !busy && value.isNotBlank()) { Text(tr("항상 허용")) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                val list = mail.prefs.optJSONObject("imageWhitelist")
                listOf("addresses", "domains").forEach { kind ->
                    list?.optJSONArray(kind).strings().forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item, Modifier.weight(1f))
                            BarIcon(Icons.Outlined.Delete, tr("{1} 삭제", item), !busy) { remove = kind to item }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close, enabled = !busy) { Text(tr("닫기")) } })
    remove?.let { (kind, item) ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text(tr("허용 목록에서 삭제할까요?")) },
            text = { Text(item) },
            confirmButton = {
                TextButton({
                    remove = null
                    update(refresh = false) {
                        val prefs = mail.api.request("GET", "/auth/preferences") as JSONObject
                        val next = prefs.optJSONObject("imageWhitelist") ?: return@update
                        next.put(kind, JSONArray(next.optJSONArray(kind).strings().filterNot { it == item }))
                        mail.api.request("PATCH", "/auth/preferences", json("imageWhitelist" to next))
                        mail.applyRemoteImageWhitelist(next)
                    }
                }) { Text(tr("삭제")) }
            }, dismissButton = { TextButton({ remove = null }) { Text(tr("취소")) } })
    }
}
