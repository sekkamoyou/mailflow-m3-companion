package dev.mailflow.m3

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface AiHistoryStore {
    fun load(): List<AiRecord>
    fun save(records: List<AiRecord>)
}

internal fun encodeAiRecords(records: List<AiRecord>): String {
    val array = JSONArray()
    for (record in records) {
        val item = JSONObject()
        item.put("messageId", record.messageId)
        item.put("actionId", record.actionId)
        item.put("title", record.title)
        item.put("result", record.result)
        item.put("clipped", record.clipped)
        item.put("shown", record.shown)
        item.put("total", record.total)
        item.put("createdAt", record.createdAt)
        if (record.instruction.isNotEmpty()) item.put("instruction", record.instruction)
        array.put(item)
    }
    return array.toString()
}

internal fun decodeAiRecords(raw: String?): List<AiRecord> {
    if (raw.isNullOrBlank()) return emptyList()
    val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    val records = mutableListOf<AiRecord>()
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        val result = item.optString("result")
        if (result.isBlank()) continue
        records += AiRecord(
            messageId = item.optString("messageId"),
            actionId = item.optString("actionId"),
            title = item.optString("title"),
            result = result,
            clipped = item.optBoolean("clipped"),
            shown = item.optInt("shown"),
            total = item.optInt("total"),
            createdAt = item.optLong("createdAt"),
            instruction = item.optString("instruction")
        )
    }
    return normalizeAiRecords(records)
}

private fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

// Encrypted at rest with an Android Keystore key and bound to the server+user owner as AAD.
// Only this app can decrypt it, and a blob copied to another user's slot fails authentication.
internal class EncryptedAiHistoryStore(context: Context, private val ownerKey: String) : AiHistoryStore {
    private val prefs = context.applicationContext.getSharedPreferences("mailflow_ai", Context.MODE_PRIVATE)
    private val slot = sha256Hex(ownerKey)

    private fun key(): SecretKey {
        val alias = "mailflow.ai.history"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    private fun encrypt(payload: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(ownerKey.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(raw: String): String? {
        return try {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            if (bytes.size <= 12) null
            else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
                cipher.updateAAD(ownerKey.toByteArray(Charsets.UTF_8))
                String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            // A transient Keystore failure must not erase the encrypted copy.
            null
        }
    }

    override fun load(): List<AiRecord> {
        val raw = prefs.getString(slot, null) ?: return emptyList()
        val payload = decrypt(raw) ?: return emptyList()
        return decodeAiRecords(payload)
    }

    override fun save(records: List<AiRecord>) {
        if (records.isEmpty()) {
            // Explicit durable deletion: remove the encrypted slot synchronously.
            prefs.edit(commit = true) { remove(slot) }
            return
        }
        val encrypted = runCatching { encrypt(encodeAiRecords(records)) }.getOrNull() ?: return
        prefs.edit { putString(slot, encrypted) }
    }
}

@Composable
internal fun rememberAttachedAiHistory(mail: Mailbox): AiHistory {
    val context = LocalContext.current.applicationContext
    val owner = mail.aiHistoryOwner()
    val history = remember(mail, owner, context) { mail.aiHistory }
    DisposableEffect(history, owner, context) {
        if (owner != null) history.attach(EncryptedAiHistoryStore(context, owner), owner)
        onDispose { }
    }
    return history
}
