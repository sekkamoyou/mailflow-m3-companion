package dev.mailflow.m3

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Base64

internal enum class PushMode { AUTO, PUSH, DIRECT }
internal enum class PushState { OFF, REGISTERING, READY, FALLBACK, ERROR, DIRECT }

internal data class PushCapability(val vapid: String, val native: Boolean)

internal fun pushCapability(response: JSONObject): PushCapability? {
    val key = response.str("publicKey").trimEnd('=')
    if (!webKey(key, 65)) return null
    return PushCapability(key, response.optInt("androidPush", 0) == 1)
}

private fun webKey(key: String, size: Int): Boolean {
    if (key.length != (size * 8 + 5) / 6) return false
    val decoded = runCatching { Base64.getUrlDecoder().decode(key) }.getOrNull() ?: return false
    return decoded.size == size && (size != 65 || decoded.first() == 4.toByte()) &&
        Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == key
}

internal fun validPushUrl(raw: String, embedded: Boolean): Boolean {
    if (raw.length !in 1..2048 || raw.any { it <= ' ' || it == '\\' || it == '#' }) return false
    val url = raw.toHttpUrlOrNull() ?: return false
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        raw.substringAfter("://").substringBefore('/').contains('@')) return false
    return !embedded || (url.host == "fcm.googleapis.com" && url.port == 443 &&
        url.encodedPath.startsWith("/fcm/send/") && url.encodedPath.length > "/fcm/send/".length)
}

internal fun pushSubscription(
    url: String, key: String?, auth: String?, embedded: Boolean, native: Boolean
): JSONObject? {
    if (!validPushUrl(url, embedded) || key == null || auth == null ||
        !webKey(key, 65) || !webKey(auth, 16)) return null
    return json("endpoint" to url, "keys" to json("p256dh" to key, "auth" to auth)).apply {
        if (native) put("android", true)
    }
}

internal fun choosePushProvider(choices: Set<String>, preferred: String, embedded: String): String? = when {
    preferred.isNotEmpty() -> preferred.takeIf(choices::contains)
    embedded in choices -> embedded
    else -> choices.singleOrNull()
}

internal fun pushRoute(mode: PushMode, success: Boolean): PushState = when {
    mode == PushMode.DIRECT -> PushState.DIRECT
    success -> PushState.READY
    mode == PushMode.AUTO -> PushState.FALLBACK
    else -> PushState.ERROR
}

internal fun pushReceipt(endpoint: String, receipt: String, ids: List<String>): JSONObject {
    require(validNotificationId(receipt) && validPushUrl(endpoint, false))
    require(ids.size <= 25 && ids.distinct().size == ids.size && ids.all(::validNotificationId))
    return json("endpoint" to endpoint, "notificationId" to receipt, "messageIds" to org.json.JSONArray(ids))
}

internal fun pushRetryDelay(attempt: Int): Long? = when (attempt) {
    0 -> 2_000L
    1 -> 8_000L
    else -> null
}
