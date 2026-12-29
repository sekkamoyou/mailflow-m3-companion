package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal const val SNOOZE_WITH_MAX = 500
internal const val UNSNOOZE_PENDING_REFRESH_LIMIT = 4
internal const val UNSNOOZE_PENDING_REFRESH_DELAY_MS = 1_500L

internal fun JSONObject.snoozeDraft(
    accounts: List<JSONObject> = emptyList(),
    folders: Map<String, List<JSONObject>> = emptyMap()
): Boolean = optBoolean("is_draft") || folderRoleOf(this, accounts, folders) == "drafts"

private fun snoozeSortTime(row: JSONObject): Long =
    runCatching { Instant.parse(row.str("date")).toEpochMilli() }.getOrNull() ?: Long.MIN_VALUE

// The thread route returns messages oldest first. Keep that order, and drop copies of the same
// message in one account the way the conversation view does, before choosing companions.
internal fun normalizeSnoozeRows(rows: List<JSONObject>): List<JSONObject> {
    val seen = mutableSetOf<String>()
    return rows.sortedBy(::snoozeSortTime).filter { row ->
        val identity = row.str("message_id").ifBlank { row.id }
        if (identity.isBlank()) return@filter false
        seen.add(identity + "\u0000" + row.str("account_id"))
    }
}

internal fun snoozeAnchorMatches(
    row: JSONObject,
    anchor: JSONObject,
    accounts: List<JSONObject> = emptyList(),
    folders: Map<String, List<JSONObject>> = emptyMap()
): Boolean = row.id == anchor.id && row.id.isNotBlank() &&
    row.str("account_id") == anchor.str("account_id") &&
    row.str("folder") == anchor.str("folder") &&
    !row.snoozeDraft(accounts, folders)

internal fun snoozeAnchor(
    messages: List<JSONObject>,
    row: JSONObject,
    accounts: List<JSONObject> = emptyList(),
    folders: Map<String, List<JSONObject>> = emptyMap()
): JSONObject? = messages.firstOrNull { snoozeAnchorMatches(it, row, accounts, folders) }

// The rest of what snoozing a conversation row takes (#923): the same account and folder,
// non-drafts only, deduped by message id, at most the newest SNOOZE_WITH_MAX companions.
internal fun snoozeCompanions(
    messages: List<JSONObject>,
    anchor: JSONObject,
    accounts: List<JSONObject> = emptyList(),
    folders: Map<String, List<JSONObject>> = emptyMap()
): List<JSONObject> = normalizeSnoozeRows(messages)
    .filter { message ->
        message.id.isNotBlank() && message.id != anchor.id &&
            message.str("account_id") == anchor.str("account_id") &&
            message.str("folder") == anchor.str("folder") &&
            !message.snoozeDraft(accounts, folders)
    }
    .distinctBy { it.id }
    .takeLast(SNOOZE_WITH_MAX)

internal fun snoozeRequestBody(until: Instant, withIds: List<String>): JSONObject {
    val body = json("until" to until.toString())
    val ids = withIds.filter { it.isNotBlank() }.distinct().takeLast(SNOOZE_WITH_MAX)
    if (ids.isNotEmpty()) body.put("with", JSONArray(ids))
    return body
}

internal suspend fun fetchSnoozeThread(api: MailApi, row: JSONObject, unified: Boolean): List<JSONObject> {
    val threadId = row.str("thread_id").ifBlank { row.id }
    val path = buildString {
        append("/mail/thread?id=").append(encode(threadId))
        if (row.str("folder").isNotBlank()) append("&folder=").append(encode(row.str("folder")))
        append("&unified=").append(unified)
    }
    val result = api.request("GET", path) as JSONObject
    return result.optJSONArray("messages")?.objects().orEmpty()
}

internal suspend fun snoozeListRow(
    api: MailApi,
    row: JSONObject,
    until: Instant,
    unified: Boolean,
    accounts: List<JSONObject>,
    folders: Map<String, List<JSONObject>>,
    groupedThread: Boolean
) {
    if (!groupedThread) {
        api.request("POST", "/mail/messages/${encode(row.id)}/snooze", snoozeRequestBody(until, emptyList()))
        return
    }
    val messages = fetchSnoozeThread(api, row, unified)
    val anchor = snoozeAnchor(messages, row, accounts, folders)
        ?: error(tr("대화 내용이 변경되어 작업을 취소했습니다. 다시 확인하세요."))
    val companions = snoozeCompanions(messages, anchor, accounts, folders)
    api.request(
        "POST",
        "/mail/messages/${encode(anchor.id)}/snooze",
        snoozeRequestBody(until, companions.map { it.id })
    )
}

internal fun unsnoozePendingCount(result: Any?): Int =
    (result as? JSONObject)?.optInt("pending", 0)?.coerceAtLeast(0) ?: 0

internal fun pendingUnsnoozeRefreshRounds(pending: Int): Int {
    if (pending <= 0) return 0
    return minOf(UNSNOOZE_PENDING_REFRESH_LIMIT, 1 + (pending - 1) / 25)
}
