package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

internal val directoryAddress = Regex("""[^@,;<>\s\p{Cc}\p{Cf}]+@[^@,;<>\s\p{Cc}\p{Cf}]+""")

internal enum class MailProvider { MICROSOFT_PERSONAL, GMAIL, YAHOO, ICLOUD, OTHER }

// Settings search entries that open an existing account's editor at a specific section,
// or open its alias list. Consumed once by AccountsScreen through LocalSettingsEntry.
internal const val ACCOUNTS_ENTRY_ADD = "accounts-add"
internal const val ACCOUNTS_ENTRY_ALIAS = "accounts-alias"

internal enum class AccountEditorTarget(val entryId: String) {
    SIGNATURE("accounts-signature"),
    AUTO_CC("accounts-auto-cc"),
    AUTO_BCC("accounts-auto-bcc"),
    IMAP("accounts-imap"),
    SMTP("accounts-smtp"),
    COLOR("accounts-color");

    companion object {
        fun fromEntry(entry: String): AccountEditorTarget? = entries.firstOrNull { it.entryId == entry }
    }
}

private val emailAddressPattern = Regex("""^[^\s@]+@([^\s@]+\.[^\s@]+)$""")
private val microsoftPersonalDomain = Regex("""^(?:outlook|hotmail|live|msn|passport|windowslive)\.(?:com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})$""")
private val gmailDomain = Regex("""^(?:gmail|googlemail)\.com$""")
private val yahooDomain = Regex("""^(?:yahoo|ymail|rocketmail)\.(?:com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})$""")
private val icloudDomain = Regex("""^(?:icloud|me|mac)\.com$""")

internal fun emailDomain(email: String): String? =
    emailAddressPattern.matchEntire(email.trim().lowercase())?.groupValues?.get(1)

// Same rule as frontend-material/src/utils/providerDetect.js: domain only, no MX lookup.
internal fun detectProvider(email: String): MailProvider? {
    val domain = emailDomain(email) ?: return null
    return when {
        microsoftPersonalDomain.matches(domain) -> MailProvider.MICROSOFT_PERSONAL
        gmailDomain.matches(domain) -> MailProvider.GMAIL
        yahooDomain.matches(domain) && domain != "yahoo.co.jp" -> MailProvider.YAHOO
        icloudDomain.matches(domain) -> MailProvider.ICLOUD
        else -> MailProvider.OTHER
    }
}

internal fun isMicrosoftImapHost(host: String): Boolean {
    val h = host.trim().lowercase()
    return ".outlook.com" in h || "office365.com" in h || ".hotmail.com" in h || ".live.com" in h
}

internal fun prefilledAccount(email: String, provider: MailProvider): JSONObject {
    val data = JSONObject()
    val value = email.trim()
    data.put("color", "#6366f1")
    if (value.isNotEmpty()) {
        data.put("email_address", value)
        data.put("auth_user", value)
    }
    val hosts: Pair<String, String>? = when (provider) {
        MailProvider.GMAIL -> "imap.gmail.com" to "smtp.gmail.com"
        MailProvider.YAHOO -> "imap.mail.yahoo.com" to "smtp.mail.yahoo.com"
        MailProvider.ICLOUD -> "imap.mail.me.com" to "smtp.mail.me.com"
        else -> null
    }
    if (hosts != null) {
        data.put("imap_host", hosts.first)
        data.put("imap_port", "993")
        data.put("smtp_host", hosts.second)
        data.put("smtp_port", "587")
        data.put("smtp_tls", "STARTTLS")
    }
    return data
}

