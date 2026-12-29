package dev.mailflow.m3

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private fun randomUrlToken() = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

internal class BrowserLogin(origin: String, provider: String? = null) {
    val origin: String = requireCompanionOrigin(origin)
    val verifier = randomUrlToken()
    private val state = randomUrlToken()
    private val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
    )
    val url = "$origin/#android-signin?challenge=$challenge&state=$state" +
        if (provider == null) "" else {
            require(providerSlug.matches(provider)) { tr("지원하지 않는 통합 로그인 제공자입니다.") }
            "&provider=$provider"
        }

    fun codeFromCallback(value: Uri): String? {
        if (value.scheme != "dev.mailflow.m3" || value.encodedPath != "/signin" || value.authority != null || value.query != null) return null
        val args = ("https://localhost/?" + (value.encodedFragment ?: return null)).toUri()
        if (args.getQueryParameters("state").singleOrNull() != state) return null
        return args.getQueryParameters("code").singleOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }
    }
}

internal fun openMailBrowser(context: Context, url: String) {
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url.toUri())
}

@Composable
fun WebAccessButton(api: MailApi, label: String, securityOwner: String? = null) {
    val origin = (api as? HttpMailApi)?.origin ?: return
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    TextButton({
        val target = securityOwner?.let { "$origin/#android-security?owner=${encode(it)}" } ?: origin
        unavailable = runCatching { openMailBrowser(context, target) }.isFailure
    }) {
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null)
        Text("  $label")
    }
    if (unavailable) Text(tr("웹 브라우저를 열 수 없습니다."), color = MaterialTheme.colorScheme.error)
}

// Split the encoded fields first. Android's query-parameter helper translates plus
// signs to spaces, which would corrupt a tagged mailbox like user+work@example.org.
private fun mailtoFields(data: Uri): Map<String, List<String>> {
    val payload = data.encodedSchemeSpecificPart.orEmpty()
    val fields = mutableMapOf<String, MutableList<String>>()
    fun add(name: String, value: String) {
        if (name in setOf("to", "cc", "bcc", "subject", "body")) {
            fields.getOrPut(name) { mutableListOf() }.add(Uri.decode(value))
        }
    }
    val path = payload.substringBefore('?')
    if (path.isNotBlank()) add("to", path)
    payload.substringAfter('?', "").split('&').forEach { field ->
        if ('=' in field) add(Uri.decode(field.substringBefore('=')).lowercase(), field.substringAfter('='))
    }
    require(fields["subject"].orEmpty().size <= 1 && fields["body"].orEmpty().size <= 1) {
        tr("메일 제목과 본문은 한 번씩만 지정할 수 있습니다.")
    }
    return fields
}

internal fun sharedAddresses(values: List<String>): List<String> {
    require(values.size <= 100 && values.sumOf { it.length.toLong() } <= 32_768 && values.all { it.none(Char::isISOControl) }) {
        tr("공유한 수신자 목록을 확인하세요.")
    }
    val addresses = values.flatMap { it.split(',', ';') }.map { it.trim() }.filter { it.isNotEmpty() }
    require(addresses.size <= 100 && addresses.all { it.length <= 254 && it.matches(directoryAddress) }) {
        tr("공유한 이메일 주소를 확인하세요.")
    }
    return addresses.distinctBy { it.lowercase() }
}

// External apps can supply only a new, reviewable draft. Ignore arbitrary headers.
internal suspend fun sharedMail(context: Context, intent: Intent): ComposeSeed? = withContext(Dispatchers.IO) {
    val incoming = intent.action
    val fields = when (incoming) {
        Intent.ACTION_SENDTO -> mailtoFields(intent.data?.takeIf { it.scheme == "mailto" } ?: return@withContext null)
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> emptyMap()
        else -> return@withContext null
    }
    fun recipients(key: String, extra: String) =
        sharedAddresses(fields[key] ?: intent.getStringArrayExtra(extra)?.toList().orEmpty())
    val to = recipients("to", Intent.EXTRA_EMAIL)
    val cc = recipients("cc", Intent.EXTRA_CC)
    val bcc = recipients("bcc", Intent.EXTRA_BCC)
    require(to.size + cc.size + bcc.size <= 100) { tr("수신자는 최대 100명까지 공유할 수 있습니다.") }
    val subject = fields["subject"]?.singleOrNull() ?: intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
    require(subject.length <= 998 && subject.none(Char::isISOControl)) { tr("공유한 메일 제목을 확인하세요.") }
    val text = fields["body"]?.singleOrNull() ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
    val streams = when (incoming) {
        Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        else -> emptyList()
    }
    require(streams.size <= 100 && text.length <= 2_000_000) { tr("공유된 항목이 너무 큽니다.") }
    val files = streams.distinct().map { uri ->
        require(uri.scheme == "content" && uri.authority?.startsWith(context.packageName) == false) {
            tr("공유할 수 없는 파일입니다.")
        }
        context.contentResolver.mailFile(uri)
    }
    ComposeSeed(to = to.joinToString(", "), cc = cc.joinToString(", "), bcc = bcc.joinToString(", "),
        externallyShared = true, subject = subject, text = text, files = files)
}
