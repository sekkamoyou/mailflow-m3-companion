package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.URLDecoder
import java.time.Instant
import java.util.Base64

/** Disposable, offline mailbox for trying the app before connecting a server. */
class SampleMailbox(image: ByteArray? = null) : MailApi {
    override val demo = true
    val user = json("id" to "demo", "username" to tr("샘플 사용자"))
    private val address = "studio@example.invalid"
    private val account = json("id" to "studio", "name" to tr("스튜디오"), "email_address" to address,
        "enabled" to true, "color" to "#6750A4")
    private val rows = mutableListOf<JSONObject>()
    private val bodies = mutableMapOf<String, JSONObject>()
    private val files = mutableMapOf<String, ByteArray>()
    private val contacts = mutableListOf<JSONObject>()
    private val scheduled = mutableListOf<JSONObject>()
    private val definitions = mutableListOf(json("id" to "studio", "name" to tr("스튜디오"), "color" to "#6750a4"))
    private val assigned = mutableMapOf<String, MutableSet<String>>()
    private val prefs = JSONObject()
    private val automation = RuleSample(rows)
    private val gtd = GtdSample()
    private val directory = AccountsSample()
    private var serial = 0

    init {
        mail(tr("디자인팀"), "design", tr("디자인 검토 일정"),
            tr("월요일 오후 두 시에 시안을 함께 검토해요. 회의실은 3층입니다."),
            tr("안녕하세요.\n\n월요일 오후 두 시에 시안을 함께 검토해요. 회의실은 3층입니다.\n\n받은편지함과 메일 작성 화면을 먼저 살펴보고, 태블릿에서의 배치도 확인할 예정이에요. 검토할 내용이 있으면 이 메일에 답장해 주세요.\n\n디자인팀 드림"),
            5, read = false).put("thread_id", "<review@example.invalid>")
        mail(tr("김지수"), "jisu", tr("촬영 장소와 준비물"), tr("토요일 아침 9시, 북문 앞에서 만나요. 준비물 목록도 첨부했어요."),
            minutes = 42, read = false, star = true)
        val packing = tr("카메라\n여분 배터리\n삼각대\n노출계").toByteArray()
        attach(rows.last(), tr("준비물.txt"), "text/plain", packing)
        mail(tr("스튜디오 레터"), "letter", tr("이번 주의 전시 소식"), tr("주말에 만날 수 있는 사진전 세 곳을 소개합니다."),
            minutes = 150, category = "newsletter")
        bodies.getValue(rows.last().id).put("html",
            tr("<p><b>이번 주의 전시 소식</b></p><p>주말에 만날 수 있는 사진전 세 곳을 소개합니다.</p><p>봄의 기록 · 시립 미술관<br>여행의 끝 · 중앙 갤러리<br>일상의 빛 · 사진 도서관</p><p><a href=\"https://example.org/\">전시 일정 보기</a></p>"))
        mail(tr("샘플 스토어"), "store", tr("주문하신 상품이 출발했어요"), tr("주문하신 노트와 펜을 발송했습니다. 배송 내역을 확인해 보세요."),
            minutes = 1520, category = "automated")
        mail(tr("이서준"), "seojun", tr("프로젝트 일정 공유"), tr("수요일까지 초안을 정리해서 보내겠습니다. 좋은 하루 보내세요."),
            minutes = 1780, read = false)
        mail(tr("필름 클럽"), "club", tr("다음 모임 안내"), tr("이번 달 주제는 빛과 그림자입니다. 각자 사진 두 장을 골라 오세요."),
            minutes = 2980, category = "social")
        if (image != null) attach(rows.last(), tr("모임 아이콘.png"), "image/png", image)
        mail(tr("도시 서점"), "books", tr("겨울 사진집 기획전"), tr("이번 주에만 만날 수 있는 특별한 사진집을 모았어요."),
            minutes = 4340, category = "promotion")
        mail(tr("박유진"), "yujin", tr("스튜디오 예약 확인"), tr("목요일 오전 열 시부터 두 시간 예약했어요."), minutes = 5900, star = true)
        mail(tr("샘플 사용자"), "studio", tr("시안 검토 요청"), tr("다음 주에 시안을 함께 검토할 수 있을까요?"), minutes = 6120)
            .put("folder", "Sent").put("thread_id", "<review@example.invalid>")
            .put("to_addresses", JSONArray().put(json("name" to tr("디자인팀"), "email" to "design@example.invalid")))
        rows.take(5).forEach {
            contact("POST", "", json("displayName" to it.sender, "emails" to JSONArray().put(
                json("value" to it.str("from_email"), "type" to "work", "primary" to true))))
        }
    }

