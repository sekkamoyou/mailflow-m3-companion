package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

internal const val M3_APPEARANCE_DEVICE = "mobile"
internal const val M3_APPEARANCE_DEFAULT_CUSTOM = "#6750a4"
internal val M3_APPEARANCE_THEMES = setOf("system", "light", "dark")
internal val M3_APPEARANCE_PALETTES = setOf("purple", "blue", "teal", "green", "orange", "rose")
private val M3_APPEARANCE_FIELDS = setOf("theme", "colorPalette", "customColor", "displayName")

internal data class M3AppearanceIdentity(
    val origin: String,
    val userId: String,
    val device: String = M3_APPEARANCE_DEVICE
) {
    val valid: Boolean get() = origin.isNotBlank() && userId.isNotBlank() && device in setOf("mobile", "desktop")
    val persistent: Boolean get() = valid && origin !in setOf("demo", "unknown")
}

internal data class M3AppearanceStored(
    val config: JSONObject,
    val pending: List<JSONObject>
)

internal fun normalizeAppearanceTheme(value: String?): String =
    value?.trim()?.takeIf { it in M3_APPEARANCE_THEMES } ?: "system"

internal fun normalizeAppearancePalette(value: String?): String {
    value?.let { normalizeHexColor(it) }?.let { return it }
    val trimmed = value?.trim()
    return if (trimmed != null && trimmed in M3_APPEARANCE_PALETTES) trimmed else "purple"
}

internal fun normalizeAppearanceCustomColor(value: String?): String =
    value?.let { normalizeHexColor(it) } ?: M3_APPEARANCE_DEFAULT_CUSTOM

// Mirrors AppearanceSyncSettings.jsx and the server's displayName validation.
internal fun validAppearanceDisplayName(name: String): Boolean {
    if (name.codePointCount(0, name.length) > 60) return false
    var index = 0
    while (index < name.length) {
        val codePoint = name.codePointAt(index)
        if (codePoint < 32 || codePoint in 127..159) return false
        if (codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069) return false
        index += Character.charCount(codePoint)
    }
    return true
}

internal fun defaultAppearanceProfile(): JSONObject = json(
    "theme" to "system",
    "colorPalette" to "purple",
    "customColor" to M3_APPEARANCE_DEFAULT_CUSTOM,
    "displayName" to ""
)

internal fun defaultAppearanceConfig(): JSONObject = json(
    "mode" to "shared",
    "shared" to defaultAppearanceProfile(),
    "revision" to 0
)

internal fun appearanceMode(config: JSONObject?): String =
    config?.str("mode")?.takeIf { it in setOf("shared", "separate") } ?: "shared"

internal fun deepCopyObject(source: JSONObject): JSONObject = JSONObject(source.toString())

internal fun appearanceProfile(
    config: JSONObject?,
    device: String = M3_APPEARANCE_DEVICE
): JSONObject {
    val separate = appearanceMode(config) == "separate"
    val raw = config?.optJSONObject(if (separate) device else "shared")
    val palette = normalizeAppearancePalette(raw?.str("colorPalette"))
    val storedCustom = raw?.str("customColor")?.let { normalizeHexColor(it) }
    val custom = storedCustom ?: if (palette.startsWith("#")) palette else M3_APPEARANCE_DEFAULT_CUSTOM
    return json(
        "theme" to normalizeAppearanceTheme(raw?.str("theme")),
        "colorPalette" to palette,
        "customColor" to custom,
        "displayName" to raw?.str("displayName").orEmpty()
    )
}

internal fun sanitizeAppearanceChanges(changes: JSONObject?): JSONObject? {
    if (changes == null || changes.length() == 0) return null
    val clean = JSONObject()
    changes.keys().forEach { key ->
        if (key !in M3_APPEARANCE_FIELDS) return@forEach
        val value = changes.opt(key)
        when (key) {
            "theme" -> if (value is String && value.trim() in M3_APPEARANCE_THEMES) {
                clean.put(key, value.trim())
            }
            "colorPalette" -> if (value is String) {
                val raw = value.trim()
                if (raw in M3_APPEARANCE_PALETTES || normalizeHexColor(raw) != null) {
                    clean.put(key, normalizeAppearancePalette(raw))
                }
            }
            "customColor" -> if (value is String) {
                normalizeHexColor(value)?.let { clean.put(key, it) }
            }
            "displayName" -> if (value is String && validAppearanceDisplayName(value)) {
                clean.put(key, value.trim())
            }
        }
    }
    return clean.takeIf { it.length() > 0 }
}

internal fun sanitizeAppearanceOperation(
    operation: JSONObject?,
    device: String = M3_APPEARANCE_DEVICE
): JSONObject? {
    if (operation == null) return null
    val clean = JSONObject()
    if (operation.has("mode")) {
        val mode = operation.optString("mode")
        if (mode !in setOf("shared", "separate")) return null
        clean.put("mode", mode)
    }
    if (operation.has("changes")) {
        val target = operation.optString("target")
        if (target != "shared" && target != device) return null
        val changes = sanitizeAppearanceChanges(operation.optJSONObject("changes")) ?: return null
        clean.put("target", target).put("changes", changes)
    }
    return clean.takeIf { it.length() > 0 }
}

