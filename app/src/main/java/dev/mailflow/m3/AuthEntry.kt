package dev.mailflow.m3

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URLDecoder

// Invitation / password-reset entry points (AU-007, AU-015).
//
// A link is only a candidate: its origin is shown to the user, never written into the server
// field. authToken/validateInvite still do the origin-aware validation on confirmation.
// AuthEntryLink.toString() intentionally omits the URL/token so logging it cannot leak a secret.

internal data class AuthEntryLink(
    val type: AuthLink,
    val origin: String,
    val link: String
) {
    override fun toString(): String = "AuthEntryLink(type=$type, origin=$origin)"
}

internal sealed interface AuthDeepLinkResult {
    data object NotAuth : AuthDeepLinkResult
    data object Malformed : AuthDeepLinkResult
    data class Entry(val entry: AuthEntryLink) : AuthDeepLinkResult
}

internal sealed interface AuthShareResult {
    data object Ordinary : AuthShareResult
    data class Entry(val entry: AuthEntryLink) : AuthShareResult
    data class Rejected(val problem: AuthShareProblem) : AuthShareResult
}

internal enum class AuthShareProblem { MULTIPLE, MALFORMED, TOKEN }

private const val AUTH_ENTRY_MAX = 4096
private const val AUTH_DEEP_LINK_MAX = 8192
private val shareUrlCandidate = Regex("""(?i)https?://[^\s<>"']+|dev\.mailflow\.m3:(?://auth|/auth)\?[^\s<>"']+""")
private val shareTokenInText = Regex("""(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])""")
private val trailingPunctuation = ".,;:!?)]}>'\""
private val defaultScheme = "dev.mailflow.m3"

private fun originOf(url: okhttp3.HttpUrl): String =
    url.newBuilder().query(null).fragment(null).encodedPath("/").build().toString().removeSuffix("/")

internal fun parseAuthEntryLink(input: String, expectedOrigin: String? = null): AuthEntryLink? {
    val raw = input.trim()
    if (raw.length !in 1..AUTH_ENTRY_MAX || raw.any { it.isWhitespace() || it.isISOControl() } || '\\' in raw) {
        return null
    }
    if (!raw.startsWith("https://", ignoreCase = true)) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return null
    val origin = originOf(url)
    if (expectedOrigin != null && origin != expectedOrigin) return null
    for (type in listOf(AuthLink.INVITE, AuthLink.RESET)) {
        if (runCatching { authToken(origin, raw, type) }.isSuccess) return AuthEntryLink(type, origin, raw)
    }
    return null
}

private fun looksLikeAuthDeepLink(raw: String): Boolean {
    val rest = raw.substringAfter(':', "").take(128)
    val location = rest.substringBefore('?').substringBefore('#')
    return location.equals("//auth", ignoreCase = true) || location.equals("/auth", ignoreCase = true) ||
        location.startsWith("//auth/", ignoreCase = true) || location.startsWith("/auth/", ignoreCase = true)
}

private fun schemeOf(raw: String): String = raw.substringBefore(':', "")

