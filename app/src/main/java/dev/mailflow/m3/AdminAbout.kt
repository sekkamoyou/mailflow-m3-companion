package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal const val MAILFLOW_WEBSITE_URL = "https://mailflow.sh"
internal const val MAILFLOW_PRICING_URL = "https://mailflow.sh/#pricing"
internal const val MAILFLOW_KOFI_URL = "https://ko-fi.com/mailflow"
internal const val MAILFLOW_SPONSORS_URL = "https://github.com/sponsors/maathimself"
internal const val COMPANION_SOURCE_URL = "https://github.com/sekkamoyou/mailflow-m3-companion"
internal const val MAILFLOW_FRONTEND_SOURCE_URL =
    "https://github.com/sekkamoyou/mailflow-m3/tree/mailflow-m3/frontend-material"
internal const val MAILFLOW_BACKEND_SOURCE_URL =
    "https://github.com/sekkamoyou/mailflow-m3/tree/mailflow-m3/backend"
internal const val MAILFLOW_LICENSE_FALLBACK_URL =
    "$COMPANION_SOURCE_URL/blob/main/LICENSE"

internal fun mailflowLicenseUrl(origin: String): String =
    if (origin.isBlank()) MAILFLOW_LICENSE_FALLBACK_URL else "${origin.trimEnd('/')}/licenses/AGPL-3.0.txt"

internal fun shortBuildId(sha: String?): String =
    if (sha != null && Regex("^[a-f0-9]{7,64}$", RegexOption.IGNORE_CASE).matches(sha)) sha.take(7) else "—"

internal fun backendVersionLabel(version: String?): String =
    if (version != null && Regex("^\\d").containsMatchIn(version)) "v${version.replace(Regex("-m3$"), "")}-m3" else "—"

@Composable
private fun InfoLinkRow(label: String, value: String, url: String, onError: (String) -> Unit) {
    val uri = LocalUriHandler.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = url.isNotBlank()) {
            runCatching { uri.openUri(url) }.onFailure { onError(tr("링크를 열 수 없습니다.")) }
        }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

// Shared by the admin About screen and the Settings hook (AD-130): every signed-in user can
// reach the project website, AGPL text, source repos, sponsorship and business-license pages.
@Composable
internal fun AppInfoLinks(origin: String = "") {
    var error by remember { mutableStateOf("") }
    val fail: (String) -> Unit = { error = it }
    Column(Modifier.fillMaxWidth()) {
        InfoLinkRow(tr("웹사이트"), "mailflow.sh", MAILFLOW_WEBSITE_URL, fail)
        InfoLinkRow(tr("라이선스"), "AGPL-3.0", mailflowLicenseUrl(origin), fail)
        InfoLinkRow(tr("Android 앱 소스"), "MailFlow M3 Companion", COMPANION_SOURCE_URL, fail)
        InfoLinkRow(tr("프런트엔드 소스"), "MailFlow M3", MAILFLOW_FRONTEND_SOURCE_URL, fail)
        InfoLinkRow(tr("백엔드 소스"), "MailFlow backend", MAILFLOW_BACKEND_SOURCE_URL, fail)
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        InfoLinkRow(tr("Ko-fi"), "ko-fi.com/mailflow", MAILFLOW_KOFI_URL, fail)
        InfoLinkRow(tr("GitHub Sponsors"), "github.com/sponsors/maathimself", MAILFLOW_SPONSORS_URL, fail)
        InfoLinkRow(tr("비즈니스 라이선스"), "mailflow.sh/#pricing", MAILFLOW_PRICING_URL, fail)
        if (error.isNotEmpty()) AdminNote(error, danger = true)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun serverConnectionStatus(demo: Boolean, loading: Boolean, failed: Boolean): String = when {
    demo -> tr("체험 모드 · 서버에 연결하지 않음")
    loading -> tr("서버 연결 확인 중…")
    failed -> tr("서버에 연결하지 못했습니다")
    else -> tr("서버에 연결됨")
}

@Composable
internal fun AppVersionInfo(mail: Mailbox) {
    val demo = mail.api.demo
    var info by remember(mail.api) { mutableStateOf<JSONObject?>(null) }
    var error by remember(mail.api) { mutableStateOf("") }
    var loading by remember(mail.api) { mutableStateOf(!demo) }
    var integration by remember(mail.api) { mutableStateOf<AndroidAuthSupport?>(null) }
    var revision by remember(mail.api) { mutableIntStateOf(0) }
    LaunchedEffect(mail.api, revision) {
        if (demo) {
            info = null
            error = ""
            loading = false
            return@LaunchedEffect
        }
        // /version is public and non-sensitive; never call admin-only endpoints from app info.
        loading = true
        error = ""
        try {
            info = mail.api.request("GET", "/version") as? JSONObject ?: JSONObject()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            info = null
            error = e.userMessage()
        } finally { loading = false }
    }
    // Optional probe: a failure reports unknown and must not change the /version result.
    LaunchedEffect(mail.api, revision) {
        integration = null
        val remote = mail.api as? HttpMailApi ?: return@LaunchedEffect
        integration = try { remote.androidAuthSupport(remote.origin) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    InfoRow(tr("연결 상태"), serverConnectionStatus(demo, loading, error.isNotBlank()))
    if (!demo) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
        if (error.isNotBlank()) {
            AdminNote(error, danger = true)
            TextButton({ revision++ }, enabled = !loading) { Text(tr("다시 확인")) }
        }
    }
    if (!demo) InfoRow(tr("Android 브라우저 로그인"), androidIntegrationStatus(integration))
    InfoRow(tr("클라이언트 버전"), BuildConfig.VERSION_NAME)
    InfoRow(tr("클라이언트 빌드"), shortBuildId(BuildConfig.BUILD_SHA))
    val status = info
    InfoRow(tr("서버 버전"), when {
        loading -> "…"
        demo -> "—"
        status == null -> "—"
        else -> backendVersionLabel(status.str("version"))
    })
    InfoRow(tr("서버 빌드"), when {
        loading -> "…"
        demo -> "—"
        status == null -> "—"
        else -> shortBuildId(status.str("sha"))
    })
}

@Composable
internal fun AdminAbout(mail: Mailbox, back: () -> Unit, openDiagnostics: () -> Unit) {
    val actions = rememberAdminActions()
    val origin = (mail.api as? HttpMailApi)?.origin.orEmpty()
    AdminFrame(tr("앱 정보"), back, actions) {
        Text("MailFlow M3", style = MaterialTheme.typography.headlineSmall)
        AdminNote(tr("오픈 소스 자체 호스팅 이메일 클라이언트"))
        AdminHeading(tr("버전 정보"))
        AppVersionInfo(mail)
        AdminHeading(tr("링크 및 후원"))
        AppInfoLinks(origin)
        AdminHeading(tr("진단"))
        AdminNote(tr("이메일 주소, 이름, 메시지 내용, 비밀 정보가 없는 공유 가능한 진단 보고서를 만듭니다."))
        OutlinedButton({ openDiagnostics() }, enabled = !actions.busy) { Text(tr("진단 보고서 생성")) }
    }
}
