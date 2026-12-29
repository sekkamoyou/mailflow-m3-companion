package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.net.URI

internal const val ADMIN_KEEP_SECRET = "••••••••"

internal val OIDC_MATCH_CLAIM_SUGGESTIONS = listOf("email", "preferred_username", "upn")

internal data class AdminOidcTemplate(
    val id: String, val name: String, val slug: String, val issuerUrl: String,
    val scopes: String, val description: String, val note: String
)

internal val adminOidcTemplates get() = listOf(
    AdminOidcTemplate("pocketid", "PocketID", "pocketid", "https://your-pocketid-domain.com",
        "openid email profile", "가벼운 자체 호스팅 OIDC",
        "발급자 URL을 PocketID 인스턴스의 루트 URL로 설정합니다. 클라이언트 ID와 비밀값은 관리 → 클라이언트에서 만듭니다."),
    AdminOidcTemplate("authentik", "Authentik", "authentik", "https://auth.example.com/application/o/your-app-slug/",
        "openid email profile", "자체 호스팅 ID 제공자",
        "\"your-app-slug\"를 Authentik OAuth2/OIDC 제공자 애플리케이션의 슬러그로 바꾸세요. 끝의 슬래시를 포함합니다."),
    AdminOidcTemplate("authelia", "Authelia", "authelia", "https://auth.example.com",
        "openid email profile groups", "자체 호스팅 인증 포털",
        "발급자 URL을 Authelia 인스턴스의 루트 URL로 설정합니다. Authelia identity_providers.oidc.clients 설정에서 클라이언트를 정의하세요."),
    AdminOidcTemplate("keycloak", "Keycloak", "keycloak", "https://keycloak.example.com/realms/your-realm",
        "openid email profile", "엔터프라이즈 ID 관리",
        "\"your-realm\"을 Keycloak 영역 이름으로 바꾸세요. 클라이언트 → 클라이언트 만들기(유형: OpenID Connect)에서 클라이언트를 만드세요."),
    AdminOidcTemplate("zitadel", "ZITADEL", "zitadel", "https://your-instance.zitadel.cloud",
        "openid email profile", "클라우드 네이티브 ID 플랫폼",
        "ZITADEL 인스턴스 URL을 사용합니다. 프로젝트에서 웹 애플리케이션을 만들고 리디렉션 URI를 설정하세요. 발급자는 인스턴스 개요 페이지에 표시됩니다."),
    AdminOidcTemplate("kanidm", "Kanidm", "kanidm", "https://idm.example.com/oauth2/openid/client-name",
        "openid email profile", "Rust 기반 최신 ID 관리자",
        "\"client-name\"을 OAuth2 RS256 클라이언트 이름으로 바꾸세요. 클라이언트 생성: kanidm system oauth2 create <name> <displayname> <origin>"),
    AdminOidcTemplate("dex", "Dex", "dex", "https://dex.example.com",
        "openid email profile offline_access", "연합 OpenID Connect 제공자",
        "발급자 URL을 Dex 인스턴스 루트 URL로 설정합니다(Dex config.yaml의 issuer와 일치해야 함)."),
    AdminOidcTemplate("casdoor", "Casdoor", "casdoor", "https://your-casdoor-domain.com",
        "openid email profile", "오픈 소스 IAM/SSO 플랫폼",
        "발급자 URL을 Casdoor 인스턴스 루트로 설정합니다. Casdoor에서 애플리케이션을 만들고 클라이언트 ID와 비밀값을 복사하세요."),
    AdminOidcTemplate("google", "Google", "google", "https://accounts.google.com",
        "openid email profile", "Google Workspace 또는 개인 계정",
        "Google Cloud Console의 API 및 서비스 → 사용자 인증 정보에서 OAuth 2.0 클라이언트 ID를 만듭니다. 승인된 리디렉션 URI를 아래 콜백 URL로 설정하세요."),
    AdminOidcTemplate("entra", "Microsoft Entra", "entra", "https://login.microsoftonline.com/your-tenant-id/v2.0",
        "openid email profile", "Azure AD / Microsoft 365",
        "\"your-tenant-id\"를 Azure 디렉터리(테넌트) ID로 바꾸세요. Entra ID에서 앱을 등록하고 콜백 URL을 웹 리디렉션 URI로 추가하세요."),
    AdminOidcTemplate("gitlab", "GitLab", "gitlab", "https://gitlab.com",
        "openid email profile", "GitLab.com 또는 자체 호스팅 GitLab",
        "자체 호스팅 GitLab이면 발급자 URL을 인스턴스 URL로 바꾸세요. 관리 영역 → 애플리케이션(또는 사용자/그룹 설정)에서 애플리케이션을 만드세요."),
    AdminOidcTemplate("custom", "Custom", "", "", "openid email profile", "모든 OIDC 호환 제공자", "")
)