internal data class IntegrationCaps(
    val googleSignIn: Boolean = false,
    val microsoftPersonal: Boolean = false,
    val microsoftWork: Boolean = false,
    val microsoftPersonalVia: String = "",
    val microsoftPersonalRedirect: Boolean = false,
    val microsoftWorkRedirect: Boolean = false
) {
    fun microsoftRedirect(mode: String): Boolean = if (mode == "work") microsoftWorkRedirect else microsoftPersonalRedirect
    fun microsoftSharedApp(mode: String): Boolean = mode == "personal" && microsoftPersonalVia == "shared"
    fun microsoftKind(email: String): String =
        if (detectProvider(email) != MailProvider.MICROSOFT_PERSONAL && microsoftWork) "work" else "personal"
    fun microsoftOffered(kind: String): Boolean = if (kind == "work") microsoftWork else microsoftPersonal
    val microsoftRedirectAny: Boolean get() = microsoftPersonalRedirect || microsoftWorkRedirect

    companion object {
        fun parse(status: JSONObject?): IntegrationCaps {
            val google = status?.optJSONObject("google")
            val ms = status?.optJSONObject("microsoft")
            return IntegrationCaps(
                googleSignIn = google?.optBoolean("signIn") == true,
                microsoftPersonal = ms?.optBoolean("personalAccounts") == true,
                microsoftWork = ms?.optBoolean("workAccounts") == true,
                microsoftPersonalVia = ms?.str("personalVia").orEmpty(),
                microsoftPersonalRedirect = ms?.optBoolean("personalRedirect") == true,
                microsoftWorkRedirect = ms?.optBoolean("workRedirect") == true
            )
        }
    }
}

