package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal fun isOwnMail(row: JSONObject, accounts: List<JSONObject>, folders: Map<String, List<JSONObject>>): Boolean {
    if (folderRoleOf(row, accounts, folders) == "sent") return true
    val address = row.str("reply_from_email").ifBlank { row.str("from_email") }.trim()
    if (address.isBlank()) return false
    return address.equals(row.str("account_email"), true) || accounts.any { account ->
        address.equals(account.str("email_address"), true) ||
            account.optJSONArray("aliases")?.objects()?.any { it.str("email").equals(address, true) } == true
    }
}

internal data class ThreadScope(
    val thread: String,
    val anchor: String,
    val account: String,
    val folder: String,
    val unified: Boolean
) {
    suspend fun read(api: MailApi): List<JSONObject> {
        require(thread.isNotBlank() && anchor.isNotBlank())
        val result = api.request("GET", "/mail/thread?id=${encode(thread)}&unified=$unified") as JSONObject
        return result.getJSONArray("messages").objects().distinctBy { it.id }
    }

    // The server returns copies from several accounts and folders. Never infer an absent
    // anchor's role from another message since the original could have been a discarded draft.
    fun targets(
        rows: List<JSONObject>, action: String, accounts: List<JSONObject>,
        folders: Map<String, List<JSONObject>> = emptyMap()
    ): List<JSONObject> {
        val start = rows.find { it.id == anchor } ?: return emptyList()
        if (account.isNotEmpty() && start.str("account_id") != account) return emptyList()
        if (account.isBlank() && !unified) return emptyList()
        val owners = accounts.filter {
            it.optBoolean("enabled", true) && (!unified || it.optBoolean("include_in_unified_inbox", true))
        }.map { it.id }.toSet()
        if (start.str("account_id") !in owners) return emptyList()
        fun draft(message: JSONObject) = message.optBoolean("is_draft") || folderRoleOf(message, accounts, folders) == "drafts"
        fun bin(message: JSONObject) = message.optBoolean("in_trash") || folderRoleOf(message, accounts, folders) in setOf("trash", "spam")
        val fromDraft = draft(start)
        val fromBin = bin(start)
        val eligible = rows.filter { row ->
            val owner = row.str("account_id")
            val path = row.str("folder")
            row.id.isNotBlank() && path.isNotBlank() && owner in owners && (account.isEmpty() || owner == account) &&
                draft(row) == fromDraft && if (fromBin) path == start.str("folder") && owner == start.str("account_id") else !bin(row)
        }.distinctBy { it.id }
        return when (action) {
            "delete", "move" -> eligible
            "archive" -> eligible.filter { row ->
                if (folder.startsWith("role:")) folderRoleOf(row, accounts, folders) == folder.removePrefix("role:")
                else row.str("folder") == folder
            }
            "spam" -> if (fromDraft || fromBin) emptyList() else eligible.filter {
                it.str("from_email").isNotBlank() && !isOwnMail(it, accounts, folders)
            }
            // /mail/thread returns ascending dates, with a stable account/id tie-breaker.
            "snooze" -> {
                if (fromDraft || fromBin) return emptyList()
                val inbox = eligible.filter { it.str("folder") == "INBOX" }
                val owner = inbox.lastOrNull()?.str("account_id") ?: return emptyList()
                inbox.filter { it.str("account_id") == owner }.takeLast(SNOOZE_WITH_MAX + 1)
            }
            else -> emptyList()
        }
    }
}

private fun JSONObject.threadIdentity() = listOf(id, str("account_id"), str("folder"), str("message_id"),
    str("is_draft"), str("in_trash"), str("from_email"))

internal fun sameThreadTargets(approved: List<JSONObject>, current: List<JSONObject>): Boolean =
    approved.isNotEmpty() && current.size == approved.size &&
        approved.map { it.threadIdentity() }.toSet() == current.map { it.threadIdentity() }.toSet()

internal suspend fun snoozeConversation(api: MailApi, targets: List<JSONObject>, target: String) {
    require(targets.isNotEmpty())
    val newest = targets.last()
    val companions = targets.dropLast(1).map { it.id }.filter { it.isNotBlank() && it != newest.id }
    api.request("POST", "/mail/messages/${encode(newest.id)}/snooze",
        snoozeRequestBody(snoozeTarget(target), companions))
}

internal val threadLabels get() = linkedMapOf("archive" to tr("보관"), "move" to tr("이동"), "snooze" to tr("다시 알림"),
    "spam" to tr("스팸 신고"), "delete" to tr("삭제"))

internal fun Mailbox.actOnThread(scope: ThreadScope, action: String, approved: List<JSONObject>, target: String) {
    require(action in threadLabels && approved.isNotEmpty())
    val notice = tr("대화에서 메일 {1}개 {2}", approved.size, threadLabels.getValue(action))
    removeWithUndo(approved, action, notice, guardThreads = action == "snooze") {
        val current = scope.targets(scope.read(api), action, accounts, folders)
        // Don't silently expand a confirmed destructive action to newly delivered messages.
        check(sameThreadTargets(approved, current) && (action != "snooze" || approved.last().id == current.last().id)) {
            tr("대화 내용이 변경되어 작업을 취소했습니다. 다시 확인하세요.")
        }
        when (action) {
            "snooze" -> snoozeConversation(api, current, target)
            "spam" -> {
                val failed = mutableListOf<String>()
                var lastError: Throwable? = null
                for (row in current) {
                    try { api.request("POST", "/mail/messages/${encode(row.id)}/spam") }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { failed.add(row.id); lastError = e }
                }
                if (failed.isNotEmpty()) throw PartialMutationException(failed.toSet(), lastError ?: IllegalStateException())
            }
            else -> {
                if (action == "move") {
                    require(target.isNotBlank()) { tr("이동할 폴더를 선택하세요.") }
                    check(scope.unified || scope.account.isNotBlank()) { tr("이동할 계정을 선택하세요.") }
                }
                for (batch in current.chunked(500)) bulkChange(batch.map { it.id }, action, target)
                if (action == "move") {
                    current.map { it.str("account_id") }.filter { it.isNotBlank() }.distinct()
                        .forEach { rememberFolder(it, target) }
                }
            }
        }
    }
}
