package dev.mailflow.m3

import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import org.json.JSONObject

internal const val DEVICE_WALLPAPER_KEY = "wallpaper"

internal fun uiScalePresets(): List<Int> = uiScaleValues

// Web stores fontSize as a string preference; accept both strings and numbers.
internal fun uiScalePercentFromPrefs(prefs: JSONObject?): Int {
    val raw = when (val value = prefs?.opt("fontSize")) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    } ?: return 100
    return uiScalePercent(raw)
}

// Scale the whole UI via density, but leave the system font scale as the single font factor.
// Do not multiply fontScale by the UI scale again: sp would otherwise scale twice.
internal fun scaledDensityValues(baseDensity: Float, baseFontScale: Float, percent: Int): Pair<Float, Float> {
    val factor = uiScalePercent(percent) / 100f
    return (baseDensity.coerceAtLeast(0.1f) * factor) to baseFontScale.coerceAtLeast(0.1f)
}

// The device wallpaper is an explicit opt-in: saved mobile/shared palettes win by default.
internal fun deviceWallpaperOptIn(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(DEVICE_WALLPAPER_KEY, false)

internal fun saveDeviceWallpaperOptIn(prefs: SharedPreferences, enabled: Boolean) {
    prefs.edit { putBoolean(DEVICE_WALLPAPER_KEY, enabled) }
}

internal fun deviceWallpaperActive(optIn: Boolean, sdk: Int = Build.VERSION.SDK_INT): Boolean =
    optIn && sdk >= 31

internal fun paletteSeedColor(palette: String): Long? {
    val value = palette.trim()
    if (!Regex("#[0-9a-fA-F]{6}").matches(value)) return null
    return 0xff000000L or value.removePrefix("#").toLong(16)
}
