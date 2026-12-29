package dev.mailflow.m3

import org.json.JSONObject

// AU: settings search entries that open a nested Profile screen page directly.
// The same demo/hasPassword rules as the settings index are enforced again here.
internal fun profileEntryPage(entry: String, demo: Boolean, hasPassword: Boolean): ProfilePage? {
    if (demo) return null
    return when (entry) {
        "profile-edit" -> ProfilePage.DETAILS
        "profile-password" -> if (hasPassword) ProfilePage.PASSWORD else null
        "profile-recovery" -> ProfilePage.RECOVERY
        "profile-2fa" -> ProfilePage.TWO_FACTOR
        "profile-identities" -> ProfilePage.IDENTITIES
        "profile-tokens" -> ProfilePage.TOKENS
        else -> null
    }
}

// The recovery address is sent as null when cleared and with the requested confirmation.
internal fun recoveryEmailPayload(email: String, reauth: String, confirmation: String): JSONObject =
    identityConfirmation(reauth, confirmation).put("email", email.trim().ifEmpty { JSONObject.NULL })

// Recovery email changes need a changed address plus the confirmation the server asked for.
internal fun recoveryChangeReady(reauth: String, emailChanged: Boolean, confirmation: String): Boolean =
    emailChanged && when (reauth) {
        "password" -> confirmation.isNotEmpty()
        "totp" -> confirmation.matches(Regex("[0-9]{6}"))
        else -> false
    }

// Mirrors the server's checks in tokenRequest and the web create button's disabled state so a
// one-time code or password is not spent on an incomplete form.
internal fun tokenFormReady(
    policy: JSONObject,
    name: String,
    scopes: Set<String>,
    days: Int,
    auth: String
): Boolean {
    if (!policy.optBoolean("enabled")) return false
    if (name.any { it.isISOControl() }) return false
    val trimmed = name.trim()
    if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > 60) return false
    if (scopes.isEmpty() || !tokenScopes.keys.containsAll(scopes)) return false
    if (scopes.any { it in tokenDependentScopes } && tokenReadScope !in scopes) return false
    val allowed = policy.optJSONArray("expiryChoices") ?: return false
    val choices = (0 until allowed.length()).mapNotNull { runCatching { allowed.getInt(it) }.getOrNull() }
    if (days !in choices) return false
    return when (policy.str("reauth")) {
        "password" -> auth.isNotEmpty()
        "totp" -> auth.matches(Regex("[0-9]{6}"))
        else -> false
    }
}

internal fun passwordChangeErrorText(error: ApiError): String? = when {
    error.details.str("code") == "wrong_password" -> tr("비밀번호가 올바르지 않습니다. 다시 시도하세요.")
    error.status == 429 -> tr("너무 많은 시도가 있었습니다. 잠시 후 다시 시도하세요.")
    else -> null
}

// The sent-to hint is false when the login response says the first code could not be sent.
internal fun emailOtpSentDescription(hint: String, failed: Boolean): String? =
    if (hint.isBlank() || failed) null else tr("인증 코드가 {1}(으)로 전송되었습니다.", hint)

// A token revoked in another tab answers 404; its absence is the requested end state.
internal fun tokenRevokeGone(error: ApiError): Boolean = error.status == 404