internal fun appearanceOperationPayload(
    identity: M3AppearanceIdentity,
    operation: JSONObject
): JSONObject? {
    val clean = sanitizeAppearanceOperation(operation, identity.device) ?: return null
    clean.put("ownerId", identity.userId).put("device", identity.device)
    return clean
}

internal fun appearanceTargetProfile(
    config: JSONObject?,
    target: String,
    device: String = M3_APPEARANCE_DEVICE
): JSONObject {
    val result = defaultAppearanceProfile()
    fun merge(profile: JSONObject?) {
        if (profile == null) return
        if (profile.has("theme")) result.put("theme", normalizeAppearanceTheme(profile.str("theme")))
        if (profile.has("colorPalette")) result.put("colorPalette", normalizeAppearancePalette(profile.str("colorPalette")))
        if (profile.has("customColor")) {
            normalizeHexColor(profile.str("customColor"))?.let { result.put("customColor", it) }
        }
        if (profile.has("displayName")) result.put("displayName", profile.str("displayName"))
    }
    merge(config?.optJSONObject("shared"))
    if (target != "shared") merge(config?.optJSONObject(target))
    return result
}

internal fun appearanceOverlay(
    config: JSONObject?,
    operation: JSONObject,
    device: String = M3_APPEARANCE_DEVICE
): JSONObject {
    val next = if (config == null) defaultAppearanceConfig() else deepCopyObject(config)
    val mode = operation.str("mode")
    if (mode == "shared" || mode == "separate") {
        val current = appearanceMode(next)
        if (mode == "separate" && current != "separate") {
            val shared = next.optJSONObject("shared") ?: defaultAppearanceProfile()
            if (next.optJSONObject("mobile") == null) next.put("mobile", deepCopyObject(shared))
            if (next.optJSONObject("desktop") == null) next.put("desktop", deepCopyObject(shared))
        } else if (mode == "shared" && current == "separate") {
            val source = next.optJSONObject(device) ?: next.optJSONObject("shared") ?: defaultAppearanceProfile()
            next.put("shared", deepCopyObject(source))
        }
        next.put("mode", mode)
    }
    val changes = operation.optJSONObject("changes")
    val target = operation.str("target")
    if (changes != null && (target == "shared" || target == device)) {
        val clean = sanitizeAppearanceChanges(changes)
        if (clean != null) {
            val merged = JSONObject()
            fun mergeInto(profile: JSONObject?) {
                if (profile == null) return
                profile.keys().forEach { key ->
                    if (key in M3_APPEARANCE_FIELDS) merged.put(key, profile.get(key))
                }
            }
            mergeInto(next.optJSONObject("shared"))
            if (target != "shared") mergeInto(next.optJSONObject(target))
            clean.keys().forEach { key -> merged.put(key, clean.get(key)) }
            next.put(target, merged)
        }
    }
    return next
}

internal fun appearanceOverlayAll(
    config: JSONObject?,
    operations: List<JSONObject>,
    device: String = M3_APPEARANCE_DEVICE
): JSONObject {
    var next = if (config == null) defaultAppearanceConfig() else deepCopyObject(config)
    operations.forEach { operation ->
        val clean = sanitizeAppearanceOperation(operation, device)
        if (clean != null) next = appearanceOverlay(next, clean, device)
    }
    return next
}

internal fun appearanceServerRevision(config: JSONObject?): Int =
    config?.optInt("revision", 0) ?: 0

internal fun m3AppearanceStoreKey(identity: M3AppearanceIdentity): String {
    val bytes = "${identity.origin}\u0000${identity.userId}\u0000${identity.device}".toByteArray(Charsets.UTF_8)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val builder = StringBuilder("m3-appearance-")
    digest.forEach { byte ->
        builder.append(String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF))
    }
    return builder.toString()
}

internal fun encodeM3AppearanceStored(
    identity: M3AppearanceIdentity,
    stored: M3AppearanceStored
): JSONObject {
    val pending = JSONArray()
    stored.pending.forEach { pending.put(deepCopyObject(it)) }
    return json(
        "origin" to identity.origin,
        "userId" to identity.userId,
        "device" to identity.device,
        "config" to deepCopyObject(stored.config),
        "pending" to pending
    )
}

internal fun decodeM3AppearanceStored(
    identity: M3AppearanceIdentity,
    raw: JSONObject
): M3AppearanceStored? {
    if (raw.str("origin") != identity.origin || raw.str("userId") != identity.userId ||
        raw.str("device") != identity.device) return null
    val config = raw.optJSONObject("config") ?: return null
    if (appearanceMode(config) != config.str("mode").ifBlank { "shared" }) return null
    val pending = raw.optJSONArray("pending")?.objects().orEmpty()
        .mapNotNull { sanitizeAppearanceOperation(it, identity.device) }
    return M3AppearanceStored(deepCopyObject(config), pending)
}