internal fun oidcTemplateRow(template: AdminOidcTemplate): JSONObject =
    oidcFields(JSONObject()).apply {
        if (template.id != "custom") put("name", template.name)
        put("slug", template.slug)
        put("issuer_url", template.issuerUrl)
        put("scopes", template.scopes)
    }

internal fun adminOidcCallbackUri(base: String, slug: String): String =
    if (base.isBlank() || slug.isBlank()) "" else "${base.trimEnd('/')}/auth/oidc/$slug/callback"

internal fun appOrigin(value: String): String? {
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = uri.port.takeIf {
        it > 0 && !(scheme == "https" && it == 443) && !(scheme == "http" && it == 80)
    }?.let { ":$it" }.orEmpty()
    return "$scheme://$host$port"
}

// The backend builds every provider callback from APP_URL, not from the address the admin is
// currently using. Warn when those origins differ, including a malformed configured APP_URL
// (web originOf falls back to the raw text so the admin still sees the mismatch).
internal fun oidcAppUrlMismatch(redirectBase: String, origin: String): Boolean {
    val raw = redirectBase.trim()
    if (raw.isEmpty()) return false
    val here = appOrigin(origin) ?: return false
    val base = appOrigin(raw) ?: return raw != origin.trim()
    return base != here
}

internal fun serverUrl(value: String, allowHttp: Boolean = false): Boolean {
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    return !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.fragment == null &&
        (uri.scheme.equals("https", true) || allowHttp && uri.scheme.equals("http", true))
}

internal fun oidcFields(row: JSONObject) = json(
    "name" to row.str("name"), "slug" to row.str("slug"), "issuer_url" to row.str("issuer_url"),
    "client_id" to row.str("client_id"), "scopes" to row.str("scopes").ifBlank { "openid email profile" },
    "provisioning_mode" to row.str("provisioning_mode").ifBlank { "login_existing_only" },
    "allowed_domains" to row.str("allowed_domains"), "enabled" to row.optBoolean("enabled", true),
    "require_email_verified" to row.optBoolean("require_email_verified", true),
    "allow_insecure" to row.optBoolean("allow_insecure"), "admin_group_claim" to row.str("admin_group_claim"),
    "admin_group_value" to row.str("admin_group_value"), "rp_initiated_logout" to row.optBoolean("rp_initiated_logout"),
    "idp_enforces_mfa" to row.optBoolean("idp_enforces_mfa"),
    "login_match_claim" to row.str("login_match_claim").ifBlank { "email" }
)

// Send only changed fields on PATCH. In particular, repeating enabled=false revokes API tokens.
internal fun oidcPayload(row: JSONObject, edits: JSONObject, secret: String): JSONObject {
    val fresh = row.id.isBlank()
    val baseline = oidcFields(row)
    val settings = oidcFields(edits)
    require(!fresh || secret.isNotBlank() && secret != ADMIN_KEEP_SECRET) { tr("클라이언트 보안 비밀번호를 입력하세요.") }
    require(settings.str("name").isNotBlank() && settings.str("client_id").isNotBlank()) { tr("이름과 클라이언트 ID를 입력하세요.") }
    require(Regex("[a-z0-9-]+").matches(settings.str("slug").trim())) { tr("경로 이름에는 영문 소문자, 숫자, 하이픈만 사용할 수 있습니다.") }
    require(serverUrl(settings.str("issuer_url").trim(), settings.optBoolean("allow_insecure"))) {
        tr("발급자 URL과 연결 보안 설정을 확인하세요.")
    }
    return JSONObject().apply {
        settings.keys().forEach { field ->
            val value = settings.get(field)
            val normalized = if (value is String) value.trim() else value
            if (fresh || normalized != baseline.get(field)) put(field, if (normalized == "") JSONObject.NULL else normalized)
        }
        if (secret.isNotEmpty() && secret != ADMIN_KEEP_SECRET) put("client_secret", secret)
        require(length() > 0) { tr("변경된 항목이 없습니다.") }
    }
}

