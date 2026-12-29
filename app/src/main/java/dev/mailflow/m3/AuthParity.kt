package dev.mailflow.m3

import java.net.URI
import kotlin.math.roundToInt

internal val tokenReadScope = "read"
internal val tokenDependentScopes = setOf("organize", "draft", "attachments")
internal val tokenScopes get() = linkedMapOf(
    "read" to tr("메일 읽기"), "organize" to tr("메일 정리"), "draft" to tr("임시 메일 작성"),
    "attachments" to tr("첨부 파일 다운로드")
)

// Organize, draft and attachments find messages through read, so read comes along and stays on.
internal fun defaultTokenScopes(): Set<String> = setOf(tokenReadScope)

internal fun toggleTokenScope(current: Set<String>, scope: String, enabled: Boolean): Set<String> {
    if (scope !in tokenScopes.keys) return current
    if (scope == tokenReadScope) {
        if (!enabled && current.any { it in tokenDependentScopes }) return current
        return if (enabled) current + scope else current - scope
    }
    val next = if (enabled) current + scope else current - scope
    return if (next.any { it in tokenDependentScopes }) next + tokenReadScope else next
}

// Prefer the longest offered expiry as the web form does, with 30 days for SSO-only accounts.
internal fun defaultTokenExpiry(choices: List<Int>): Int? = when {
    90 in choices -> 90
    30 in choices -> 30
    else -> choices.firstOrNull()
}

internal fun sessionDayOptions(defaultDays: Int): Map<String, String> = linkedMapOf<String, String>().apply {
    put("0", if (defaultDays > 0) tr("기본값 ({1}일)", defaultDays) else tr("서버 기본값"))
    listOf(7, 14, 30, 60, 90).forEach { put(it.toString(), tr("{1}일", it)) }
}

// The provider end-session URL can carry an id_token_hint, so only a direct HTTPS URL is opened.
internal fun oidcLogoutUrl(raw: String?): String? {
    val value = raw?.trim()?.takeIf {
        it.isNotEmpty() && it.length <= 32_768 && it.none { c -> c.isISOControl() }
    } ?: return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank() ||
        uri.userInfo != null || uri.port == 0) return null
    return value
}

// Keep the original aspect ratio, scaling the longer side down to 256px at most.
internal fun avatarSize(width: Int, height: Int, max: Int = 256): Pair<Int, Int> {
    require(width > 0 && height > 0 && max > 0)
    val scale = minOf(max.toDouble() / width, max.toDouble() / height, 1.0)
    val w = (width * scale).roundToInt().coerceAtLeast(1)
    val h = (height * scale).roundToInt().coerceAtLeast(1)
    return w to h
}
