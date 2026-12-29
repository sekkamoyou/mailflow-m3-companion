package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope

internal data class AiRecord(
    val messageId: String,
    val actionId: String,
    val title: String,
    val result: String,
    val clipped: Boolean = false,
    val shown: Int = 0,
    val total: Int = 0,
    val createdAt: Long = 0,
    val instruction: String = ""
) {
    val truncated: AiTruncated? get() = if (total > 0) AiTruncated(shown, total) else null
}

internal const val AI_RESULT_MAX_CHARS = 1_000_000
internal const val AI_PERSISTED_MESSAGE_CAP = 200
private const val AI_PERSISTED_BLANK_CAP = 100

internal fun normalizeAiRecords(input: List<AiRecord>): List<AiRecord> {
    val seen = mutableSetOf<String>()
    val deduped = mutableListOf<AiRecord>()
    for (record in input) {
        if (record.result.isBlank() || record.result.length > AI_RESULT_MAX_CHARS) continue
        if (record.actionId.isBlank()) continue
        val key = record.messageId + "\u0000" + record.actionId
        if (!seen.add(key)) continue
        deduped += record
    }
    val kept = mutableListOf<AiRecord>()
    val acceptedMessages = mutableSetOf<String>()
    val rejectedMessages = mutableSetOf<String>()
    var blankCount = 0
    for (record in deduped) {
        if (record.messageId.isBlank()) {
            if (blankCount >= AI_PERSISTED_BLANK_CAP) continue
            blankCount++
            kept += record
            continue
        }
        if (record.messageId in rejectedMessages) continue
        if (record.messageId !in acceptedMessages && acceptedMessages.size >= AI_PERSISTED_MESSAGE_CAP) {
            rejectedMessages += record.messageId
            continue
        }
        acceptedMessages += record.messageId
        kept += record
    }
    return kept
}

internal fun keyOf(messageId: String, actionId: String) = "$messageId\u0000$actionId"

// Results belong to one Mailbox. A run outlives the bottom sheet that started it, but not the
// session: clear() drops memory without erasing the signed-in user's encrypted device history,
// while deleteAll() also removes it. Attach is keyed by the server+user owner so one account
// can never read another account's results.
internal class AiHistory {
    var records by mutableStateOf(emptyList<AiRecord>())
        private set

    private var store: AiHistoryStore? = null
    private var ownerKey: String? = null
    private var deletionEpoch = 0L
    internal val runs = AssistRunRegistry()

    val runStates get() = runs.states

    fun attach(store: AiHistoryStore?, ownerKey: String? = null) {
        if (ownerKey != null && this.ownerKey == ownerKey) return
        if (this.store === store && this.ownerKey == ownerKey) return
        deletionEpoch++
        runs.cancelAll()
        this.store = store
        this.ownerKey = ownerKey
        records = normalizeAiRecords(store?.load().orEmpty())
    }

    fun currentEpoch(): Long = deletionEpoch

    fun rememberResult(record: AiRecord) {
        if (record.result.isBlank() || record.result.length > AI_RESULT_MAX_CHARS) return
        if (record.actionId.isBlank()) return
        val stamped = if (record.createdAt > 0) record else record.copy(createdAt = System.currentTimeMillis())
        val key = keyOf(stamped.messageId, stamped.actionId)
        records = normalizeAiRecords(listOf(stamped) + records.filterNot {
            keyOf(it.messageId, it.actionId) == key
        })
        persist()
    }

    // A run started before the user cleared history must not write its late result back.
    fun rememberResultIfCurrent(epoch: Long, record: AiRecord) {
        if (epoch == deletionEpoch) rememberResult(record)
    }

    fun forget(record: AiRecord) = remove(record.messageId, record.actionId)

    fun remove(messageId: String, actionId: String) {
        records = records.filterNot { it.messageId == messageId && it.actionId == actionId }
        persist()
    }

    fun find(messageId: String, actionId: String): AiRecord? =
        records.firstOrNull { it.messageId == messageId && it.actionId == actionId }

    fun startRun(
        scope: CoroutineScope,
        messageId: String,
        actionId: String,
        label: String,
        truncated: AiTruncated? = null,
        instruction: String = "",
        work: suspend ((String) -> Unit) -> String
    ): Boolean {
        if (messageId.isBlank() || actionId.isBlank()) return false
        val startEpoch = deletionEpoch
        runs.launch(
            scope,
            AiRunState(messageId = messageId, actionId = actionId, label = label, status = "loading", truncated = truncated),
            work
        ) { result ->
            if (startEpoch == deletionEpoch) rememberResult(
                AiRecord(
                    messageId = messageId,
                    actionId = actionId,
                    title = label,
                    result = result,
                    clipped = truncated != null,
                    shown = truncated?.shown ?: 0,
                    total = truncated?.total ?: 0,
                    instruction = instruction
                )
            )
        }
        return true
    }

    fun dismissResult(messageId: String, actionId: String) {
        runs.cancel(messageId, actionId)
        remove(messageId, actionId)
    }

    // Delete all results and the stored copy for this user. Any run that was already in flight
    // is cancelled and its late completion is ignored, so it cannot repopulate the deleted list.
    fun deleteAll() {
        deletionEpoch++
        runs.cancelAll()
        records = emptyList()
        persist()
    }

    // End of session/mailbox: memory and in-flight work only. Persisted per-user history stays
    // encrypted on device until the user explicitly deletes it.
    fun clear() {
        deletionEpoch++
        runs.cancelAll()
        store = null
        ownerKey = null
        records = emptyList()
    }

    private fun persist() {
        store?.save(records)
    }
}
