package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

internal val gtdNames get() = linkedMapOf("todo" to tr("할 일"), "watch" to tr("지켜보기"), "delegated" to tr("위임"),
    "someday" to tr("언젠가"), "reference" to referenceLabel)
private val referenceLabel get() = if (AppLanguage.code == "ko") tr("참조") else tr("GTD 참조")
internal val gtdSections get() = linkedMapOf("todo" to tr("할 일"), "waiting" to tr("대기 중"), "reference" to referenceLabel, "someday" to tr("언젠가"))
internal val gtdDefaults = linkedMapOf("todo" to "Todo", "watch" to "Watch", "delegated" to "Delegated",
    "someday" to "Someday", "reference" to "Reference")

internal fun gtdFolderMap(account: JSONObject): Map<String, String> = gtdDefaults.mapValues { (state, fallback) ->
    account.optJSONObject("gtd_folders")?.str(state)?.takeIf { it.isNotBlank() } ?: fallback
}

// GTD completes work by deleting label copies. Never let a system mailbox or
// two states sharing the same path become targets, even before server validation.
internal fun folderOverrides(input: Map<String, String>, reserved: Set<String> = emptySet()): JSONObject {
    val names = mutableSetOf<String>()
    val protected = setOf("inbox", "sent", "drafts", "trash", "junk", "spam", "archive") + reserved.map { it.lowercase() }
    val result = JSONObject()
    for ((state, default) in gtdDefaults) {
        val path = input[state].orEmpty().trim().ifBlank { default }
        require(path.length <= 255 && path.split('/').none { it == ".." } && path.none { it.isISOControl() }) {
            tr("폴더 이름을 확인하세요. {1}", gtdNames[state])
        }
        require(path.lowercase() !in protected && !path.startsWith("[Gmail]/", true)) { tr("시스템 폴더를 지정할 수 없습니다. {1}", path) }
        require(names.add(path)) { tr("폴더가 중복되었습니다. {1}", path) }
        if (path != default) result.put(state, path)
    }
    return result
}

// Settings saves mirror the web diffGtdFolders + server sanitizer flow: a path the
// server resets (over-long or containing a ".." segment) is still sent so the server
// returns its state in gtd_folders_rejected and the UI reports which fields were reset.
// Reserved system folders and collisions (including a rejected field falling back to its
// default) stay blocked locally before any request.
internal fun gtdSaveFolderOverrides(input: Map<String, String>, reserved: Set<String> = emptySet()): JSONObject {
    val names = mutableSetOf<String>()
    val protected = setOf("inbox", "sent", "drafts", "trash", "junk", "spam", "archive") + reserved.map { it.lowercase() }
    val result = JSONObject()
    for ((state, default) in gtdDefaults) {
        val path = input[state].orEmpty().trim().ifBlank { default }
        require(path.none { it.isISOControl() }) { tr("폴더 이름을 확인하세요. {1}", gtdNames[state]) }
        require(path.lowercase() !in protected && !path.startsWith("[Gmail]/", true)) {
            tr("시스템 폴더를 지정할 수 없습니다. {1}", path)
        }
        val serverResets = path.length > 255 || path.split('/').any { it == ".." }
        require(names.add(if (serverResets) default else path)) { tr("폴더가 중복되었습니다. {1}", path) }
        if (path != default) result.put(state, path)
    }
    return result
}

internal fun gtdRejectedFoldersFromResponse(response: JSONObject): List<String> {
    val array = response.optJSONArray("gtd_folders_rejected") ?: return emptyList()
    return (0 until array.length()).map { array.optString(it) }
}

internal data class GtdHead(val message: JSONObject, val states: List<String>)
internal fun gtdHeads(sections: JSONObject, key: String): List<GtdHead> {
    val states = if (key == "waiting") listOf("watch", "delegated") else listOf(key)
    return states.flatMap { state ->
        sections.optJSONObject(state)?.optJSONArray("threads")?.objects().orEmpty().map { state to it }
    }.groupBy { (_, row) -> row.str("account_id") to row.str("message_id").ifBlank { row.id } }
        .values.map { entries ->
            GtdHead(entries.maxBy { it.second.str("date") }.second, entries.map { it.first }.distinct())
        }.sortedByDescending { it.message.str("date") }
}

internal fun gtdDoneResult(result: JSONObject): String = when {
    result.optBoolean("changed") -> tr("메일 상태가 변경되어 일부 작업을 건너뛰었습니다. 목록을 다시 확인하세요.")
    result.optBoolean("archiveFailed") -> tr("분류를 처리했지만 보관에 실패했습니다.")
    result.optBoolean("noArchiveFolder") -> tr("보관함이 없어 메일을 이동하지 못했습니다.")
    result.optBoolean("threadRemains") -> tr("대화에 처리하지 못한 메일이 남아 있습니다.")
    else -> tr("완료했습니다.")
}

internal fun gtdMetadataStates(metadata: JSONObject, id: String): List<String> {
    val states = metadata.optJSONObject("messages")?.optJSONObject(id)?.optJSONArray("states") ?: JSONArray()
    return (0 until states.length()).map { states.optString(it) }.filter { it in gtdNames }.distinct()
}

internal val JSONObject.gtdActive get() = optBoolean("enabled", true) && optBoolean("gtd_enabled")

// Web shouldShowInboxGtdMetadata: ordinary list rows show GTD chips in INBOX or in search
// results only. Reading surfaces resolve their metadata independently.
internal fun gtdRowMetadataVisible(folder: String, search: String, activeGtdTab: Boolean = false): Boolean =
    search.isNotBlank() || (folder == "INBOX" && !activeGtdTab)

internal data class GtdBatch(val account: String, val ids: List<String>) {
    fun payload() = json("accountId" to account, "messageIds" to JSONArray(ids))
}

internal fun gtdBatches(accounts: List<JSONObject>, rows: List<JSONObject>): List<GtdBatch> {
    val active = accounts.filter { it.gtdActive && it.id.isNotBlank() }.map { it.id }.toSet()
    return rows.filter { it.str("account_id") in active && it.id.isNotBlank() }
        .groupBy({ it.str("account_id") }, { it.id })
        .flatMap { (account, ids) -> ids.distinct().chunked(100).map { GtdBatch(account, it) } }
}