internal fun parseAuthEntryDeepLink(raw: String?): AuthDeepLinkResult {
    if (raw == null || raw.isEmpty()) return AuthDeepLinkResult.NotAuth
    val hinted = schemeOf(raw).equals(defaultScheme, ignoreCase = true) && looksLikeAuthDeepLink(raw)
    if (raw.length > AUTH_DEEP_LINK_MAX || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) {
        return if (hinted) AuthDeepLinkResult.Malformed else AuthDeepLinkResult.NotAuth
    }
    val uri = runCatching { URI(raw) }.getOrNull()
        ?: return if (hinted) AuthDeepLinkResult.Malformed else AuthDeepLinkResult.NotAuth
    if (!uri.scheme.equals(defaultScheme, ignoreCase = true)) return AuthDeepLinkResult.NotAuth
    val host = uri.host
    val path = uri.path.orEmpty()
    val underAuth = host.equals("auth", ignoreCase = true) || path == "/auth" || path.startsWith("/auth/")
    if (!underAuth) return AuthDeepLinkResult.NotAuth
    if (uri.userInfo != null || uri.port != -1 || uri.fragment != null) return AuthDeepLinkResult.Malformed
    val exactLocation = (host == null && path == "/auth") ||
        (host.equals("auth", ignoreCase = true) && path.isEmpty())
    if (!exactLocation) return AuthDeepLinkResult.Malformed
    val query = uri.rawQuery ?: return AuthDeepLinkResult.Malformed
    val pairs = query.split('&')
    if (pairs.size != 1) return AuthDeepLinkResult.Malformed
    val pair = pairs[0]
    if ('=' !in pair) return AuthDeepLinkResult.Malformed
    if (pair.substringBefore('=') != "url") return AuthDeepLinkResult.Malformed
    val encoded = pair.substringAfter('=')
    if (encoded.isEmpty()) return AuthDeepLinkResult.Malformed
    val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull() ?: return AuthDeepLinkResult.Malformed
    if (decoded.length !in 1..AUTH_ENTRY_MAX || decoded.any { it.isISOControl() }) return AuthDeepLinkResult.Malformed
    val entry = parseAuthEntryLink(decoded) ?: return AuthDeepLinkResult.Malformed
    return AuthDeepLinkResult.Entry(entry)
}

private fun trimCandidate(raw: String): String {
    var end = raw.length
    while (end > 0 && raw[end - 1] in trailingPunctuation) end--
    return raw.substring(0, end)
}

private fun hasAuthQuery(raw: String): Boolean {
    val query = raw.substringAfter('?', "").substringBefore('#')
    if (query.isEmpty()) return false
    return query.split('&').any { part ->
        val rawKey = part.substringBefore('=')
        val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey).lowercase()
        key == "invite" || key == "reset_token"
    }
}

internal fun classifyAuthShareText(text: String): AuthShareResult {
    val input = text.trim()
    if (input.isEmpty()) return AuthShareResult.Ordinary
    if (input.length > 2_000_000) return AuthShareResult.Ordinary
    val candidates = shareUrlCandidate.findAll(input).map { trimCandidate(it.value) }.filter { it.isNotEmpty() }.toList()
    if (candidates.isEmpty()) {
        if (Regex("""(?i)(?:^|[\s?&])(?:invite|reset_token)=""").containsMatchIn(input)) {
            return AuthShareResult.Rejected(AuthShareProblem.MALFORMED)
        }
        if (shareTokenInText.containsMatchIn(input)) return AuthShareResult.Rejected(AuthShareProblem.TOKEN)
        return AuthShareResult.Ordinary
    }
    val authCandidates = mutableListOf<AuthEntryLink>()
    var malformed = false
    for (candidate in candidates) {
        if (candidate.startsWith(defaultScheme, ignoreCase = true)) {
            when (val parsed = parseAuthEntryDeepLink(candidate)) {
                is AuthDeepLinkResult.Entry -> authCandidates += parsed.entry
                AuthDeepLinkResult.Malformed -> malformed = true
                AuthDeepLinkResult.NotAuth -> malformed = true
            }
        } else if (hasAuthQuery(candidate) || parseAuthEntryLink(candidate) != null) {
            val parsed = parseAuthEntryLink(candidate)
            if (parsed == null) malformed = true else authCandidates += parsed
        }
    }
    if (authCandidates.isEmpty() && !malformed) return AuthShareResult.Ordinary
    if (candidates.size > 1 || authCandidates.size > 1) return AuthShareResult.Rejected(AuthShareProblem.MULTIPLE)
    val entry = authCandidates.singleOrNull()
    return if (entry != null) AuthShareResult.Entry(entry) else AuthShareResult.Rejected(AuthShareProblem.MALFORMED)
}
