package dev.mailflow.m3

import org.json.JSONObject

// Web ContactsPage.jsx uses PAGE_SIZE 100 and a 300 ms search debounce.
internal const val M3_CONTACT_PAGE_SIZE = 100
internal const val M3_CONTACT_SEARCH_DEBOUNCE_MS = 300L

// Web useMobile.js treats < 840 px as mobile; desktop keeps the list and detail side by side.
internal const val M3_DIRECTORY_WIDE_MIN_DP = 840f
internal fun m3DirectoryWideLayout(widthDp: Float): Boolean = widthDp >= M3_DIRECTORY_WIDE_MIN_DP

// Same deterministic avatar palette and hash as ContactsPage.jsx avatarColor().
internal val m3ContactAvatarPalette = listOf(
    0xFF6366F1, 0xFF8B5CF6, 0xFFEC4899, 0xFFF43F5E, 0xFFF97316,
    0xFFEAB308, 0xFF22C55E, 0xFF14B8A6, 0xFF06B6D4, 0xFF3B82F6
)

internal fun m3ContactAvatarSeed(name: String, email: String): String = name.ifBlank { email }

internal fun m3ContactAvatarColor(seed: String): Long {
    var hash = 0
    for (ch in seed) hash = hash * 31 + ch.code
    val index = (hash.toUInt() % m3ContactAvatarPalette.size.toUInt()).toInt()
    return m3ContactAvatarPalette[index]
}

// Account PUT payload with the per-account categorization switch added on top of the
// existing AccountFields serializer. A categorization-only change must still produce a
// valid request instead of AccountFields' "nothing changed" error.
internal fun m3AccountPayload(
    account: JSONObject,
    form: AccountFields,
    password: String,
    smtpPassword: String,
    categorization: Boolean? = null
): JSONObject {
    val original = AccountFields(account)
    val adding = account.str("id").isEmpty()
    val data = if (form == original && password.isEmpty() && smtpPassword.isEmpty()) JSONObject()
        else form.payload(account, password, smtpPassword)
    if (!adding && categorization != null &&
        categorization != account.optBoolean("categorization_enabled")) {
        data.put("categorization_enabled", categorization)
    }
    require(data.length() > 0) { tr("변경된 내용이 없습니다.") }
    return data
}
