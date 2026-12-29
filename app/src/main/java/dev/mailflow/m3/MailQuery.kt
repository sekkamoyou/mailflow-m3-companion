package dev.mailflow.m3

import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

val categories get() = linkedMapOf(
    "primary" to tr("기본"), "newsletter" to tr("뉴스레터"), "promotion" to tr("프로모션"),
    "automated" to tr("자동 알림"), "social" to tr("소셜")
)

fun folderName(path: String): String = when (path.lowercase()) {
    "inbox" -> tr("받은편지함")
    "role:sent", "sent", "sent messages", "sent items" -> tr("보낸편지함")
    "role:drafts", "drafts", "draft" -> tr("임시보관함")
    "role:archive", "archive", "archives" -> tr("보관함")
    "snoozed" -> tr("다시 알림")
    "trash", "deleted items", "deleted messages" -> tr("휴지통")
    "spam", "junk", "junk e-mail" -> tr("스팸함")
    else -> path
}

fun messageDate(iso: String, full: Boolean = false, clock: String = ""): String {
    val date = runCatching { Instant.parse(iso).atZone(ZoneId.systemDefault()) }.getOrNull() ?: return ""
    val today = LocalDate.now()
    val locale = AppLanguage.locale
    if (locale.language != "ko") {
        val shortTime = when (clock) {
            "24" -> DateTimeFormatter.ofPattern("HH:mm", locale)
            "12" -> DateTimeFormatter.ofPattern("h:mm a", locale)
            else -> DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(locale)
        }
        if (!full && date.toLocalDate() == today) return date.format(shortTime)
        if (!full && date.toLocalDate() == today.minusDays(1)) return tr("어제")
        val style = if (full) java.time.format.FormatStyle.MEDIUM else java.time.format.FormatStyle.SHORT
        val day = date.format(DateTimeFormatter.ofLocalizedDate(style).withLocale(locale))
        return if (full) "$day ${date.format(shortTime)}" else day
    }
    val time = if (clock == "24") "HH:mm" else "a h:mm"
    val pattern = when {
        full -> "yyyy년 M월 d일 $time"
        date.toLocalDate() == today -> time
        date.toLocalDate() == today.minusDays(1) -> return tr("어제")
        date.year == today.year -> "M월 d일"
        else -> "yy. M. d."
    }
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.KOREAN))
}

val JSONObject.id: String get() = str("id")
val JSONObject.sender: String get() = str("from_name").ifBlank { str("from_email").ifBlank { tr("알 수 없는 발신자") } }
val JSONObject.subject: String get() = str("subject").ifBlank { tr("(제목 없음)") }
val JSONObject.read: Boolean get() = optBoolean("is_read")
val JSONObject.starred: Boolean get() = optBoolean("is_starred")
val JSONObject.snoozed: Boolean get() = str("folder") == "Snoozed" || str("snooze_until").isNotEmpty()
fun JSONObject.with(key: String, value: Any?) = JSONObject(toString()).put(key, value)

const val PAGE_SIZE = 50

internal fun messageLink(origin: String, row: JSONObject): String {
    val ref = row.str("message_id").ifBlank { row.id }
    return "$origin/?m=${encode(ref)}"
}

internal fun messageReference(origin: String, input: String): String? {
    val url = input.toHttpUrlOrNull() ?: return null
    if (url.encodedPath != "/" || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.newBuilder().query(null).fragment(null).build().toString() != "$origin/") return null
    return url.queryParameterValues("m").singleOrNull()?.takeIf { it.isNotBlank() && it.length <= 998 }
}

internal fun conversationMode(prefs: JSONObject): String =
    prefs.str("conversationMode").takeIf { it in setOf("list", "pane", "off") }
        ?: if (prefs.optBoolean("threadedView")) "list" else "off"

