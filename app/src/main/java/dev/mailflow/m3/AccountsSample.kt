package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

/** The offline sample has no mail server, OAuth credentials or real account deletion. */
internal class AccountsSample {
    private val paths = mutableListOf("INBOX", "Sent", "Drafts", "Archive", "Spam", "Trash", "프로젝트")
    private var nextAlias = 1

    fun decorate(row: JSONObject, data: JSONObject, account: JSONObject) {
        val alias = account.optJSONArray("aliases")?.objects()?.find { it.id == data.str("aliasId") }
        row.put("from_name", alias?.str("name") ?: account.str("sender_name").ifBlank { tr("샘플 사용자") })
        row.put("from_email", alias?.str("email") ?: account.str("email_address"))
        if (alias != null && alias.str("reply_to").isNotBlank()) {
            row.put("reply_to", JSONArray().put(json("email" to alias.str("reply_to"))))
        }
    }

    fun request(route: String, method: String, data: JSONObject, params: Map<String, String>,
                rows: MutableList<JSONObject>, account: JSONObject): Any {
        val ok = json("ok" to true)
        val path = data.str("path")
        return when (route) {
            "/accounts/studio" -> {
                require(method == "PUT")
                listOf("name", "sender_name", "color", "icon", "signature", "signature_enabled",
                    "auto_cc_addresses", "auto_bcc_addresses").forEach { key ->
                    if (data.has(key)) account.put(key, data.get(key))
                }
                JSONObject(account.toString())
            }
            "/accounts/studio/folders" -> JSONArray(paths.map { folder ->
                val items = rows.filter { it.str("folder") == folder }
                json("path" to folder, "name" to folderName(folder), "delimiter" to "/",
                    "total_count" to items.size, "unread_count" to items.count { !it.read })
            })
            "/mail/folders" -> {
                val name = data.str("name").trim()
                val parent = data.str("parentPath")
                val next = if (parent.isBlank()) name else "$parent/$name"
                require(name.isNotEmpty() && next !in paths) { tr("다른 이름을 입력하세요.") }
                paths.add(next)
                ok.put("path", next)
            }
            "/mail/folders/rename" -> {
                val old = data.getString("oldPath")
                val renamed = old.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + data.getString("newName")
                require(old in paths && renamed !in paths) { tr("다른 이름을 입력하세요.") }
                fun rename(value: String) = if (value == old || value.startsWith("$old/")) renamed + value.removePrefix(old) else value
                paths.indices.forEach { i -> paths[i] = rename(paths[i]) }
                rows.forEach { it.put("folder", rename(it.str("folder"))) }
                ok.put("newPath", renamed)
            }
            "/mail/folders/delete", "/mail/folders/empty" -> {
                if (route.endsWith("/delete")) {
                    require(paths.none { it.startsWith("$path/") }) { tr("하위 폴더를 먼저 삭제하세요.") }
                    paths.remove(path)
                }
                rows.removeAll { it.str("folder") == path }
                ok
            }
            "/mail/mark-all-read" -> {
                rows.filter { it.str("folder") == data.str("folder") }.forEach { it.put("is_read", true) }
                ok
            }
            "/mail/mailbox-usage", "/mail/cleanup-preview" -> {
                val inbox = rows.filter { it.str("folder") == "INBOX" }
                val bulk = inbox.filter { it.str("category") in setOf("promotion", "newsletter") }
                if (route.endsWith("cleanup-preview")) {
                    val email = params.getValue("fromEmail")
                    val ids = bulk.filter { it.str("from_email") == email }.map { it.id }
                    json("accountId" to account.id, "fromEmail" to email, "count" to ids.size, "ids" to JSONArray(ids))
                } else json("inboxTotal" to inbox.size, "bulkTotal" to bulk.size, "archiveAvailable" to true,
                    "tier1Senders" to JSONArray(bulk.groupBy { it.str("from_email") }.map { (email, list) ->
                        json("fromName" to list.first().sender, "fromEmail" to email, "count" to list.size)
                    }))
            }
            else -> {
                require(route.startsWith("/accounts/studio/aliases"))
                val aliases = account.optJSONArray("aliases")?.objects().orEmpty().toMutableList()
                if (method == "GET") return JSONArray(aliases)
                val id = route.substringAfterLast('/')
                val result = when (method) {
                    "POST" -> data.with("id", "sample-${nextAlias++}").also { aliases.add(it) }
                    "PUT" -> data.with("id", id).also { alias -> aliases[aliases.indexOfFirst { it.id == id }] = alias }
                    "DELETE" -> ok.also { aliases.removeAll { it.id == id } }
                    else -> error(tr("지원하지 않는 요청입니다."))
                }
                account.put("aliases", JSONArray(aliases))
                result
            }
        }
    }
}