internal data class AccountFields(
    val name: String, val email: String, val sender: String, val unified: Boolean,
    val imapHost: String, val imapPort: String, val user: String,
    val smtpHost: String, val smtpPort: String, val smtpUser: String,
    val color: String, val icon: String, val enabled: Boolean, val notifications: Boolean,
    val signature: String, val signatureEnabled: Boolean, val cc: String, val bcc: String,
    val smtpTls: String, val skipVerify: Boolean,
    val antispam: Boolean = false, val trustedAuthserv: String = ""
) {
    constructor(account: JSONObject) : this(
        account.str("name"), account.str("email_address"), account.str("sender_name"),
        account.optBoolean("include_in_unified_inbox", true),
        account.str("imap_host"), account.str("imap_port").ifEmpty { "993" }, account.str("auth_user"),
        account.str("smtp_host"), account.str("smtp_port").ifEmpty { "587" }, account.str("smtp_auth_user"),
        account.str("color"), account.str("icon"), account.optBoolean("enabled", true),
        account.optBoolean("notifications_enabled", true), account.str("signature"),
        account.optBoolean("signature_enabled", true), account.addressText("auto_cc_addresses"),
        account.addressText("auto_bcc_addresses"), account.str("smtp_tls").ifBlank {
            if (account.optInt("smtp_port") == 465) "SSL" else "STARTTLS"
        }, account.optBoolean("imap_skip_tls_verify"),
        account.optBoolean("antispam_enabled"), account.str("trusted_authserv_id")
    )

    fun payload(account: JSONObject, password: String, smtpPassword: String): JSONObject {
        val adding = account.str("id").isEmpty()
        val initial = AccountFields(account)
        val data = JSONObject()
        require(name.isNotBlank()) { tr("표시 이름을 입력하세요.") }
        if (adding) {
            require(email.trim().matches(directoryAddress)) { tr("이메일 주소를 확인하세요.") }
            data.put("email_address", email.trim())
        } else {
            if (unified != initial.unified) data.put("include_in_unified_inbox", unified)
            if (enabled != initial.enabled) data.put("enabled", enabled)
            if (notifications != initial.notifications) data.put("notifications_enabled", notifications)
            if (cc != initial.cc || bcc != initial.bcc) {
                val visible = addressList(cc)
                val hidden = addressList(bcc)
                require(visible.none { v -> hidden.any { it.equals(v, true) } }) {
                    tr("같은 주소를 자동 참조와 자동 숨은참조에 함께 넣을 수 없습니다.")
                }
                data.put("auto_cc_addresses", JSONArray(visible))
                data.put("auto_bcc_addresses", JSONArray(hidden))
            }
            if (antispam != initial.antispam) data.put("antispam_enabled", antispam)
            if (trustedAuthserv.trim() != initial.trustedAuthserv.trim()) {
                data.put("trusted_authserv_id", trustedAuthservId(trustedAuthserv) ?: JSONObject.NULL)
            }
        }
        if (icon != initial.icon) data.put("icon", icon.trim().ifEmpty { JSONObject.NULL })
        if (color != initial.color) {
            require(color.matches(Regex("#[a-fA-F0-9]{6}"))) { tr("계정 색상을 #RRGGBB 형식으로 입력하세요.") }
            data.put("color", color)
        }
        if (signature != initial.signature) data.put("signature", signature.ifBlank { JSONObject.NULL })
        if (signatureEnabled != initial.signatureEnabled) data.put("signature_enabled", signatureEnabled)
        if (adding || name != initial.name) data.put("name", name.trim())
        if (sender != initial.sender) data.put("sender_name", sender.trim().ifEmpty { JSONObject.NULL })

        // OAuth accounts own their login and server configuration. Leave all hidden fields alone.
        if (account.str("oauth_provider").isEmpty()) {
            if (adding || imapHost != initial.imapHost) data.put("imap_host", host(imapHost))
            // SMTP is optional: a receive-only account can be saved without an outgoing server.
            if (adding || smtpHost != initial.smtpHost) data.put("smtp_host", optionalHost(smtpHost))
            if (adding || imapPort != initial.imapPort) data.put("imap_port", port(imapPort))
            if (adding || smtpPort != initial.smtpPort || smtpTls != initial.smtpTls) {
                val number = port(smtpPort)
                data.put("smtp_port", number)
                data.put("smtp_tls", if (number == 465) "SSL" else smtpTls)
            }
            if (skipVerify != initial.skipVerify) data.put("imap_skip_tls_verify", skipVerify)
            if (adding || user != initial.user) data.put("auth_user", user.trim().ifEmpty {
                if (imapHost.trim().equals("imap.mail.yahoo.co.jp", true)) email.trim().substringBefore('@') else email.trim()
            })
            require(!adding || password.isNotEmpty()) { tr("비밀번호를 입력하세요.") }
            if (password.isNotEmpty()) data.put("auth_pass", password)

            if (smtpUser.isNotBlank()) {
                if (smtpUser != initial.smtpUser) data.put("smtp_auth_user", smtpUser.trim())
                if (smtpPassword.isNotEmpty()) data.put("smtp_auth_pass", smtpPassword)
            } else {
                require(smtpPassword.isEmpty()) { tr("SMTP 사용자 이름을 입력하세요.") }
                // Only an explicit removal of a separate login may clear the stored secret.
                if (initial.smtpUser.isNotBlank()) {
                    data.put("smtp_auth_user", JSONObject.NULL)
                    data.put("smtp_auth_pass", JSONObject.NULL)
                }
            }
        } else {
            // Shared/delegated mailbox: blank means the account's own address. Send only on change.
            val mailbox = user.trim().ifEmpty { email.trim() }
            val original = initial.user.trim().ifEmpty { email.trim() }
            if (mailbox != original) {
                require(mailbox.matches(directoryAddress)) { tr("열 사서함 주소를 확인하세요.") }
                data.put("auth_user", mailbox)
            }
        }
        require(data.length() > 0) { tr("변경된 내용이 없습니다.") }
        return data
    }

    private fun port(text: String) = text.toIntOrNull()?.takeIf { it in 1..65535 }
        ?: throw IllegalArgumentException(tr("포트는 1~65535 사이의 숫자로 입력하세요."))

    private fun host(value: String) = value.trim().also { host ->
        require(host.isNotEmpty() && '/' !in host && host.none(Char::isWhitespace)) { tr("서버 주소를 확인하세요.") }
    }

    private fun optionalHost(value: String): Any {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return JSONObject.NULL
        return host(trimmed)
    }
}

