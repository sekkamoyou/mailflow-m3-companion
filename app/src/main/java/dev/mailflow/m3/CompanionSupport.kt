package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

// The Android companion routes arrive together with GET /api/auth/android advertising
// PKCE S256. Probe only when the user explicitly starts a browser flow, never per request.
internal enum class AndroidAuthSupport { SUPPORTED, UNSUPPORTED }

internal val browserOAuthProviders = setOf("google", "microsoft")

internal fun requireCompanionOrigin(origin: String): String {
    val normalized = serverOrigin(origin)
    require(normalized == origin) { tr("MailFlow 서버 주소를 다시 확인하세요.") }
    return normalized
}

internal fun requireBrowserOAuthProvider(provider: String): String {
    require(provider in browserOAuthProviders) { tr("지원하지 않는 계정 연결 제공자입니다.") }
    return provider
}

internal fun androidPkceUnsupportedMessage(passwordAllowed: Boolean): String = if (passwordAllowed) {
    tr("이 서버는 Android 브라우저 로그인을 지원하지 않습니다. 비밀번호로 로그인하거나 관리자에게 Android 연동을 요청하세요.")
} else {
    tr("이 서버는 Android 브라우저 로그인을 지원하지 않습니다. 비밀번호 로그인이 꺼져 있으므로 관리자에게 Android 연동을 요청하세요.")
}

internal fun androidBrowserOAuthUnsupportedMessage(provider: String): String {
    val name = when (requireBrowserOAuthProvider(provider)) {
        "google" -> "Google"
        else -> "Microsoft"
    }
    return tr("이 서버는 앱에서 {1} 계정 연결을 지원하지 않습니다. 웹 MailFlow에서 계정을 연결하거나 관리자에게 Android 연동을 요청하세요.", name)
}

internal fun androidIntegrationStatus(support: AndroidAuthSupport?): String = when (support) {
    AndroidAuthSupport.SUPPORTED -> tr("지원됨")
    AndroidAuthSupport.UNSUPPORTED -> tr("지원하지 않음")
    null -> tr("알 수 없음")
}

internal suspend fun MailApi.androidAuthSupport(origin: String? = null): AndroidAuthSupport {
    if (origin != null) requireCompanionOrigin(origin)
    val reply = try {
        request("GET", "/auth/android")
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        if (e.status == 404) return AndroidAuthSupport.UNSUPPORTED
        throw e
    }
    return if ((reply as? JSONObject)?.str("pkce") == "S256") AndroidAuthSupport.SUPPORTED
    else AndroidAuthSupport.UNSUPPORTED
}
