package dev.mailflow.m3

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Base64OutputStream
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The lock-draft stash token is the only thing persisted on the device. The composer snapshot
// itself stays encrypted on the server and is fetched once, after the PIN unlock succeeds.
// The record is scope-bound to origin + user + a hash of the session cookie.
internal class LockDraftStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lock-draft", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val alias = "mailflow.lockdraft"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    private fun encrypt(record: JSONObject): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(
            cipher.iv + cipher.doFinal(record.toString().toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP
        )
    }

    private fun decrypt(): JSONObject? {
        val raw = prefs.getString("record", null) ?: return null
        return try {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            if (bytes.size <= 12) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        } catch (_: Exception) {
            prefs.edit { remove("record") }
            null
        }
    }

    fun save(owner: String, token: String) {
        if (owner.isBlank() || !LOCK_DRAFT_TOKEN_RE.matches(token)) return
        runCatching {
            val encoded = encrypt(json("owner" to owner, "token" to token))
            check(prefs.edit().putString("record", encoded).commit())
        }.onFailure {
            prefs.edit(commit = true) { remove("record") }
        }
    }

    fun read(owner: String?): String? {
        if (owner.isNullOrBlank()) return null
        val record = decrypt() ?: return null
        val token = record.str("token")
        if (record.str("owner") != owner || !LOCK_DRAFT_TOKEN_RE.matches(token)) {
            prefs.edit { remove("record") }
            return null
        }
        return token
    }

    fun clear() {
        prefs.edit { remove("record") }
    }
}

internal suspend fun readLockDraftUri(resolver: ContentResolver, uri: Uri, limit: Int): String? =
    withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext null
        try {
            val bytes = ByteArrayOutputStream()
            resolver.openInputStream(uri)?.use { input ->
                Base64OutputStream(bytes, Base64.NO_WRAP).use { encoder ->
                    val limited = object : OutputStream() {
                        private var total = 0

                        override fun write(b: Int) {
                            if (total + 1 > limit) throw IOException("attachment too large")
                            total++
                            encoder.write(b)
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (len < 0 || total + len > limit) throw IOException("attachment too large")
                            total += len
                            encoder.write(b, off, len)
                        }
                    }
                    input.copyTo(limited)
                    limited.flush()
                }
            } ?: return@withContext null
            val encoded = bytes.toString("US-ASCII")
            if (encoded.isEmpty()) null else encoded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
