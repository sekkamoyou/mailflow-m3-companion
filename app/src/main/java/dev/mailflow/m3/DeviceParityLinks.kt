package dev.mailflow.m3

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

internal sealed interface DeviceIncomingLink {
    data class Mail(val url: String, val ref: String) : DeviceIncomingLink
    data class Scheduled(val url: String, val id: String) : DeviceIncomingLink
}

internal object DeviceLinkQueue {
    var pending by mutableStateOf<String?>(null)

    fun clear() {
        pending = null
    }

    fun offer(intent: Intent): Boolean {
        val link = deviceLinkFromIntent(intent) ?: return false
        pending = link
        return true
    }
}

internal fun parseCustomOpenUri(raw: String): String? {
    val input = raw.trim()
    if (input.length !in 1..4096 || input.any { it.isISOControl() || it.isWhitespace() }) return null
    val uri = runCatching { URI(input) }.getOrNull() ?: return null
    if (uri.scheme?.equals("dev.mailflow.m3", ignoreCase = true) != true || uri.userInfo != null || uri.port != -1) return null
    val path = uri.path.orEmpty()
    val allowedPath = (uri.host == null && path == "/open") ||
        (uri.host?.equals("open", ignoreCase = true) == true && path.isEmpty())
    if (!allowedPath || uri.fragment != null) return null
    val query = uri.rawQuery ?: return null
    val pairs = query.split('&')
    if (pairs.size != 1) return null
    val key = pairs[0].substringBefore('=', "")
    if (key != "url" || '=' !in pairs[0]) return null
    val value = runCatching { URLDecoder.decode(pairs[0].substringAfter('='), "UTF-8") }.getOrNull() ?: return null
    val target = value.trim()
    if (target.length !in 1..4096 || target.any(Char::isISOControl) || target.any(Char::isWhitespace)) return null
    if (!target.startsWith("https://", ignoreCase = true)) return null
    val inner = target.toHttpUrlOrNull() ?: return null
    if (!inner.isHttps || inner.username.isNotEmpty() || inner.password.isNotEmpty() || inner.fragment != null) return null
    return target
}

internal fun deviceLinkFromIntent(intent: Intent): String? {
    if (intent.action != Intent.ACTION_VIEW) return null
    val data = intent.data ?: return null
    val raw = data.toString()
    if (raw.length > 4096 || raw.any(Char::isISOControl)) return null
    return when {
        data.scheme?.equals("dev.mailflow.m3", ignoreCase = true) == true -> parseCustomOpenUri(raw)
        data.scheme?.equals("https", ignoreCase = true) == true && data.userInfo == null -> raw
        else -> null
    }
}

internal fun incomingLinkUrl(input: String): String? {
    val value = input.trim()
    if (value.isEmpty() || value.length > 4096 || value.any(Char::isISOControl)) return null
    if (value.startsWith("dev.mailflow.m3:", ignoreCase = true)) return parseCustomOpenUri(value)
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return value
}

internal fun incomingMailUrl(input: String): String? = incomingLinkUrl(input)

private fun strictHttpsUrl(origin: String, candidate: String): okhttp3.HttpUrl? {
    if ('\\' in candidate || '#' in candidate || candidate.any(Char::isISOControl)) return null
    val url = candidate.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.encodedPath != "/" || url.fragment != null) return null
    if (url.newBuilder().query(null).fragment(null).build().toString() != "$origin/") return null
    return url
}

private fun mailReference(origin: String, candidate: String): String? {
    val url = strictHttpsUrl(origin, candidate) ?: return null
    if (url.querySize != 1 || url.queryParameterName(0) != "m") return null
    return url.queryParameterValue(0)?.takeIf { it.isNotBlank() && it.length <= 998 }
}

private fun scheduledReference(origin: String, candidate: String): String? {
    val url = strictHttpsUrl(origin, candidate) ?: return null
    if (url.querySize != 1 || url.queryParameterName(0) != "scheduled") return null
    return url.queryParameterValue(0)?.takeIf(::isScheduledId)
}

internal fun validateIncomingLink(origin: String, input: String): DeviceIncomingLink? {
    val candidate = incomingLinkUrl(input) ?: return null
    mailReference(origin, candidate)?.let { return DeviceIncomingLink.Mail(candidate, it) }
    scheduledReference(origin, candidate)?.let { return DeviceIncomingLink.Scheduled(candidate, it) }
    return null
}

internal fun validateIncomingMailLink(origin: String, input: String): String? =
    (validateIncomingLink(origin, input) as? DeviceIncomingLink.Mail)?.url

