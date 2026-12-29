package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import org.json.JSONObject

internal interface M3AppearanceStore {
    fun load(identity: M3AppearanceIdentity): M3AppearanceStored?
    fun save(identity: M3AppearanceIdentity, stored: M3AppearanceStored)
}

// One preferences file holds a separate entry per server+user+device. Only appearance values and
// failed operations are written here; no session cookie or mail content is ever stored.
internal class M3AppearancePrefsStore(
    private val prefs: SharedPreferences
) : M3AppearanceStore {
    override fun load(identity: M3AppearanceIdentity): M3AppearanceStored? {
        if (!identity.persistent) return null
        val raw = prefs.getString(m3AppearanceStoreKey(identity), null) ?: return null
        return runCatching {
            decodeM3AppearanceStored(identity, JSONObject(raw))
        }.getOrNull()
    }

    override fun save(identity: M3AppearanceIdentity, stored: M3AppearanceStored) {
        if (!identity.persistent) return
        val encoded = encodeM3AppearanceStored(identity, stored).toString()
        prefs.edit { putString(m3AppearanceStoreKey(identity), encoded) }
    }

    companion object {
        internal const val PREFS_NAME = "m3_appearance"

        fun from(context: Context): M3AppearancePrefsStore =
            M3AppearancePrefsStore(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }
}

internal class M3AppearanceMemoryStore : M3AppearanceStore {
    private val entries = mutableMapOf<String, String>()

    override fun load(identity: M3AppearanceIdentity): M3AppearanceStored? {
        if (!identity.valid) return null
        val raw = entries[m3AppearanceStoreKey(identity)] ?: return null
        return runCatching {
            decodeM3AppearanceStored(identity, JSONObject(raw))
        }.getOrNull()
    }

    override fun save(identity: M3AppearanceIdentity, stored: M3AppearanceStored) {
        if (!identity.valid) return
        entries[m3AppearanceStoreKey(identity)] = encodeM3AppearanceStored(identity, stored).toString()
    }
}