data class MailQuery(
    val account: String = "",
    val folder: String = "INBOX",
    val search: String = "",
    val unread: Boolean = false,
    val category: String = "",
    val sort: String = "date",
    val ascending: Boolean = false,
    val starredFirst: Boolean = false,
    val inFolder: Boolean = false
) {
    val canScope get() = account.isNotEmpty() && folder != "Snoozed" && !folder.startsWith("role:")
    val roleView get() = account.isEmpty() && folder.startsWith("role:")
    val isDefaultOrder get() = sort == "date" && !ascending && !starredFirst
    private val orderKey get() = account.ifEmpty { "all" } + ":" + folder
    val atRoot get() = account.isBlank() && folder == "INBOX" && search.isBlank() && !unread && category.isBlank()

    fun resetOrder(): MailQuery = copy(sort = "date", ascending = false, starredFirst = false)

    fun withOrder(prefs: JSONObject): MailQuery {
        if (search.isNotBlank() || folder == "Snoozed") return this
        val order = prefs.optJSONObject("listSort")?.optJSONObject(orderKey) ?: return this
        if (order.str("sort") !in setOf("date", "from", "subject")) return this
        return copy(sort = order.str("sort"), ascending = order.str("dir") == "asc", starredFirst = order.optBoolean("starredFirst"))
    }

    fun orderPreferences(prefs: JSONObject): JSONObject {
        val orders = JSONObject(prefs.optJSONObject("listSort")?.toString() ?: "{}")
        if (sort == "date" && !ascending && !starredFirst) orders.remove(orderKey)
        else orders.put(orderKey, json("sort" to sort, "dir" to if (ascending) "asc" else "desc", "starredFirst" to starredFirst))
        return json("listSort" to orders)
    }

    val title: String get() = when {
        search == "is:starred" -> tr("별표편지함")
        search == "has:attachment" -> tr("첨부파일")
        search.isNotEmpty() -> search
        account.isEmpty() && folder == "role:sent" -> tr("모든 보낸편지함")
        account.isEmpty() && folder == "role:drafts" -> tr("모든 임시 보관함")
        account.isEmpty() && folder == "role:archive" -> tr("모든 보관함")
        folder == "INBOX" && account.isEmpty() -> tr("모든 받은편지함")
        else -> folderName(folder)
    }

    fun path(offset: Int, limit: Int = PAGE_SIZE, threaded: Boolean = false, pane: Boolean = false): String {
        val params = linkedMapOf("limit" to limit.toString(), "offset" to offset.toString())
        if (account.isNotEmpty()) params["accountId"] = account
        if (search.isNotBlank()) {
            params["q"] = search.trim() + if (unread) " is:unread" else ""
            if (canScope && inFolder) params["folder"] = folder
        } else {
            params["folder"] = folder
            if (threaded && folder != "Snoozed") {
                params["threaded"] = "true"
                if (pane) params["threadScope"] = "all"
            }
            if (unread) params["unreadOnly"] = "true"
            if (category.isNotBlank() && folder == "INBOX") params["category"] = category
            if (starredFirst) params["starredFirst"] = "true"
            params["sort"] = sort
            params["dir"] = if (ascending) "asc" else "desc"
        }
        return (if (search.isNotBlank()) "/search?" else "/mail/messages?") +
            params.entries.joinToString("&") { (key, value) -> "$key=${encode(value)}" }
    }
}

data class Appearance(
    val separate: Boolean = false,
    val theme: String = "system",
    val palette: String = "purple",
    val name: String = "",
    val customColor: String = M3_APPEARANCE_DEFAULT_CUSTOM
) {
    fun operation(owner: String, changes: JSONObject? = null): JSONObject {
        val op = json("ownerId" to owner, "device" to "mobile")
        if (changes == null) op.put("mode", if (separate) "shared" else "separate")
        else op.put("changes", deepCopyObject(changes)).put("target", if (separate) "mobile" else "shared")
        return json("materialAppearance" to op)
    }

    companion object {
        fun parse(config: JSONObject?): Appearance {
            val separate = appearanceMode(config) == "separate"
            val profile = config?.optJSONObject(if (separate) "mobile" else "shared")
                ?: return Appearance(separate = separate)
            val palette = normalizeAppearancePalette(profile.str("colorPalette"))
            val storedCustom = normalizeHexColor(profile.str("customColor"))
            val custom = storedCustom ?: if (palette.startsWith("#")) palette else M3_APPEARANCE_DEFAULT_CUSTOM
            return Appearance(
                separate = separate,
                theme = normalizeAppearanceTheme(profile.str("theme")),
                palette = palette,
                name = profile.str("displayName"),
                customColor = custom
            )
        }
    }
}
