package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.WeakHashMap

// RD-006 / RD-007: bounded, policy-aware neighbor prefetch and native swipe preview.
// No HTML/WebView/image loading, no read flags, and previews use only already-fetched text or
// the row's own snippet.

internal const val SWIPE_PREVIEW_TEXT_LIMIT = 600
internal const val SWIPE_PREVIEW_BODY_LIMIT = 8

internal data class SwipePrefetchPreparation(
    val scopeChanged: Boolean,
    val policyChanged: Boolean
)

private data class SwipePreviewEntry(val body: JSONObject, val policy: String)

private val swipeStoreLock = Any()
private val swipePreviewBodies = WeakHashMap<Mailbox, LinkedHashMap<String, SwipePreviewEntry>>()
private val swipeTrackedPolicies = WeakHashMap<Mailbox, String>()
private val swipeTrackedScopes = WeakHashMap<Mailbox, String>()

internal fun swipePrefetchPath(id: String): String =
    "/mail/messages/${encode(id)}/body?prefetch=1"

// Accept only a real body from the prefetch endpoint; 204 No Content yields an empty JSONObject
// through MailApi, and oversized bodies are refused to keep the bounded caches safe.
internal fun swipeAcceptPrefetchResponse(response: JSONObject?): JSONObject? {
    if (response == null) return null
    if (response.str("html").isBlank() && response.str("text").isBlank()) return null
    if (prefetchBodySize(response) > PREFETCH_BODY_MAX_CHARS) return null
    return response
}

internal fun swipePolicySnapshot(
    prefs: JSONObject,
    accounts: List<JSONObject>,
    folders: Map<String, List<JSONObject>>,
    userId: String
): String {
    val accountPart = accounts.sortedBy { it.id }.joinToString(";") { account ->
        listOf(
            account.id,
            account.optBoolean("enabled", true).toString(),
            account.str("oauth_provider"),
            account.str("imap_host"),
            account.optJSONObject("folder_mappings")?.toString().orEmpty()
        ).joinToString(":")
    }
    val folderPart = folders.toSortedMap().entries.joinToString(";") { (id, list) ->
        "$id=" + list.sortedBy { it.str("path") }.joinToString(",") { folder ->
            "${folder.str("path")}:${folder.str("special_use")}:${folder.optBoolean("no_select")}"
        }
    }
    return listOf(
        userId,
        prefs.optBoolean("blockRemoteImages", true).toString(),
        prefs.optJSONObject("imageWhitelist")?.toString().orEmpty(),
        prefs.optBoolean("showMessagePreviews", true).toString(),
        accountPart,
        folderPart
    ).joinToString("|")
}

internal fun swipePrefetchPolicySnapshot(mail: Mailbox, view: MailQuery): String =
    swipePolicySnapshot(mail.prefs, mail.accounts, mail.folders, mail.user.str("id"))

internal fun swipePreparePrefetch(mail: Mailbox, view: MailQuery): SwipePrefetchPreparation {
    val scope = view.toString()
    val policy = swipePrefetchPolicySnapshot(mail, view)
    synchronized(swipeStoreLock) {
        val oldScope = swipeTrackedScopes[mail]
        val oldPolicy = swipeTrackedPolicies[mail]
        val scopeChanged = oldScope != null && oldScope != scope
        val policyChanged = oldPolicy != null && oldPolicy != policy
        swipeTrackedScopes[mail] = scope
        swipeTrackedPolicies[mail] = policy
        if (scopeChanged || policyChanged) {
            swipePreviewBodies.remove(mail)
        }
        return SwipePrefetchPreparation(scopeChanged, policyChanged)
    }
}

internal fun swipeNeighborTargets(
    messages: List<JSONObject>,
    anchor: JSONObject,
    accounts: List<JSONObject>,
    max: Int = 2
): List<JSONObject> {
    val index = messages.indexOfFirst { it.id == anchor.id }
    if (index < 0) return emptyList()
    val allowedAccounts = accounts.filter { it.optBoolean("enabled", true) }.map { it.id }.toSet()
    if (allowedAccounts.isEmpty()) return emptyList()
    val seen = mutableSetOf(anchor.id)
    val result = mutableListOf<JSONObject>()
    for (candidate in listOfNotNull(messages.getOrNull(index - 1), messages.getOrNull(index + 1))) {
        if (result.size >= max) break
        if (candidate.id.isBlank() || candidate.id in seen) continue
        if (candidate.str("account_id") !in allowedAccounts) continue
        seen.add(candidate.id)
        result.add(candidate)
    }
    return result
}

