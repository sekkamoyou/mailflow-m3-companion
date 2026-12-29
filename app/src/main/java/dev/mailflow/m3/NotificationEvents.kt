package dev.mailflow.m3

import org.json.JSONObject
import org.json.JSONArray

private val notificationId = Regex("""(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}""")
internal fun validNotificationId(id: String) = notificationId.matches(id)
internal val notificationPriorities get() = linkedMapOf(
    "high" to tr("높음"), "normal" to tr("보통"), "low" to tr("낮음"), "very-low" to tr("매우 낮음")
)

internal val pushPriorityCategories = listOf("primary", "newsletter", "promotion", "automated", "social")
internal val pushPriorityValues = listOf("high", "normal", "low", "very-low")

// Same normalization as the web store: unknown categories are dropped and missing or
// invalid values fall back to high. The server accepts partial patches.
internal fun normalizedPushPriorities(source: JSONObject?): Map<String, String> =
    pushPriorityCategories.associateWith { category ->
        val value = if (source != null && source.has(category)) source.optString(category) else ""
        if (value in pushPriorityValues) value else "high"
    }

internal fun normalizedPushPrioritiesObject(source: JSONObject?): JSONObject =
    JSONObject().apply { normalizedPushPriorities(source).forEach { (key, value) -> put(key, value) } }

internal fun notificationPriority(preferences: JSONObject, category: String): String {
    val key = category.ifEmpty { "primary" }
    val value = if (key in pushPriorityCategories) preferences.str(key) else ""
    return value.takeIf { it in pushPriorityValues } ?: "high"
}

internal fun showAppBadge(preferences: JSONObject): Boolean =
    if (preferences.has("showAppBadge")) preferences.optBoolean("showAppBadge", true) else true

internal fun appBadgeNumber(showAppBadge: Boolean, totalUnread: Int?): Int? =
    if (!showAppBadge || totalUnread == null || totalUnread <= 0) null else totalUnread

internal data class IncomingMail(
    val id: String,
    val folder: String,
    val sender: String,
    val subject: String,
    val category: String?
)

// alertMessages is authoritative, even when empty. Account-level mute and explicit
// notify rules are applied server-side, including rules that filed mail elsewhere.
internal fun incomingMail(event: JSONObject): List<IncomingMail> {
    if (event.str("type") != "new_messages" || event.str("folder").ifEmpty { "INBOX" } != "INBOX")
        return emptyList()
    val alerts = if (event.has("alertMessages")) event.optJSONArray("alertMessages") else event.optJSONArray("messages")
    if (alerts == null || event.optInt("alertCount", event.optInt("count", alerts.length())) <= 0)
        return emptyList()
    return alertRows(alerts, 5)
}

private fun alertRows(alerts: JSONArray, limit: Int) =
    alerts.objects().takeLast(limit).mapNotNull { row ->
        val folder = row.str("folder").ifEmpty { "INBOX" }
        if (!validNotificationId(row.id) || folder.length > 1000 || row.optBoolean("isRead") || row.read) null
        else IncomingMail(
            row.id, folder,
            row.str("fromName").ifBlank { row.str("fromEmail") }.ifBlank { row.sender }.take(160),
            row.subject.take(320),
            if (row.has("category")) row.str("category").ifBlank { "primary" } else null
        )
    }.distinctBy { it.id }

internal data class MailAnnouncement(
    val ids: List<String>,
    val sender: String,
    val subject: String,
    val count: Int
)

// One in-app announcement per event, using the newest eligible message just like the
// browser toast. Older servers may not send alertMessages; incomingMail handles both.
internal fun foregroundAnnouncement(rows: List<IncomingMail>, count: Int = rows.size): MailAnnouncement? {
    val latest = rows.lastOrNull() ?: return null
    val validIds = rows.map { it.id }.filter(::validNotificationId).distinct()
    if (validIds.isEmpty()) return null
    return MailAnnouncement(
        validIds,
        latest.sender.ifBlank { tr("새 메일") },
        latest.subject.ifBlank { tr("제목 없음") },
        count.coerceAtLeast(rows.size).coerceAtLeast(1)
    )
}

