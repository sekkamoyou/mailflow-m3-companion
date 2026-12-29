package dev.mailflow.m3

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class AuthProvider(val slug: String, val name: String)

internal data class AuthPolicy(
    val origin: String,
    val displayName: String,
    val registrationOpen: Boolean,
    val ssoOnly: Boolean,
    val providers: List<AuthProvider> = emptyList()
)

internal val providerSlug = Regex("[a-z0-9-]{1,128}")

internal suspend fun MailApi.authPolicy(origin: String): AuthPolicy {
    val status = request("GET", "/auth/registration-status") as JSONObject
    val ssoOnly = status.optBoolean("internalAuthDisabled")
    return AuthPolicy(origin, status.str("displayName").trim().take(100),
        status.optBoolean("open") && !ssoOnly, ssoOnly)
}

internal suspend fun MailApi.authProviders(): List<AuthProvider> {
    val data = request("GET", "/auth/oidc/providers") as JSONObject
    return data.optJSONArray("providers")?.objects().orEmpty().mapNotNull { item ->
        val slug = item.str("slug")
        val name = item.str("name").trim().take(100)
        if (!providerSlug.matches(slug) || name.isBlank()) null else AuthProvider(slug, name)
    }.distinctBy { it.slug }
}

internal enum class AuthLink(val key: String, val path: String) {
    INVITE("invite", "/register"), RESET("reset_token", "/login")
}

// The user supplies the server independently. A pasted e-mail link must never choose
// the destination to which the app sends an invitation, password, or reset token.
internal fun authToken(origin: String, input: String, type: AuthLink): String {
    val raw = input.trim()
    val format = Regex("[0-9a-fA-F]{64}")
    if (format.matches(raw)) return raw
    val url = raw.toHttpUrlOrNull()
    val query = raw.substringAfter('?', "").substringBefore('#')
    require(url != null && '\\' !in raw && raw.none { it.isISOControl() } && url.fragment == null &&
        url.username.isEmpty() && url.password.isEmpty() && url.encodedPath in setOf("/", type.path) &&
        url.newBuilder().query(null).encodedPath("/").build().toString() == "$origin/" &&
        url.querySize == 1 && url.queryParameterName(0) == type.key &&
        query.isNotEmpty() && '&' !in query && query.substringBefore('=') == type.key &&
        '=' in query && query.substringAfter('=').isNotEmpty()) {
        tr("선택한 서버에서 받은 링크 또는 코드를 입력하세요.")
    }
    return requireNotNull(url.queryParameterValue(0)?.takeIf { format.matches(it) }) {
        tr("메일에 있는 코드를 다시 확인하세요.")
    }
}

internal class VerifiedInvite(val origin: String, val token: String, val email: String)

internal suspend fun MailApi.validateInvite(origin: String, input: String): VerifiedInvite {
    val token = authToken(origin, input, AuthLink.INVITE)
    val result = try {
        request("GET", "/auth/invite/$token") as JSONObject
    } catch (error: ApiError) {
        if (error.status == 404) throw IllegalArgumentException(tr("만료되었거나 사용할 수 없는 초대입니다."))
        throw error
    }
    require(result.optBoolean("valid")) { tr("만료되었거나 사용할 수 없는 초대입니다.") }
    return VerifiedInvite(origin, token, result.str("email"))
}

internal fun newPasswordCheck(password: String, confirmation: String = password) {
    require(password.length >= 8 && password.toByteArray(Charsets.UTF_8).size <= 72) {
        tr("비밀번호는 8자 이상, UTF-8 기준 72바이트 이하로 입력하세요.")
    }
    require(password == confirmation) { tr("비밀번호가 일치하지 않습니다.") }
}

// First-time SSO matching can be refused until an administrator confirms the account
// username. Tell the user the safe path instead of implying an automatic or bypass route.
internal fun AuthPolicy.ssoMatchGuidance(): String? {
    if (providers.isEmpty()) return null
    return if (ssoOnly) {
        tr("확인되지 않은 사용자 이름은 통합 로그인에 자동으로 연결할 수 없습니다. 비밀번호 로그인이 꺼져 있으므로 관리자에게 사용자 이름 확인을 요청하세요.")
    } else {
        tr("확인되지 않은 사용자 이름은 통합 로그인에 자동으로 연결할 수 없습니다. 먼저 비밀번호로 로그인한 뒤 설정의 보안 메뉴에서 통합 로그인을 연결하거나 관리자에게 사용자 이름 확인을 요청하세요.")
    }
}

internal fun AuthPolicy.registrationBody(username: String, password: String, invite: String, verified: VerifiedInvite?): JSONObject {
    require(!ssoOnly) { tr("이 서버에서는 통합 로그인만 사용할 수 있습니다.") }
    val name = username.trim()
    require(name.length in 1..120 && !name.any { it.isISOControl() }) { tr("사용자 이름은 1~120자로 입력하세요.") }
    newPasswordCheck(password)
    val data = json("username" to name, "password" to password)
    if (invite.isBlank()) {
        require(registrationOpen) { tr("이 서버에 가입하려면 초대가 필요합니다.") }
    } else {
        val token = authToken(origin, invite, AuthLink.INVITE)
        require(verified != null && verified.origin == origin && verified.token == token) { tr("초대를 먼저 확인하세요.") }
        data.put("inviteToken", token)
    }
    return data
}