internal fun swipeNeighborStillAllowed(mail: Mailbox, view: MailQuery, row: JSONObject): Boolean {
    if (mail.query != view) return false
    if (mail.accounts.none { it.id == row.str("account_id") && it.optBoolean("enabled", true) }) return false
    return mail.messages.any { it.id == row.id }
}

private fun swipeRecordPreviewBody(mail: Mailbox, id: String, body: JSONObject, policy: String) {
    synchronized(swipeStoreLock) {
        val entries = swipePreviewBodies.getOrPut(mail) { LinkedHashMap() }
        entries.remove(id)
        entries[id] = SwipePreviewEntry(body, policy)
        while (entries.size > SWIPE_PREVIEW_BODY_LIMIT) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }
}

internal suspend fun prefetchSwipeNeighbor(mail: Mailbox, view: MailQuery, row: JSONObject): String {
    if (mail.api.demo) return "skip"
    val state = rowState(mail)
    return state.prefetchMutex.withLock {
        val policy = swipePrefetchPolicySnapshot(mail, view)
        val target = rowPrefetchTarget(mail, row) ?: return@withLock "skip"
        if (state.bodyCache.has(row.id) || mail.cachedReaderBody(row.id) != null) {
            val cached = state.bodyCache.get(row.id) ?: mail.cachedReaderBody(row.id)
            if (cached != null) swipeRecordPreviewBody(mail, row.id, cached, policy)
            return@withLock "cached"
        }
        if (!state.budget.take(target.account, target.perMinute)) return@withLock "skip"
        var outcome = "failed"
        try {
            val result = swipeAcceptPrefetchResponse(
                mail.api.request("GET", swipePrefetchPath(row.id)) as? JSONObject
            )
            if (result != null) {
                if (swipeNeighborStillAllowed(mail, view, row) &&
                    swipePrefetchPolicySnapshot(mail, view) == policy
                ) {
                    state.bodyCache.put(row.id, result)
                    mail.cacheReaderBody(row.id, result)
                    val snippet = result.str("snippet").ifBlank {
                        result.str("text").replace(Regex("\\s+"), " ").trim().take(140)
                    }
                    if (snippet.isNotBlank()) state.snippets[row.id] = snippet
                    swipeRecordPreviewBody(mail, row.id, result, policy)
                    outcome = "ok"
                } else {
                    outcome = "stale"
                }
            } else {
                // 204 decline (later/never/repair) or an unusable oversized body: never cache.
                outcome = "declined"
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: PrefetchDeclined) {
            outcome = e.outcome
        } catch (e: Exception) {
            val status = (e as? ApiError)?.status
            outcome = if (status == 429 || status == 503 || status == 504) "throttled" else "failed"
        }
        if (outcome != "stale") state.budget.note(target.account, outcome, target.perMinute)
        outcome
    }
}

internal fun swipePreviewBody(mail: Mailbox, row: JSONObject): JSONObject? {
    val policy = swipePrefetchPolicySnapshot(mail, mail.query)
    synchronized(swipeStoreLock) {
        val entries = swipePreviewBodies[mail]
        val entry = entries?.get(row.id)
        if (entry != null) {
            if (entry.policy == policy) return entry.body
            entries.remove(row.id)
            return null
        }
        if (swipeTrackedPolicies[mail] == policy) return mail.cachedReaderBody(row.id)
        return null
    }
}

internal fun swipePreviewText(row: JSONObject, body: JSONObject?, limit: Int = SWIPE_PREVIEW_TEXT_LIMIT): String {
    val raw = body?.str("text")?.takeIf { it.isNotBlank() }
        ?: body?.str("snippet")?.takeIf { it.isNotBlank() }
        ?: row.str("snippet")
    val cleaned = raw
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
    return cleaned.take(limit.coerceIn(1, 1200))
}

@Composable
internal fun SwipeDragPreview(mail: Mailbox, row: JSONObject, forward: Boolean, modifier: Modifier = Modifier) {
    val body = swipePreviewBody(mail, row)
    val text = swipePreviewText(row, body)
    val sender = rowSenderLabel(row)
    val subject = row.subject
    val date = messageDate(row.str("date"), clock = mail.prefs.str("timeFormat"))
    Surface(
        modifier.padding(16.dp).widthIn(max = 340.dp)
            .semantics { contentDescription = tr("메일 미리보기") },
        shape = MaterialTheme.shapes.large,
        tonalElevation = 3.dp
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (forward) tr("다음 메일") else tr("이전 메일"),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (date.isNotBlank()) {
                    Text(date, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(sender, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subject, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (text.isNotBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 8,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