private fun JSONObject.addressText(key: String): String {
    val array = optJSONArray(key) ?: return ""
    return (0 until array.length()).joinToString(", ") { array.getString(it) }
}

private fun addressList(value: String): List<String> {
    val addresses = value.split(Regex("[,;\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
    require(addresses.size <= 10) { tr("자동 수신자는 각 항목마다 10명까지 추가할 수 있습니다.") }
    require(addresses.all {
        it.length <= 254 && it.matches(directoryAddress) && '.' in it.substringAfter('@') &&
            it.none { c -> c in "():" } && !it.endsWith('.') && "@." !in it
    }) { tr("자동 수신자 주소를 확인하세요.") }
    return addresses
}

// Same shape the backend accepts for Authentication-Results authserv-id: letters, digits,
// ".", "-", "_", "/", ":"; brackets are rejected; >255 rejected; blank clears it.
// Like backend normalizeAuthservId(), store the lowercase part before a "/" suffix.
internal val oauthResultReferencePattern = Regex("""[A-Za-z0-9_-]{20,128}""")
internal fun oauthResultReference(response: JSONObject?): String? =
    response?.str("reference")?.takeIf { oauthResultReferencePattern.matches(it) }

internal fun oauthResultStartBody(provider: String, repairAccountId: String? = null): JSONObject {
    require(provider == "google" || provider == "microsoft")
    return JSONObject().apply {
        put("provider", provider)
        if (!repairAccountId.isNullOrEmpty()) put("accountId", repairAccountId)
    }
}

internal fun oauthResultConsumeBody(reference: String, provider: String, repairAccountId: String? = null): JSONObject {
    require(oauthResultReferencePattern.matches(reference))
    return oauthResultStartBody(provider, repairAccountId).put("reference", reference)
}

internal val trustedAuthservPattern = Regex("""[A-Za-z0-9._:/-]{1,255}""")
internal fun trustedAuthservId(raw: String): String? {
    val id = raw.trim()
    if (id.isEmpty()) return null
    require(id.length <= 255 && trustedAuthservPattern.matches(id)) {
        tr("인증 서버 ID는 영문, 숫자, 마침표, 하이픈, 밑줄, 콜론, 슬래시만 사용할 수 있습니다. 대괄호는 사용할 수 없습니다.")
    }
    return id.lowercase().substringBefore('/').trim().ifEmpty { null }
}

internal fun trustedAuthservUpdate(account: JSONObject, enabled: Boolean, trusted: String): JSONObject {
    val update = JSONObject()
    if (account.optBoolean("antispam_enabled") != enabled) update.put("antispam_enabled", enabled)
    if (enabled && trusted.trim() != account.str("trusted_authserv_id")) {
        update.put("trusted_authserv_id", trustedAuthservId(trusted) ?: JSONObject.NULL)
    }
    return update
}

internal data class MailAlias(val name: String, val email: String, val reply: String, val signature: String) {
    constructor(row: JSONObject) : this(row.str("name"), row.str("email"), row.str("reply_to"), row.str("signature"))

    fun payload(): JSONObject {
        require(name.isNotBlank() && name.none { it.isISOControl() }) { tr("별칭 이름을 확인하세요.") }
        require(email.trim().matches(directoryAddress)) { tr("별칭 이메일 주소를 확인하세요.") }
        require(reply.isBlank() || reply.trim().matches(directoryAddress)) { tr("답장 주소를 확인하세요.") }
        return json("name" to name.trim(), "email" to email.trim(), "reply_to" to reply.trim().ifBlank { null },
            "signature" to signature.ifBlank { null })
    }
}

internal fun reorderAccounts(accounts: List<JSONObject>, from: Int, to: Int): JSONObject {
    require(from in accounts.indices && to in accounts.indices)
    val ids = accounts.map { it.getString("id") }.toMutableList()
    require(ids.distinct().size == ids.size)
    ids.add(to, ids.removeAt(from))
    return json("ids" to JSONArray(ids))
}

internal enum class AccountErrorKind { IMAP_OFF_PERSONAL, IMAP_OFF_WORK, SIGN_IN, APP_CONFIG, AUTH_FAILED, CONNECTION }
internal enum class AccountErrorAction { OPEN_OUTLOOK, RETRY, SIGN_IN, EDIT, ADMIN }

internal data class AccountErrorInfo(
    val kind: AccountErrorKind,
    val label: String,
    val title: String,
    val body: String,
    val steps: List<String> = emptyList(),
    val outro: String? = null,
    val actions: List<AccountErrorAction>,
    val detail: String
)

internal const val OUTLOOK_WEB_URL = "https://outlook.live.com/mail/"
internal const val SIGNATURE_IMAGE_MAX_BYTES = 300 * 1024
internal fun signatureImageAllowed(size: Int, mime: String?): Boolean =
    size in 1..SIGNATURE_IMAGE_MAX_BYTES && mime in setOf("image/png", "image/jpeg", "image/webp", "image/gif")

internal fun describeAccountError(account: JSONObject, isAdmin: Boolean = false): AccountErrorInfo? {
    val detail = account.str("sync_error")
    if (detail.isBlank()) return null
    val code = account.str("sync_error_code")
    val provider = account.str("oauth_provider")
    val email = account.str("email_address")
    val signInProvider = provider in setOf("microsoft", "google")
    fun info(
        kind: AccountErrorKind, label: String, title: String, body: String,
        actions: List<AccountErrorAction>, steps: List<String> = emptyList(), outro: String? = null
    ) = AccountErrorInfo(kind, label, title, body, steps, outro, actions, detail)
    return when (code) {
        "ms_imap_disabled_personal" -> info(
            AccountErrorKind.IMAP_OFF_PERSONAL, tr("IMAP 켜기"),
            tr("Outlook.com이 메일 앱을 차단하고 있습니다"),
            tr("Microsoft 로그인은 되었지만 이 사서함의 IMAP이 꺼져 있습니다. 켜는 방법:"),
            listOf(AccountErrorAction.OPEN_OUTLOOK, AccountErrorAction.RETRY),
            steps = listOf(
                tr("Outlook.com을 열고 로그인합니다."),
                tr("설정 > 메일 > 전달 및 IMAP으로 이동합니다."),
                tr("'디바이스 및 앱에서 IMAP 사용 허용'을 켠 다음 저장을 선택합니다.")
            ),
            outro = tr("그런 다음 여기로 돌아와 다시 시도를 선택하세요.")
        )
        "ms_imap_disabled_work" -> info(
            AccountErrorKind.IMAP_OFF_WORK, tr("IMAP 꺼짐"),
            tr("이 사서함의 IMAP이 꺼져 있습니다"),
            tr("Microsoft 로그인은 되었지만 조직에서 {1}의 IMAP을 꺼 두었습니다. IT 관리자에게 켜 달라고 요청한 다음 다시 시도를 선택하세요.", email),
            listOf(AccountErrorAction.RETRY)
        )
        "oauth_reauth" -> info(
            AccountErrorKind.SIGN_IN, tr("다시 로그인"),
            if (provider == "google") tr("Google에 다시 로그인하세요") else tr("Microsoft에 다시 로그인하세요"),
            tr("MailFlow가 이 계정에 저장한 로그인이 더 이상 작동하지 않습니다. 비밀번호를 바꾼 뒤, 오래 사용하지 않은 뒤, 또는 계정 설정에서 접근 권한을 제거한 뒤에 이런 일이 생깁니다."),
            if (signInProvider) listOf(AccountErrorAction.SIGN_IN) else listOf(AccountErrorAction.RETRY)
        )
        "oauth_app_config" -> info(
            AccountErrorKind.APP_CONFIG, tr("연결할 수 없음"),
            tr("이 계정의 로그인이 올바르게 설정되지 않았습니다"),
            if (isAdmin)
                tr("메일 제공업체가 MailFlow의 로그인 앱을 거부했습니다. 이메일 제공업체에서 앱 설정을 확인하세요. 아래 세부 정보에 제공업체의 응답이 있습니다.")
            else
                tr("메일 제공업체가 MailFlow의 로그인 앱을 거부했습니다. 관리자에게 로그인 설정을 확인해 달라고 요청하세요."),
            listOf(AccountErrorAction.RETRY, AccountErrorAction.ADMIN)
        )
        "auth_failed" -> info(
            AccountErrorKind.AUTH_FAILED, tr("연결할 수 없음"),
            tr("서버가 비밀번호를 거부했습니다"),
            tr("메일 서버가 이 계정의 사용자 이름이나 비밀번호를 받아들이지 않았습니다. 비밀번호를 바꿨거나 앱 비밀번호를 사용한다면 계정 편집에서 업데이트하세요."),
            listOf(AccountErrorAction.EDIT, AccountErrorAction.RETRY)
        )
        else -> info(
            AccountErrorKind.CONNECTION, tr("연결할 수 없음"),
            tr("MailFlow가 이 계정에 연결할 수 없습니다"),
            tr("MailFlow가 계속 자동으로 시도합니다. 아래 세부 정보에 서버의 응답이 있습니다."),
            listOf(AccountErrorAction.RETRY)
        )
    }
}

internal fun accountNeedsSignIn(account: JSONObject): Boolean =
    describeAccountError(account)?.actions?.contains(AccountErrorAction.SIGN_IN) == true

internal data class SignInNotice(val message: String, val failed: Boolean)

internal fun signInResultNotice(result: JSONObject?, provider: String, isAdmin: Boolean = false): SignInNotice? {
    val connection = result?.str("connection").orEmpty()
    if (connection.isEmpty()) return null
    val email = result?.str("email").orEmpty()
    return when (connection) {
        "connected" -> SignInNotice(tr("{1}이(가) 연결되었습니다. 메일을 동기화하는 중입니다.", email), false)
        "connecting" -> SignInNotice(tr("{1}(으)로 로그인했습니다. MailFlow가 아직 연결 중이며 계속 자동으로 시도합니다. 준비되면 계정 목록에 표시됩니다.", email), false)
        else -> {
            val info = describeAccountError(json(
                "oauth_provider" to result?.str("provider").orEmpty().ifBlank { provider },
                "email_address" to email,
                "sync_error" to result?.str("error").orEmpty().ifBlank { "error" },
                "sync_error_code" to result?.str("code").orEmpty()
            ), isAdmin)
            SignInNotice(
                if (info == null) tr("로그인하지 못했습니다")
                else if (info.body.isBlank()) info.title else "${info.title}\n${info.body}",
                true
            )
        }
    }
}

private val emailLikePattern = Regex("""^[^\s@<>"]+@[^\s@<>"]+\.[^\s@<>"]+$""")
internal fun trustedWrongAccount(result: JSONObject?, repairStarted: Boolean): Pair<String, String>? {
    if (!repairStarted) return null
    val value = result ?: return null
    if (value.str("error") != "wrong_account") return null
    val signedInAs = value.str("signedInAs")
    val expected = value.str("expected")
    val valid = { item: String -> item.isNotEmpty() && item.length <= 320 && emailLikePattern.matches(item) }
    return if (valid(signedInAs) && valid(expected)) signedInAs to expected else null
}

internal fun wrongAccountText(signedInAs: String, expected: String): String =
    tr("{1}이(가) 아니라 {2}(으)로 로그인했습니다. 이 계정을 고치려면 {1}(으)로 로그인하세요.", expected, signedInAs)
