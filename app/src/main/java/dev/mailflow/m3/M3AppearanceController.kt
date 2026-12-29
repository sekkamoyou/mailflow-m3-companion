package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class M3AppearanceSaveStatus { SAVED, SAVING, PENDING, ERROR }

// Durable appearance queue tied to one server + user + mobile profile.
// - Every edit is overlaid locally and persisted before any request starts.
// - Only one PATCH is in flight; unsent same-target edits are merged.
// - Responses must contain materialAppearance; late responses from a closed/other owner are ignored.
// - Failed operations stay persisted and are retried on screen re-entry/restart or manually.
internal class M3AppearanceController(
    val identity: M3AppearanceIdentity,
    private val api: MailApi,
    private val scope: CoroutineScope,
    private val store: M3AppearanceStore,
    private val serverPrefs: () -> JSONObject = { JSONObject() },
    private val ownerValid: () -> Boolean = { true },
    private val onSaved: () -> Unit = {}
) {
    var status by mutableStateOf(M3AppearanceSaveStatus.SAVED)
        private set
    var error by mutableStateOf("")
        private set
    var appearance by mutableStateOf(Appearance())
        private set

    private var config: JSONObject = defaultAppearanceConfig()
    private val pending = mutableListOf<JSONObject>()
    private var saving = false
    private var closed = false
    private var generation = 0L
    private var sendToken = 0L
    private var readSequence = 0L
    private val persistentAllowed: Boolean get() = identity.persistent && !api.demo

    val hasPending: Boolean get() = pending.isNotEmpty()
    val isSaving: Boolean get() = saving
    val isActive: Boolean get() = !closed && identity.valid && ownerValid() && scope.isActive

    init {
        if (persistentAllowed) {
            runCatching { store.load(identity) }.getOrNull()?.let { stored ->
                config = deepCopyObject(stored.config)
                pending.clear()
                stored.pending.forEach { pending.add(deepCopyObject(it)) }
                status = if (pending.isNotEmpty()) M3AppearanceSaveStatus.PENDING else M3AppearanceSaveStatus.SAVED
            }
        }
        refreshAppearance()
    }

    private fun refreshAppearance() {
        appearance = Appearance.parse(config)
    }

    private fun persist() {
        if (!persistentAllowed) return
        runCatching {
            store.save(identity, M3AppearanceStored(
                deepCopyObject(config),
                pending.map { deepCopyObject(it) }
            ))
        }
    }

    internal fun pendingSnapshot(): List<JSONObject> = pending.map { deepCopyObject(it) }
    internal fun configSnapshot(): JSONObject = deepCopyObject(config)

    fun resume() {
        if (!isActive) return
        val prefs = runCatching { serverPrefs() }.getOrNull() ?: return
        if (prefs.length() == 0) return
        onServerPrefs(prefs)
    }

    fun onServerPrefs(prefs: JSONObject) {
        if (!isActive) return
        val owner = prefs.optString("materialAppearanceOwnerId")
        if (owner.isNotBlank() && owner != identity.userId) {
            error = tr("요청을 완료하지 못했습니다.")
            status = M3AppearanceSaveStatus.ERROR
            return
        }
        val hasAppearance = prefs.has("materialAppearance") && !prefs.isNull("materialAppearance")
        if (!hasAppearance && !prefs.has("materialAppearanceOwnerId")) {
            if (pending.isNotEmpty() && !saving) kick()
            return
        }
        syncServer(if (hasAppearance) prefs.optJSONObject("materialAppearance") else null)
    }

    private fun syncServer(server: JSONObject?) {
        if (!isActive) return
        // A snapshot that arrives while a PATCH is in flight is stale by definition; its own
        // response is authoritative and the next prefs/re-entry refresh catches other devices.
        if (saving) return
        val serverRevision = appearanceServerRevision(server)
        val currentRevision = appearanceServerRevision(config)
        if (server != null) {
            pending.removeAll { it.has("initialize") }
            config = if (serverRevision >= currentRevision) {
                appearanceOverlayAll(deepCopyObject(server), pending, identity.device)
            } else {
                appearanceOverlayAll(config, pending, identity.device)
            }
        }
        // A server without materialAppearance is a valid initial state; never send an initialize
        // PATCH unless the user actually edits something (or a persisted failed edit is retried).
        if (server != null || pending.isNotEmpty()) persist()
        refreshAppearance()
        if (pending.isNotEmpty()) {
            if (!saving) kick()
        } else {
            error = ""
            status = M3AppearanceSaveStatus.SAVED
        }
    }

    fun enqueueChanges(changes: JSONObject): Boolean {
        if (!isActive) return false
        val clean = sanitizeAppearanceChanges(changes) ?: return false
        val target = if (appearanceMode(config) == "separate") identity.device else "shared"
        val current = appearanceTargetProfile(config, target, identity.device)
        val differs = clean.keys().asSequence().any { key -> current.str(key) != clean.str(key) }
        if (!differs) return true
        return enqueueSanitized(json("target" to target, "changes" to clean))
    }

    fun setTheme(value: String): Boolean =
        enqueueChanges(json("theme" to normalizeAppearanceTheme(value)))

    fun setPalette(value: String): Boolean {
        val raw = value.trim()
        val palette = when {
            raw in M3_APPEARANCE_PALETTES -> raw
            normalizeHexColor(raw) != null -> normalizeHexColor(raw)!!
            else -> return false
        }
        val changes = if (palette.startsWith("#")) {
            json("colorPalette" to palette, "customColor" to palette)
        } else {
            json("colorPalette" to palette)
        }
        return enqueueChanges(changes)
    }

    fun setDisplayName(name: String): Boolean {
        if (!validAppearanceDisplayName(name)) return false
        return enqueueChanges(json("displayName" to name.trim()))
    }

    fun setSeparate(separate: Boolean): Boolean {
        val mode = if (separate) "separate" else "shared"
        if (appearanceMode(config) == mode) return true
        return enqueueSanitized(json("mode" to mode))
    }

    // One dialog confirmation can carry both the custom seed and the personal app name atomically.
    fun applyCustom(color: String?, name: String): Boolean {
        if (!isActive) return false
        if (!validAppearanceDisplayName(name)) return false
        val changes = JSONObject()
        if (color != null) {
            val hex = normalizeHexColor(color) ?: return false
            changes.put("colorPalette", hex).put("customColor", hex)
        }
        val trimmed = name.trim()
        if (trimmed != appearanceProfile(config, identity.device).str("displayName")) {
            changes.put("displayName", trimmed)
        }
        if (changes.length() == 0) return true
        return enqueueChanges(changes)
    }

    private fun enqueueSanitized(operation: JSONObject): Boolean {
        if (!isActive) return false
        val clean = sanitizeAppearanceOperation(operation, identity.device) ?: return false
        if (clean.has("mode") && appearanceMode(config) == clean.str("mode")) return true
        val last = pending.lastOrNull()
        if (clean.has("changes") && last != null && last.has("changes") &&
            last.str("target") == clean.str("target") && (!saving || pending.size > 1)) {
            val merged = JSONObject(last.optJSONObject("changes")?.toString() ?: "{}")
            val changes = clean.getJSONObject("changes")
            changes.keys().forEach { key -> merged.put(key, changes.get(key)) }
            last.put("changes", merged)
        } else {
            pending.add(deepCopyObject(clean))
        }
        config = appearanceOverlay(config, clean, identity.device)
        error = ""
        if (!saving) status = M3AppearanceSaveStatus.PENDING
        persist()
        refreshAppearance()
        kick()
        return true
    }

    private fun kick() {
        if (!isActive || saving || pending.isEmpty()) return
        val gen = generation
        val token = ++sendToken
        saving = true
        status = M3AppearanceSaveStatus.SAVING
        error = ""
        var succeeded = false
        scope.launch {
            try {
                while (true) {
                    if (!isActive || gen != generation || token != sendToken) break
                    val operation = pending.firstOrNull() ?: break
                    val payload = appearanceOperationPayload(identity, operation)
                    if (payload == null) {
                        pending.removeAt(0)
                        persist()
                        continue
                    }
                    val body = json("materialAppearance" to payload)
                    val raw = api.request("PATCH", "/auth/preferences", body)
                    if (!isActive || gen != generation || token != sendToken) return@launch
                    val result = raw as? JSONObject
                        ?: throw IllegalStateException(tr("MailFlow 서버의 응답 형식이 올바르지 않습니다."))
                    val responseOwner = result.optString("materialAppearanceOwnerId")
                    if (responseOwner.isNotBlank() && responseOwner != identity.userId) {
                        error = tr("요청을 완료하지 못했습니다.")
                        status = M3AppearanceSaveStatus.ERROR
                        persist()
                        return@launch
                    }
                    if (result.has("ok") && !result.optBoolean("ok", true)) {
                        throw IllegalStateException(tr("요청을 완료하지 못했습니다."))
                    }
                    val nextServer = result.optJSONObject("materialAppearance")
                        ?: throw IllegalStateException(tr("MailFlow 서버의 응답 형식이 올바르지 않습니다."))
                    val nextRevision = appearanceServerRevision(nextServer)
                    if (nextRevision < appearanceServerRevision(config)) {
                        throw IllegalStateException(tr("MailFlow 서버의 응답 형식이 올바르지 않습니다."))
                    }
                    if (pending.isEmpty()) break
                    pending.removeAt(0)
                    config = appearanceOverlayAll(deepCopyObject(nextServer), pending, identity.device)
                    config.put("revision", nextRevision)
                    succeeded = true
                    persist()
                    refreshAppearance()
                }
                if (isActive && gen == generation && token == sendToken) {
                    saving = false
                    if (pending.isEmpty()) {
                        error = ""
                        status = M3AppearanceSaveStatus.SAVED
                        if (succeeded) runCatching { onSaved() }
                    } else {
                        status = M3AppearanceSaveStatus.PENDING
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive && gen == generation && token == sendToken) {
                    saving = false
                    status = M3AppearanceSaveStatus.ERROR
                    error = e.userMessage()
                    persist()
                }
            } finally {
                if (gen == generation && token == sendToken) {
                    saving = false
                    if (status == M3AppearanceSaveStatus.SAVING) {
                        status = if (pending.isEmpty()) M3AppearanceSaveStatus.SAVED else M3AppearanceSaveStatus.PENDING
                    }
                }
            }
        }
    }

    fun retry() {
        if (!isActive || saving) return
        if (pending.isNotEmpty()) {
            refreshAppearance()
            kick()
        } else {
            refresh()
        }
    }

    fun refresh() {
        if (!isActive || saving) return
        val gen = generation
        val sequence = ++readSequence
        scope.launch {
            try {
                val raw = api.request("GET", "/auth/preferences")
                if (!isActive || gen != generation || sequence != readSequence) return@launch
                val prefs = raw as? JSONObject
                    ?: throw IllegalStateException(tr("MailFlow 서버의 응답 형식이 올바르지 않습니다."))
                val owner = prefs.optString("materialAppearanceOwnerId")
                if (owner.isNotBlank() && owner != identity.userId) {
                    error = tr("요청을 완료하지 못했습니다.")
                    status = M3AppearanceSaveStatus.ERROR
                    return@launch
                }
                val hasAppearance = prefs.has("materialAppearance") && !prefs.isNull("materialAppearance")
                syncServer(if (hasAppearance) prefs.optJSONObject("materialAppearance") else null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive && gen == generation && sequence == readSequence) {
                    status = M3AppearanceSaveStatus.ERROR
                    error = e.userMessage()
                }
            }
        }
    }

    // Called on logout/session change before Mailbox.close() cancels the mailbox scope.
    fun close() {
        if (closed) return
        closed = true
        generation++
        readSequence++
        sendToken++
        saving = false
    }
}
