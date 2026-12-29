package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The origin and session ID are authenticated together. Passwords and mail are never persisted.
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("mailflow", Context.MODE_PRIVATE)
    val lastServer get() = prefs.getString("server", "").orEmpty()
    val locked get() = prefs.getBoolean("locked", false)

    fun setLocked(value: Boolean) = prefs.edit {
        if (value) putBoolean("locked", true) else remove("locked")
    }

    private fun key(alias: String = "mailflow.session"): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    // A push endpoint is a device capability. Never persist its URL or keys in plaintext.
    internal fun sealPush(slot: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key("mailflow.push"))
        cipher.updateAAD(slot.toByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    internal fun openPush(slot: String, value: String): String? = runCatching {
        val data = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key("mailflow.push"), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(slot.toByteArray())
        String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }.getOrNull()

    private fun encrypt(record: JSONObject): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(record.toString().toByteArray()), Base64.NO_WRAP)
    }

    fun save(origin: String, cookie: String, trust: Cookie? = null) {
        val encrypted = encrypt(json("origin" to origin, "cookie" to cookie))
        val device = trust?.let { encrypt(json("origin" to origin, "device" to it.toString())) }
        prefs.edit {
            putString("server", origin)
            putString("session", encrypted)
            putString("device", device)
        }
    }

    private fun decrypt(name: String): JSONObject? {
        val raw = prefs.getString(name, null) ?: return null
        return try {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        } catch (_: Exception) {
            prefs.edit { remove(name) }
            null
        }
    }

    fun read(): Pair<String, String>? = decrypt("session")?.let { record ->
        runCatching { serverOrigin(record.getString("origin")) to record.getString("cookie") }.getOrNull()
    }

    fun trusted(origin: String): Cookie? = decrypt("device")?.takeIf { it.str("origin") == origin }
        ?.let { Cookie.parse(origin.toHttpUrl(), it.str("device")) }
        ?.takeIf { it.name == "mf_td" && it.expiresAt > System.currentTimeMillis() }

    fun clear(forgetDevice: Boolean = true) = prefs.edit {
        remove("session")
        remove("locked")
        if (forgetDevice) remove("device")
    }
}