internal fun validateIncomingScheduledLink(origin: String, input: String): String? =
    (validateIncomingLink(origin, input) as? DeviceIncomingLink.Scheduled)?.id

@Composable
internal fun DeviceLinkEffect(mail: Mailbox, sharePending: Boolean) {
    var notifiedFor by remember { mutableStateOf<String?>(null) }
    val pending = DeviceLinkQueue.pending
    LaunchedEffect(pending, mail.loading, mail.composing, mail.accounts, sharePending) {
        val raw = pending
        if (raw == null) {
            notifiedFor = null
            return@LaunchedEffect
        }
        // Keep queued share/compose work and the lock screen in front of a link.
        if (mail.loading || sharePending) return@LaunchedEffect
        if (mail.composing != null) {
            if (notifiedFor != raw) {
                notifiedFor = raw
                mail.show(tr("현재 메일 작성을 마친 뒤 링크를 엽니다."))
            }
            return@LaunchedEffect
        }
        notifiedFor = null
        val api = mail.api as? HttpMailApi
        if (api == null) {
            DeviceLinkQueue.pending = null
            mail.show(tr("체험 모드에서는 메일 링크를 열 수 없습니다."))
            return@LaunchedEffect
        }
        val link = validateIncomingLink(api.origin, raw)
        if (link == null) {
            DeviceLinkQueue.pending = null
            mail.show(tr("현재 로그인한 서버의 메일 또는 예약 메일 링크만 열 수 있습니다."))
            return@LaunchedEffect
        }
        when (link) {
            is DeviceIncomingLink.Scheduled -> {
                openScheduledMessage(mail, link.id)
                DeviceLinkQueue.pending = null
            }
            is DeviceIncomingLink.Mail -> {
                if (mail.accounts.isEmpty()) {
                    DeviceLinkQueue.pending = null
                    mail.show(tr("메일 링크를 열려면 이메일 계정을 먼저 연결하세요."))
                    return@LaunchedEffect
                }
                val row = try {
                    api.request("GET", "/mail/resolve-message?ref=${encode(link.ref)}") as JSONObject
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DeviceLinkQueue.pending = null
                    mail.show(e.userMessage())
                    return@LaunchedEffect
                }
                val account = row.str("account_id")
                if (account.isNotEmpty() && mail.accounts.none { it.id == account }) {
                    DeviceLinkQueue.pending = null
                    mail.show(tr("이 계정의 메일을 열 수 없습니다."))
                    return@LaunchedEffect
                }
                mail.navigate(MailQuery(account = account, folder = row.str("folder").ifBlank { "INBOX" }))
                mail.open(row)
                DeviceLinkQueue.pending = null
            }
        }
    }
}

private fun clipboardText(context: Context): String? {
    return try {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
    } catch (_: SecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

@Composable
internal fun DeviceLinkOpenSection(mail: Mailbox, onOpened: () -> Unit) {
    val context = LocalContext.current
    var link by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val api = mail.api as? HttpMailApi
    fun openLink() {
        val input = link.trim()
        val candidate = incomingLinkUrl(input)
        val validated = api?.let { validateIncomingLink(it.origin, input) }
        val problem = when {
            api == null -> tr("체험 모드에서는 메일 링크를 열 수 없습니다.")
            input.isEmpty() -> tr("메일 링크를 붙여넣으세요.")
            candidate == null || validated == null ->
                tr("현재 로그인한 서버의 메일 또는 예약 메일 링크만 열 수 있습니다.")
            else -> null
        }
        if (problem != null) error = problem
        else {
            DeviceLinkQueue.pending = candidate
            link = ""
            error = ""
            onOpened()
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(tr("메일 링크 열기"), style = MaterialTheme.typography.titleMedium)
        Text(
            tr("현재 로그인한 서버의 메일 링크나 예약 메일 링크만 열 수 있습니다. Android App Links를 확인할 수 없는 서버에서도 여기에 붙여넣어 열 수 있습니다."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        api?.let {
            Text(tr("현재 서버: {1}", it.origin), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Keep the input enabled during background refreshes; settings must stay usable.
        OutlinedTextField(
            value = link,
            onValueChange = { link = it.take(4096); error = "" },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(tr("메일 링크 붙여넣기")) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (link.isNotBlank()) openLink() })
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    val pasted = clipboardText(context)
                    if (pasted == null) error = tr("클립보드에서 붙여넣을 내용을 찾지 못했습니다.")
                    else {
                        link = pasted.take(4096)
                        error = ""
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(tr("붙여넣기")) }
            Button(
                onClick = ::openLink,
                enabled = link.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(tr("열기")) }
        }
        if (error.isNotEmpty()) {
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}