@Composable
internal fun AdminProviders(api: MailApi, back: () -> Unit) {
    val actions = rememberAdminActions()
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    var redirectBase by remember { mutableStateOf("") }
    var templateNote by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val row = selected
    if (row != null) {
        ProviderEditor(api, row, redirectBase, templateNote, actions) {
            selected = null
            templateNote = ""
            picking = false
            actions.reload()
        }
        return
    }
    AdminFrame(tr("통합 로그인"), back, actions) {
        AdminLoad(actions, { api.getAdmin("/admin/oidc") }) { data ->
            val providers = data.getJSONArray("providers").objects()
            val storedRedirectBase = data.str("redirectBase")
            val origin = (api as? HttpMailApi)?.origin.orEmpty()
            val base = storedRedirectBase.ifBlank { origin }
            fun edit(provider: JSONObject, note: String = "") {
                redirectBase = base
                templateNote = note
                selected = provider
            }
            if (picking) {
                AdminHeading(tr("제공자 템플릿 선택"))
                AdminNote(tr("빠르게 시작할 수 있도록 미리 설정된 템플릿을 선택하거나 직접 구성하려면 사용자 지정을 선택하세요."))
                adminOidcTemplates.forEach { template ->
                    val title = if (template.id == "custom") tr("사용자 지정") else template.name
                    AdminRow(title, tr(template.description), Icons.Outlined.Key) {
                        picking = false
                        edit(oidcTemplateRow(template), template.note)
                    }
                }
                TextButton({ picking = false }) { Text(tr("취소")) }
            } else {
                if (oidcAppUrlMismatch(storedRedirectBase, origin)) {
                    AdminNote(tr("이 페이지는 {1}에서 열려 있지만 로그인 콜백은 APP_URL({2})을 사용합니다. 제공자에 등록할 리디렉션 URI를 확인하세요.", origin, storedRedirectBase))
                }
                Button({ picking = true }) { Text(tr("OpenID Connect 제공업체 추가")) }
                AdminNote(tr("비밀번호 로그인 허용 여부는 서버 설정에서 변경할 수 있습니다."))
                if (providers.isEmpty()) AdminNote(tr("등록된 제공업체가 없습니다."))
                providers.forEach { provider ->
                    val state = if (provider.optBoolean("enabled")) tr("사용 중") else tr("사용 안 함")
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Outlined.Key, null, tint = MaterialTheme.colorScheme.primary)
                                Column(Modifier.weight(1f)) {
                                    Text(provider.str("name"), style = MaterialTheme.typography.titleMedium)
                                    AdminNote("$state · ${provider.str("issuer_url")}")
                                }
                                TextButton({ edit(provider) }, enabled = !actions.busy) { Text(tr("편집")) }
                                AdminDelete(tr("삭제"), !actions.busy) {
                                    actions.confirm(tr("제공업체 삭제"),
                                        tr("{1} 제공업체의 연결 정보와 이 계정으로 인증한 토큰을 삭제합니다. 사용자가 로그인할 다른 수단이 있는지 확인하세요.", provider.str("name")), true) {
                                        api.request("DELETE", "/admin/oidc/${encode(provider.id)}")
                                        actions.notice = tr("로그인 제공업체를 삭제했습니다.")
                                        actions.reload()
                                    }
                                }
                            }
                            val uri = adminOidcCallbackUri(base, provider.str("slug"))
                            if (uri.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SelectionContainer(Modifier.weight(1f)) { AdminNote(uri) }
                                    AdminCopyButton(uri, tr("복사"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderEditor(
    api: MailApi, row: JSONObject, base: String, note: String, actions: AdminActions, close: () -> Unit
) {
    val fresh = row.id.isEmpty()
    val original = remember(row) { oidcFields(if (fresh) JSONObject() else row) }
    var form by remember(row) { mutableStateOf(oidcFields(row)) }
    var secret by remember { mutableStateOf("") }
    val enabled = !actions.busy
    val dirty = form.toString() != original.toString() || secret.isNotEmpty()
    val endpoint = "/admin/oidc" + if (fresh) "" else "/${encode(row.id)}"
    @Composable fun field(key: String, title: String) {
        AdminField(title, form.str(key), enabled) { form = form.with(key, it) }
    }
    @Composable fun toggle(key: String, title: String, description: String = "") {
        AdminSwitch(title, form.optBoolean(key), enabled, description) { form = form.with(key, it) }
    }
    AdminFrame(if (fresh) tr("제공업체 추가") else row.str("name"), close, actions, dirty = dirty) {
        toggle("enabled", tr("사용"))
        field("name", tr("제공업체 이름"))
        AdminField(tr("경로 이름"), form.str("slug"), enabled) {
            form = form.with("slug", it.lowercase().filter { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '-' })
        }
        val slug = form.str("slug")
        if (base.isNotBlank()) {
            AdminHeading(tr("리디렉션 URI"))
            SelectionContainer { AdminNote(adminOidcCallbackUri(base, slug.ifBlank { "<slug>" })) }
        }
        field("issuer_url", tr("발급자 URL"))
        if (note.isNotBlank()) AdminNote(tr(note))
        field("client_id", tr("클라이언트 ID"))
        AdminField(if (fresh) tr("클라이언트 보안 비밀번호") else tr("새 보안 비밀번호 (비워 두면 유지)"),
            secret, enabled, KeyboardType.Password) { secret = it }
        field("scopes", tr("권한 범위"))
        AdminHeading(tr("계정 연결"))
        AdminChoice(tr("신규 사용자 등록"), form.str("provisioning_mode"),
            mapOf("disabled" to tr("이미 연결된 계정만"), "login_existing_only" to tr("기존 사용자만"), "open" to tr("신규 가입 허용")),
            enabled) { form = form.with("provisioning_mode", it) }
        field("allowed_domains", tr("허용 도메인 (쉼표로 구분)"))
        field("login_match_claim", tr("사용자 이름을 확인할 클레임"))
        AdminNote(tr("기본값은 email입니다. 사용자 이름이 이메일이 아닌 제공자는 preferred_username, upn 등을 사용하세요."))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OIDC_MATCH_CLAIM_SUGGESTIONS.forEach { claim ->
                FilterChip(form.str("login_match_claim") == claim,
                    { form = form.with("login_match_claim", claim) }, { Text(claim) }, enabled = enabled)
            }
        }
        field("admin_group_claim", tr("관리자 그룹 클레임"))
        field("admin_group_value", tr("관리자 그룹 값"))
        AdminNote(tr("그룹을 설정하면 로그인할 때마다 해당 그룹에 속한 사용자에게 관리자 권한을 부여하고 나머지 사용자의 관리자 권한을 회수합니다."))
        AdminHeading(tr("인증 보안"))
        toggle("require_email_verified", tr("인증된 이메일 필수"))
        toggle("idp_enforces_mfa", tr("제공업체에서 2단계 인증 적용"), tr("제공업체가 2단계 인증을 강제하는 경우에만 켜세요."))
        toggle("rp_initiated_logout", tr("로그아웃 시 제공업체 세션도 종료"))
        toggle("allow_insecure", tr("안전하지 않은 연결 허용"), tr("HTTP 연결과 인증서 검증 생략을 허용합니다. 신뢰하는 테스트 환경에서만 사용하세요."))
        Button({
            actions.confirm(tr("제공업체 저장"),
                if (fresh) tr("이 서버의 모든 사용자에게 새 로그인 설정을 적용합니다.")
                else tr("비활성화하거나 발급자 또는 클라이언트 ID를 변경하면 이 제공업체로 인증한 API 토큰이 폐기됩니다.")) {
                api.request(if (fresh) "POST" else "PATCH", endpoint, oidcPayload(row, form, secret))
                secret = ""
                actions.notice = tr("로그인 제공업체를 저장했습니다.")
                close()
            }
        }, enabled = enabled && dirty) { Text(tr("저장")) }
        if (!fresh) AdminDelete(tr("제공업체 삭제"), enabled) {
            actions.confirm(tr("제공업체 삭제"), tr("{1} 제공업체의 연결 정보와 이 계정으로 인증한 토큰을 삭제합니다. 사용자가 로그인할 다른 수단이 있는지 확인하세요.", row.str("name")), true) {
                api.request("DELETE", endpoint)
                actions.notice = tr("로그인 제공업체를 삭제했습니다.")
                close()
            }
        }
    }
}

internal fun oauthCredentials(
    provider: String, original: JSONObject?, id: String, secret: String, tenant: String, redirect: String,
    envRedirect: Boolean
): JSONObject {
    val google = provider == "google"
    require(google || provider == "microsoft")
    require(id.isNotBlank()) { tr("클라이언트 ID를 입력하세요.") }
    require(google || tenant.isNotBlank()) { tr("테넌트 ID를 입력하세요.") }
    val stored = original?.str("clientSecret") == ADMIN_KEEP_SECRET
    val next = secret.ifBlank { if (stored) ADMIN_KEEP_SECRET else "" }
    require(!google || next.isNotBlank()) { tr("Google 클라이언트 보안 비밀번호를 입력하세요.") }
    require(!google || envRedirect || redirect.isNotBlank()) { tr("Google 리디렉션 URI를 입력하세요.") }
    require(redirect.isBlank() || serverUrl(redirect.trim(), allowHttp = true)) { tr("리디렉션 URI를 확인하세요.") }
    val result = json("clientId" to id.trim(), "clientSecret" to next, "redirectUri" to redirect.trim())
    if (!google) result.put("tenantId", tenant.trim())
    return result
}

internal fun microsoftPersonalStatusLabel(caps: JSONObject): String = when (caps.str("personalVia")) {
    "own" -> tr("자체 앱 사용 중")
    "shared" -> tr("MailFlow 공유 앱 사용 중")
    else -> tr("사용 안 함")
}

internal fun microsoftWorkStatusLabel(caps: JSONObject): String =
    if (caps.optBoolean("workAccounts")) tr("자체 앱 사용 중") else tr("설정 안 됨")

internal fun oauthCallbackUri(origin: String, provider: String): String =
    if (origin.isBlank()) "" else "${origin.trimEnd('/')}/oauth/$provider/callback"

@Composable
internal fun AdminOAuth(api: MailApi, back: () -> Unit) {
    val actions = rememberAdminActions()
    var provider by remember { mutableStateOf("google") }
    var guideOpen by remember(provider) { mutableStateOf(false) }
    AdminFrame(tr("메일 계정 로그인"), back, actions) {
        AdminLoad(actions, {
            json("config" to api.getAdmin("/integrations"), "status" to api.getAdmin("/integrations/status"))
        }) { data ->
            val enabled = !actions.busy
            val config = data.getJSONObject("config")
            val status = data.getJSONObject("status")
            val apps = mapOf("google" to "Google", "microsoft" to "Microsoft")
            val initial = remember {
                apps.keys.associateWith { key ->
                    val stored = config.optJSONObject(key)
                    json("clientId" to stored?.str("clientId").orEmpty(), "clientSecret" to "",
                        "tenantId" to stored?.str("tenantId").orEmpty(), "redirectUri" to stored?.str("redirectUri").orEmpty())
                }
            }
            val forms = remember { initial.toList().toMutableStateMap() }
            val name = apps.getValue(provider)
            val current = config.optJSONObject(provider)
            val caps = status.optJSONObject(provider) ?: JSONObject()
            val form = forms.getValue(provider)
            val edited = form.toString() != initial.getValue(provider).toString()
            val callback = oauthCallbackUri((api as? HttpMailApi)?.origin.orEmpty(), provider)
            actions.WatchEdits(edited)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                apps.forEach { (key, title) -> FilterChip(provider == key, { provider = key }, { Text(title) }, enabled = enabled && !edited) }
            }
            if (edited) TextButton({ forms[provider] = initial.getValue(provider) }, enabled = enabled) { Text(tr("저장 전 변경 취소")) }
            AdminNote(if (caps.optBoolean("configured")) tr("{1} OAuth 앱을 사용 중입니다.", name)
                else tr("사용자의 메일 연결에 사용할 {1} OAuth 앱을 등록하세요.", name))
            if (provider == "microsoft") {
                AdminNote(tr("개인 계정: {1}", microsoftPersonalStatusLabel(caps)))
                AdminNote(tr("회사 및 학교 계정: {1}", microsoftWorkStatusLabel(caps)))
                if (caps.str("personalVia") == "own") {
                    AdminNote(tr("자체 앱이 개인 계정을 처리하므로 MailFlow 공유 앱은 사용하지 않습니다."))
                }
            } else {
                AdminNote(tr("설정 상태: {1}", if (caps.optBoolean("configured")) tr("설정됨") else tr("설정 안 됨")))
            }
            TextButton({ guideOpen = !guideOpen }, enabled = enabled) {
                Text(if (guideOpen) tr("설정 안내 닫기")
                    else if (provider == "microsoft") tr("Microsoft Entra 앱 등록 안내") else tr("Google OAuth 클라이언트 설정 안내"))
            }
            if (guideOpen) {
                if (callback.isNotBlank()) AdminNote(tr("현재 서버 콜백 주소: {1}", callback))
                if (provider == "microsoft") {
                    AdminNote(tr("1. portal.azure.com → Microsoft Entra ID → 앱 등록 → 새 등록에서 지원되는 계정 유형으로 '조직 디렉터리 및 개인 Microsoft 계정의 계정'을 선택합니다."))
                    AdminNote(tr("2. 리디렉션 URI 유형을 웹으로 설정하고 위 콜백 주소를 붙여넣습니다."))
                    AdminNote(tr("3. API 권한 → 권한 추가 → 내 조직에서 사용하는 API → Office 365 Exchange Online → 위임된 권한에서 IMAP.AccessAsUser.All과 SMTP.Send를 추가합니다."))
                    AdminNote(tr("4. API 권한 → 권한 추가 → Microsoft Graph → 위임된 권한에서 offline_access, openid, email, profile을 추가합니다."))
                    AdminNote(tr("5. 조직/회사 계정만 해당: 조직에 대한 관리자 동의를 부여합니다. 개인 계정은 이 단계를 건너뜁니다."))
                    AdminNote(tr("6. 인증서 및 암호 → 새 클라이언트 암호에서 값(ID 아님)을 복사해 아래 클라이언트 보안 비밀번호에 입력합니다."))
                } else {
                    AdminNote(tr("1. console.cloud.google.com에서 프로젝트를 선택하거나 만듭니다. Workspace 도메인은 해당 도메인 계정으로 로그인합니다."))
                    AdminNote(tr("2. API 및 서비스 → 라이브러리에서 Gmail API를 사용 설정합니다."))
                    AdminNote(tr("3. OAuth 동의 화면에서 사용자 유형을 설정하고 https://mail.google.com/ 범위를 추가합니다."))
                    AdminNote(tr("4. 사용자 인증 정보 → 사용자 인증 정보 만들기 → OAuth 클라이언트 ID → 웹 애플리케이션을 만들고 위 콜백 주소를 승인된 리디렉션 URI로 추가합니다."))
                    AdminNote(tr("https://mail.google.com/은 제한된 범위입니다. Workspace 조직 프로젝트는 내부 사용자 유형을 선택하면 검증 없이 새로고침 토큰이 만료되지 않습니다. 외부 + 테스트 모드는 즉시 작동하지만 Google이 7일 후 새로고침 토큰을 폐기하므로 매주 다시 연결해야 합니다."))
                }
            }
            @Composable fun field(key: String, label: String, type: KeyboardType = KeyboardType.Text) {
                AdminField(label, form.str(key), enabled, type) { forms[provider] = form.with(key, it) }
            }
            field("clientId", tr("클라이언트 ID"))
            field("clientSecret", if (current?.str("clientSecret") == ADMIN_KEEP_SECRET) tr("새 보안 비밀번호 (비워 두면 유지)")
                else tr("클라이언트 보안 비밀번호"), KeyboardType.Password)
            if (provider == "microsoft") {
                field("tenantId", tr("테넌트 ID"))
                AdminNote(tr("개인 Outlook.com/Hotmail만 쓰려면 consumers, 개인과 조직 모두 common, 단일 조직은 테넌트 UUID를 사용하세요."))
            }
            field("redirectUri", tr("리디렉션 URI"), KeyboardType.Uri)
            AdminNote(when {
                provider == "microsoft" && callback.isNotBlank() -> tr("비워 두면 기기 코드로 로그인합니다. Azure에 등록한 주소와 정확히 일치해야 합니다. 예: {1}", callback)
                provider == "microsoft" -> tr("리디렉션 URI를 비워 두면 기기 코드로 로그인합니다.")
                callback.isNotBlank() -> tr("Google Cloud에 등록한 주소와 정확히 일치해야 합니다. 예: {1}", callback)
                else -> tr("Google에 등록한 /oauth/google/callback 주소를 입력하세요.")
            })
            Button({
                actions.confirm(tr("{1} 설정 저장", name), tr("서버의 모든 {1} 계정에 적용됩니다. 연결 오류가 있는 계정은 자동으로 재연결합니다.", name)) {
                    val payload = oauthCredentials(provider, current, form.str("clientId"), form.str("clientSecret"),
                        form.str("tenantId"), form.str("redirectUri"), caps.optBoolean("envRedirectUri"))
                    api.request("POST", "/integrations/$provider", payload)
                    actions.notice = tr("{1} 설정을 저장했습니다.", name)
                    actions.reload()
                }
            }, enabled = enabled && edited) { Text(tr("저장")) }
            if (current != null) AdminDelete(tr("{1} 설정 삭제", name), enabled && !edited) {
                actions.confirm(tr("{1} 설정 삭제", name), tr("저장된 OAuth 앱 정보를 삭제하고 서버 환경 설정을 사용합니다. 연결한 계정의 인증에 영향을 줄 수 있습니다."), true) {
                    api.request("DELETE", "/integrations/$provider")
                    actions.reload()
                }
            }
            if (provider == "microsoft" && caps.optBoolean("builtinAppShipped")) {
                HorizontalDivider()
                AdminSwitch(tr("MailFlow 기본 앱 허용"), caps.optBoolean("builtinApp"), enabled && !edited,
                    tr("별도 설정이 필요 없습니다. 끄더라도 이미 연결한 계정은 계속 작동합니다.")) { active ->
                    actions.confirm(tr("Microsoft 기본 앱 설정 변경"), tr("새로 연결하는 개인 계정의 로그인 방식에 적용됩니다.")) {
                        api.request("PUT", "/integrations/microsoft/builtin-app", json("enabled" to active))
                        actions.reload()
                    }
                }
            }
        }
    }
}

// A saved config stores port as a JSON number. Normalize it to text like the editable field so
// selecting the same encryption option does not look like an edit or block deletion.
internal fun smtpInitialForm(config: JSONObject?): JSONObject =
    if (config == null) json("port" to "587", "tls" to "STARTTLS", "fromName" to "MailFlow")
    else config.with("port", config.str("port").ifBlank { "587" })

internal fun smtpPayload(form: JSONObject, password: String): JSONObject {
    val host = form.str("host").trim()
    val user = form.str("user").trim()
    val port = form.str("port").toIntOrNull()
    require(host.isNotBlank() && user.isNotBlank()) { tr("SMTP 호스트와 사용자 이름을 입력하세요.") }
    require(port != null && port in 1..65535) { tr("포트는 1~65535 사이의 숫자입니다.") }
    val from = form.str("fromEmail").trim()
    require(from.isEmpty() || adminEmailPattern.matches(from)) { tr("보내는 주소를 확인하세요.") }
    // A relay without authentication is valid: host and username are the only required fields,
    // and a blank password on a new config is sent empty. An existing saved password is kept.
    val stored = form.str("pass")
    val nextPassword = password.ifEmpty { if (stored == ADMIN_KEEP_SECRET) ADMIN_KEEP_SECRET else "" }
    return json("host" to host, "port" to port, "tls" to form.str("tls"), "user" to user, "fromEmail" to from,
        "fromName" to form.str("fromName").trim(), "pass" to nextPassword)
}

@Composable
internal fun AdminSmtp(api: MailApi, back: () -> Unit) {
    val actions = rememberAdminActions()
    val path = "/admin/system-email"
    AdminFrame(tr("시스템 메일"), back, actions) {
        AdminLoad(actions, { api.getAdmin(path) }) { data ->
            val config = data.optJSONObject("config")
            val initial = remember { smtpInitialForm(config) }
            var form by remember { mutableStateOf(initial) }
            var password by remember { mutableStateOf("") }
            val edited = form.toString() != initial.toString() || password.isNotEmpty()
            actions.WatchEdits(edited)
            val enabled = !actions.busy
            @Composable fun field(key: String, label: String, type: KeyboardType = KeyboardType.Text) {
                AdminField(label, form.str(key), enabled, type) { form = form.with(key, it) }
            }
            AdminNote(tr("초대, 비밀번호 재설정, 2단계 인증 코드를 보내는 계정입니다."))
            field("host", tr("SMTP 호스트"), KeyboardType.Uri)
            field("port", tr("포트"), KeyboardType.Number)
            AdminChoice(tr("연결 방식"), form.str("tls"),
                mapOf("STARTTLS" to "STARTTLS (587)", "SSL" to "SSL/TLS (465)", "none" to tr("사용 안 함 (25)")), enabled) {
                // The port is a separate input, as in the web SystemEmailSection; changing the
                // encryption mode must not overwrite a manually configured port.
                form = form.with("tls", it)
            }
            field("user", tr("사용자 이름"))
            AdminField(if (config?.str("pass") == ADMIN_KEEP_SECRET) tr("새 비밀번호 (비워 두면 유지)") else tr("비밀번호"),
                password, enabled, KeyboardType.Password) { password = it }
            field("fromName", tr("보내는 사람"))
            field("fromEmail", tr("보내는 주소"), KeyboardType.Email)
            Button({
                val storedPassword = config?.str("pass") == ADMIN_KEEP_SECRET
                val changedRelay = config != null && storedPassword && password.isEmpty() && config.str("host").trim() != form.str("host").trim()
                val detail = if (changedRelay) tr("저장된 SMTP 비밀번호가 새 호스트 {1}에 사용됩니다. 신뢰하는 서버인지 확인하세요.", form.str("host"))
                    else tr("새 서버 설정으로 시스템 메일을 발송하게 됩니다. 저장 후 연결을 테스트하세요.")
                actions.confirm(tr("SMTP 설정 저장"), detail) {
                    api.request("POST", path, smtpPayload(form, password))
                    password = ""
                    actions.notice = tr("SMTP 설정을 저장했습니다.")
                    actions.reload()
                }
            }, enabled = enabled && form.str("host").isNotBlank() && form.str("user").isNotBlank()) { Text(tr("저장")) }
            if (config != null) {
                OutlinedButton({
                    actions.confirm(tr("연결 테스트"), tr("서버에 저장된 SMTP 계정의 인증을 확인합니다. 메일은 보내지 않습니다.")) {
                        api.request("POST", "$path/test")
                        actions.notice = tr("SMTP 연결을 확인했습니다.")
                    }
                }, enabled = enabled) { Text(tr("저장된 설정으로 연결 테스트")) }
                AdminDelete(tr("SMTP 설정 삭제"), enabled && !edited) {
                    actions.confirm(tr("SMTP 설정 삭제"), tr("시스템 메일을 삭제하면 초대 메일과 비밀번호 재설정, 이메일 인증 코드 발송이 중지됩니다."), true) {
                        api.request("DELETE", path)
                        actions.reload()
                    }
                }
            }
        }
    }
}
