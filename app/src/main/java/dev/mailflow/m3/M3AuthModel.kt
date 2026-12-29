package dev.mailflow.m3

internal enum class AuthPanel { NONE, FORGOT, RESET, RESET_DONE }
internal enum class AuthEnrollStep { INTRO, SCAN, VERIFY }
internal enum class AuthPasswordProblem { MISMATCH, TOO_SHORT, TOO_LONG }

internal const val AUTH_CODE_LENGTH = 6
internal const val AUTH_PIN_MIN_LENGTH = 4
internal const val AUTH_PIN_MAX_LENGTH = 6

internal fun authCodeInput(value: String): String = buildString(AUTH_CODE_LENGTH) {
    for (c in value) {
        if (c in '0'..'9') {
            append(c)
            if (length == AUTH_CODE_LENGTH) break
        }
    }
}

internal fun authCodeValid(value: String): Boolean =
    value.length == AUTH_CODE_LENGTH && value.all { it in '0'..'9' }

internal fun authPinInput(value: String): String = authCodeInput(value).take(AUTH_PIN_MAX_LENGTH)

internal fun authPinValid(value: String): Boolean =
    value.length in AUTH_PIN_MIN_LENGTH..AUTH_PIN_MAX_LENGTH && value.all { it in '0'..'9' }

internal fun authSecretValid(stage: SignIn, secret: String): Boolean = when (stage) {
    SignIn.LOGIN, SignIn.REGISTER -> secret.isNotBlank()
    SignIn.TOTP, SignIn.EMAIL, SignIn.ENROLL -> authCodeValid(secret)
    SignIn.LOCKED -> authPinValid(secret)
    SignIn.RESTORE -> true
}

// Mirrors the client checks in LoginPage.jsx submitReset and the shared server rule.
internal fun authPasswordProblem(password: String, confirmation: String): AuthPasswordProblem? = when {
    password != confirmation -> AuthPasswordProblem.MISMATCH
    password.length < 8 -> AuthPasswordProblem.TOO_SHORT
    password.toByteArray(Charsets.UTF_8).size > 72 -> AuthPasswordProblem.TOO_LONG
    else -> null
}

internal fun authPasswordProblemText(problem: AuthPasswordProblem): String = when (problem) {
    AuthPasswordProblem.MISMATCH -> tr("비밀번호가 일치하지 않습니다.")
    AuthPasswordProblem.TOO_SHORT -> tr("비밀번호는 8자 이상이어야 합니다.")
    AuthPasswordProblem.TOO_LONG -> tr("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.")
}

// The brand header follows the display name of the currently selected server only.
internal fun authBrandName(policy: AuthPolicy?, server: String): String {
    val origin = runCatching { serverOrigin(server) }.getOrNull()
    val name = policy?.takeIf { origin != null && it.origin == origin }?.displayName?.trim().orEmpty()
    return name.ifEmpty { "MailFlow M3" }
}