    private fun mail(name: String, local: String, subject: String, preview: String,
                     text: String = preview, minutes: Long, read: Boolean = true,
                     star: Boolean = false, category: String = "primary"): JSONObject {
        val id = (++serial).toString()
        val row = json("id" to id, "uid" to serial, "account_id" to "studio", "account_email" to address,
            "message_id" to "<$id@example.invalid>", "folder" to "INBOX", "from_name" to name,
            "from_email" to "$local@example.invalid", "subject" to subject, "snippet" to preview,
            "to_addresses" to JSONArray().put(json("name" to tr("샘플 사용자"), "email" to address)),
            "date" to Instant.now().minusSeconds(minutes * 60).toString(), "category" to category,
            "is_read" to read, "is_starred" to star)
        rows.add(row)
        bodies[id] = json("text" to text, "attachments" to JSONArray())
        return row
    }

    private fun attach(row: JSONObject, name: String, type: String, bytes: ByteArray) {
        val attachments = bodies.getValue(row.id).getJSONArray("attachments")
        val part = (attachments.length() + 1).toString()
        attachments.put(json("filename" to name, "type" to type, "part" to part, "size" to bytes.size))
        row.put("has_attachments", true)
        files["${row.id}/$part"] = bytes
    }

    override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
        if (automation.handles(path)) return automation.request(method, path, body ?: JSONObject())
        if (gtd.handles(path, method, body)) return gtd.request(path, method, body ?: JSONObject(), rows, account, prefs)
        val route = path.substringBefore('?')
        val data = body ?: JSONObject()
        val params = path.substringAfter('?', "").split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        val id = route.substringAfter("/mail/messages/").substringBefore('/')
        val message = rows.find { it.id == id }
        val ids = data.optJSONArray("ids") ?: JSONArray()
        val selected = rows.filter { row -> (0 until ids.length()).any { ids.getString(it) == row.id } }
        val ok = json("ok" to true)
        return when {
            route == "/accounts" -> JSONArray().put(JSONObject(account.toString()))
            route.startsWith("/accounts/studio") || route.startsWith("/mail/folders") || route == "/mail/mark-all-read" ||
                route == "/mail/mailbox-usage" || route == "/mail/cleanup-preview" ->
                directory.request(route, method, data, params, rows, account)
            route == "/auth/preferences" -> preferences(data)
            route == "/tags/definitions" && method == "GET" -> JSONArray(definitions)
            route == "/tags/definitions" -> data.with("id", (++serial).toString()).also { definitions.add(it) }
            route.startsWith("/tags/definitions/") -> {
                val tagId = route.substringAfterLast('/')
                val index = definitions.indexOfFirst { it.id == tagId }
                if (method == "DELETE") {
                    definitions.removeAt(index)
                    assigned.values.forEach { it.remove(tagId) }
                    ok
                } else data.with("id", tagId).also { definitions[index] = it }
            }
            route == "/tags/messages" -> JSONObject().apply {
                params["ids"].orEmpty().split(',').forEach { key ->
                    put(key, JSONArray(definitions.filter { it.id in assigned[key].orEmpty() }.map { it.with("tagId", it.id) }))
                }
            }
            route.startsWith("/tags/messages/") -> ok.also {
                val tags = assigned.getOrPut(route.split('/')[3]) { mutableSetOf() }
                val tag = route.substringAfterLast('/')
                if (data.optBoolean("applied")) tags.add(tag) else tags.remove(tag)
            }
            route == "/mail/category-counts" -> {
                val groups = rows.filter { it.str("folder") == "INBOX" }.groupBy { it.str("category") }
                json("counts" to JSONObject(groups.mapValues { (_, items) -> items.count { !it.read } }),
                    "totals" to JSONObject(groups.mapValues { it.value.size }))
            }
            route == "/mail/unread-counts" -> {
                val count = rows.count { !it.read && it.str("folder") == "INBOX" }
                json("total" to count, "byAccount" to json("studio" to count))
            }
            route == "/mail/messages" || route == "/search" -> list(params)
            route == "/mail/thread" -> json("messages" to JSONArray(rows.filter {
                it.str("thread_id") == params["id"]
            }.sortedBy { it.str("date") }.map { JSONObject(it.toString()) }))
            message != null && method == "GET" && route == "/mail/messages/$id" -> message
            route.endsWith("/copy") -> ok.also {
                val newId = (++serial).toString()
                rows.add(requireNotNull(message).with("id", newId).put("uid", serial).put("folder", data.str("folder")))
                bodies[newId] = bodies.getValue(id)
                files.filterKeys { it.startsWith("$id/") }.forEach { (path, bytes) -> files[newId + path.removePrefix(id)] = bytes }
            }
            route.endsWith("/body") -> bodies.getValue(id)
            route.endsWith("/bulk-read") -> ok.also { selected.forEach { it.put("is_read", data.getBoolean("read")) } }
            route.endsWith("/bulk-star") -> ok.also { selected.forEach { it.put("is_starred", data.getBoolean("starred")) } }
            route.endsWith("/bulk-move") -> ok.put("moved", ids).also { selected.forEach { it.put("folder", data.str("folder")) } }
            route.endsWith("/bulk-archive") -> ok.put("archived", ids).also { selected.forEach { it.put("folder", "Archive") } }
            route.endsWith("/bulk-delete") -> ok.put("deleted", ids).also {
                selected.forEach { if (it.str("folder") == "Trash") rows.remove(it) else it.put("folder", "Trash") }
            }
            route.endsWith("/snooze") && method == "PATCH" -> ok.also { result ->
                val until = data.str("until")
                val group = message?.str("snooze_group").orEmpty()
                rows.filter { row ->
                    if (group.isNotBlank()) row.str("snooze_group") == group else row.id == message?.id
                }.forEach { row -> row.put("snooze_until", until) }
                result.put("until", until)
            }
            route.endsWith("/snooze") -> ok.also {
                val until = data.str("until")
                val anchor = message
                val folder = anchor?.str("folder").orEmpty()
                val account = anchor?.str("account_id").orEmpty()
                val group = java.util.UUID.randomUUID().toString()
                val withIds = data.optJSONArray("with")?.let { array ->
                    (0 until array.length()).map { array.optString(it) }
                }.orEmpty()
                val companions = withIds.distinct()
                    .filter { it.isNotBlank() && it != anchor?.id }
                    .mapNotNull { id -> rows.find { it.id == id } }
                    .filter { row ->
                        anchor != null && row.str("account_id") == account && row.str("folder") == folder &&
                            !row.optBoolean("is_draft") && !row.str("folder").equals("Drafts", true)
                    }
                (listOfNotNull(anchor) + companions).distinctBy { it.id }.forEach { row ->
                    row.put("snooze_from", row.str("folder"))
                        .put("folder", "Snoozed")
                        .put("snooze_until", until)
                        .put("snooze_group", group)
                }
            }
            route.endsWith("/unsnooze") -> ok.also { result ->
                val group = message?.str("snooze_group").orEmpty()
                val waking = rows.filter { row ->
                    if (group.isNotBlank()) row.str("snooze_group") == group else row.id == message?.id
                }
                waking.forEach { row ->
                    row.put("folder", row.str("snooze_from").ifBlank { "INBOX" })
                    row.remove("snooze_until")
                    row.remove("snooze_group")
                    row.remove("snooze_from")
                }
                result.put("restored", waking.size).put("pending", 0)
            }
            route.endsWith("/ham") -> ok.also {
                message?.put("folder", "INBOX")
                message?.remove("snooze_until")
            }
            route.endsWith("/spam") -> ok.also { message?.put("folder", "Spam") }
            route.endsWith("/category") -> ok.also { message?.put("category", data.str("category")) }
            route.startsWith("/mail/sync") -> ok
            route == "/mail/scheduled" && method == "GET" -> json("messages" to JSONArray(scheduled))
            route == "/mail/scheduled" -> {
                val summary = json("subject" to data.str("subject"), "to" to data.optJSONArray("to"),
                    "snippet" to data.str("body").take(200))
                rows.removeAll { it.optInt("uid") == data.optJSONObject("draft")?.optInt("uid") && it.str("folder") == "Drafts" }
                json("id" to (++serial).toString(), "status" to "scheduled", "sendAt" to data.str("sendAt"),
                    "summary" to summary).also { scheduled.add(it) }
            }
            route.startsWith("/mail/scheduled/") -> scheduled.first { it.id == route.split('/')[3] }
                .put("status", if (route.endsWith("/cancel")) "cancelled" else "scheduled")
            route == "/mail/send" || route == "/mail/draft" -> writeMail(data, route.endsWith("draft"))
            route.startsWith("/contacts") && method != "GET" -> contact(method, route.substringAfterLast('/'), data)
            route == "/contacts" || route == "/search/contacts" -> {
                val found = contacts.filter { it.toString().contains(params["q"].orEmpty(), true) }
                val page = found.drop(params["offset"]?.toIntOrNull() ?: 0).take(50)
                val list = if (route == "/contacts") page else page.map {
                    json("name" to it.str("display_name"), "email" to it.str("primary_email"))
                }
                json("contacts" to JSONArray(list), "total" to found.size)
            }
            else -> throw IOException(tr("체험 모드에서 지원하지 않는 작업입니다."))
        }
    }

    private fun list(params: Map<String, String>): JSONObject {
        val folder = when (val value = params["folder"]) {
            "role:sent" -> "Sent"; "role:drafts" -> "Drafts"; "role:archive" -> "Archive"
            else -> value
        }
        val words = sampleSearchTerms(params["q"].orEmpty())
        val scope = words.firstOrNull { it.startsWith("in:") }?.substringAfter(':')
        val location = if (scope == "all") null else scope ?: folder
        val filtered = rows.filter { row ->
            (if (location != null) row.str("folder").equals(location, true) else row.str("folder") != "Trash") &&
                (params["unreadOnly"] != "true" || !row.read) &&
                (params["category"] == null || row.str("category") == params["category"]) &&
                words.all { word ->
                    val match = word.substringAfter(':')
                    when {
                        word.startsWith("in:") -> true
                        word.startsWith("from:") -> row.sender.contains(match, true) || row.str("from_email").contains(match, true)
                        word.startsWith("subject:") -> row.subject.contains(match, true)
                        word.startsWith("to:") -> row.str("to_addresses").contains(match, true)
                        word.startsWith("after:") -> row.str("date").take(10) >= match
                        word.startsWith("before:") -> row.str("date").take(10) < match
                        word == "is:unread" -> !row.read
                        word == "is:starred" -> row.starred
                        word == "has:attachment" -> row.optBoolean("has_attachments")
                        else -> listOf(row.sender, row.subject, row.str("from_email"), bodies[row.id]?.str("text").orEmpty())
                            .any { it.contains(word.substringAfter(':'), true) }
                    }
                }
        }
        val order = when (params["sort"]) { "subject" -> "subject"; "from" -> "from_name"; else -> "date" }
        val sorted = filtered.sortedBy { it.str(order) }.let { if (params["dir"] == "asc") it else it.reversed() }
            .sortedBy { if (params["starredFirst"] == "true" && it.starred) 0 else 1 }
        val grouped = if (params["threaded"] != "true") sorted else sorted.distinctBy {
            it.str("thread_id").ifBlank { it.id }
        }.map { row ->
            val key = row.str("thread_id")
            if (key.isBlank()) row else row.with("message_count", rows.count { it.str("thread_id") == key })
                .put("unread_count", sorted.count { it.str("thread_id") == key && !it.read })
        }
        val page = grouped.drop(params["offset"]?.toIntOrNull() ?: 0).take(params["limit"]?.toIntOrNull() ?: PAGE_SIZE)
        return json("messages" to JSONArray(page.map { JSONObject(it.toString()) }), "total" to grouped.size)
    }

    private fun writeMail(data: JSONObject, draft: Boolean): JSONObject {
        val rich = data.optBoolean("bodyIsHtml")
        val text = if (rich) composeDom(data.str("body")).wholeText() else data.str("body")
        val row = mail(tr("샘플 사용자"), "studio", data.str("subject"), text.take(130), text, 0)
            .put("folder", if (draft) "Drafts" else "Sent")
            .put("to_addresses", data.optJSONArray("to")).put("cc_addresses", data.optJSONArray("cc"))
        directory.decorate(row, data, account)
        bodies.getValue(row.id).put("bccAddresses", data.optJSONArray("bcc"))
            .put("text", text + data.str("quotedBody"))
        if (rich || data.str("quotedBodyHtml").isNotBlank()) {
            val html = if (rich) data.str("body") else htmlText(text).replace("\n", "<br>")
            bodies.getValue(row.id).put("html", html + data.str("quotedBodyHtml"))
        }
        data.optJSONArray("forwardedMessages")?.let { ids ->
            for (i in 0 until ids.length()) {
                val from = rows.firstOrNull { it.id == ids.getString(i) } ?: continue
                attach(row, "message.eml", "message/rfc822", ("Subject: " + from.subject + "\r\n\r\n" + bodies[from.id]?.str("text")).toByteArray())
            }
        }
        data.optJSONArray("attachments")?.objects()?.forEach {
            attach(row, it.str("filename"), it.str("contentType"),
                Base64.getDecoder().decode(it.str(if (draft) "contentBase64" else "content")))
        }
        data.optJSONArray("forwardedAttachments")?.objects()?.forEach { ref ->
            val source = ref.str("messageId")
            val part = ref.str("part")
            val file = bodies[source]?.optJSONArray("attachments")?.objects()?.find { it.str("part") == part }
            if (file != null) attach(row, file.str("filename"), file.str("type"), files.getValue("$source/$part"))
        }
        val old = data.optJSONObject("draft")?.optInt("uid") ?: data.optInt("existingUid")
        rows.removeAll { it.optInt("uid") == old && it.str("folder") == "Drafts" }
        return json("ok" to true, "uid" to row.optInt("uid"), "folder" to row.str("folder"), "messageId" to row.str("message_id"))
    }

    private fun contact(method: String, id: String, data: JSONObject): JSONObject {
        val row = contacts.find { it.id == id } ?: json("id" to (++serial).toString())
        if (method == "DELETE") contacts.remove(row)
        else {
            if (method == "POST") contacts.add(row)
            val fields = mapOf("displayName" to "display_name", "firstName" to "first_name", "lastName" to "last_name")
            data.keys().forEach { row.put(fields[it] ?: it, data.get(it)) }
            row.put("primary_email", row.optJSONArray("emails")?.optJSONObject(0)?.str("value"))
        }
        return json("ok" to true)
    }

    private fun preferences(data: JSONObject): JSONObject {
        data.keys().forEach { key ->
            if (key != "materialAppearance") prefs.put(key, data.get(key))
            else {
                val op = data.getJSONObject(key)
                val config = prefs.optJSONObject(key) ?: json("mode" to "shared", "shared" to JSONObject())
                val mobile = op.str("mode") == "separate"
                if (op.has("mode")) {
                    val from = config.getJSONObject(if (mobile) "shared" else "mobile")
                    config.put("mode", op.str("mode")).put(if (mobile) "mobile" else "shared", JSONObject(from.toString()))
                }
                op.optJSONObject("changes")?.let { changes ->
                    changes.keys().forEach { config.getJSONObject(op.str("target")).put(it, changes.get(it)) }
                }
                prefs.put(key, config)
            }
        }
        return JSONObject(prefs.toString())
    }

    override suspend fun download(path: String, output: OutputStream) {
        val id = path.substringAfter("/messages/").substringBefore('/')
        if (path.endsWith("raw.eml")) {
            val message = rows.first { it.id == id }
            output.write("From: ${message.str("from_email")}\r\nSubject: ${message.subject}\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n${bodies[id]?.str("text")}".toByteArray())
        } else output.write(files.getValue("$id/${path.substringAfterLast('/')}"))
    }
}