internal fun announcementText(announcement: MailAnnouncement): String =
    if (announcement.count > 1) tr("새 메일 {1}개 · {2} — {3}", announcement.count, announcement.sender, announcement.subject)
    else tr("{1} — {2}", announcement.sender, announcement.subject)

internal data class NotificationReplay(val current: List<IncomingMail>, val outdated: Set<String>)

// Only a complete response may withdraw previously shown mail. A missing
// capability, transport outage or malformed response must leave it in place.
internal fun notificationReplay(event: JSONObject): NotificationReplay? {
    if (event.str("type") != "android_alerts") return null
    val tracked = event.optJSONArray("tracked") ?: return null
    val messages = event.optJSONArray("messages") ?: return null
    if (tracked.length() > 100 || messages.length() > 100) return null
    val ids = (0 until tracked.length()).map { tracked.optString(it) }.filter(::validNotificationId).toSet()
    val rows = alertRows(messages, 100)
    if (rows.any { it.id !in ids }) return null
    val returned = messages.objects().map { it.id }.toSet()
    return NotificationReplay(rows, ids - returned)
}

// The replay lease stores at most 100 references. A larger local ring absorbs
// overlaps with live frames while reconnecting. Only opaque IDs go to disk.
internal class NotificationHistory(saved: String?) {
    private val seen = saved.orEmpty().split(',').filter(::validNotificationId).takeLast(200).toMutableSet()
    fun fresh(rows: List<IncomingMail>) = rows.filterNot { it.id in seen }
    fun remember(ids: Collection<String>): String {
        for (id in ids.filter(::validNotificationId)) {
            seen.remove(id)
            seen.add(id)
        }
        while (seen.size > 200) seen.remove(seen.first())
        return seen.joinToString(",")
    }
}

internal fun readNotificationIds(event: JSONObject): Set<String> {
    if (event.str("type") != "message_flags") return emptySet()
    return event.optJSONArray("changes")?.objects().orEmpty().filter {
        it.opt("is_read") == true && validNotificationId(it.id)
    }.map { it.id }.toSet()
}

internal data class ReconcileOutcome(val stillNew: Set<String>, val unreadCount: Int?)

// The backend returns which of the asked notification IDs are still new (unread, in the
// same folder). That answer is authoritative only when it is a well-formed subset of the
// pending IDs. A malformed or unexpected reply must not dismiss a card.
internal fun stillNewOutcome(pending: Set<String>, response: JSONObject): ReconcileOutcome? {
    val messages = response.optJSONArray("messages") ?: return null
    if (messages.length() > 100) return null
    val returned = mutableSetOf<String>()
    for (i in 0 until messages.length()) {
        val row = messages.optJSONObject(i) ?: return null
        val id = row.str("id")
        if (!validNotificationId(id) || id !in pending || !returned.add(id)) return null
    }
    val unread = if (response.has("unreadCount")) {
        val count = when (val value = response.opt("unreadCount")) {
            is Int -> value.toLong()
            is Long -> value
            else -> return null
        }
        if (count < 0 || count > Int.MAX_VALUE) return null
        count.toInt()
    } else null
    return ReconcileOutcome(returned, unread)
}

internal enum class AlertArchiveResult { ARCHIVED, NO_ARCHIVE_FOLDER, OPEN }

internal fun alertArchiveOutcome(response: JSONObject, id: String): AlertArchiveResult {
    val archived = response.optJSONArray("archived")
    if (archived != null && (0 until archived.length()).any { archived.optString(it) == id }) {
        return AlertArchiveResult.ARCHIVED
    }
    val missing = response.optJSONArray("noArchiveFolder")
    if (missing != null && missing.length() > 0) return AlertArchiveResult.NO_ARCHIVE_FOLDER
    return AlertArchiveResult.OPEN
}
