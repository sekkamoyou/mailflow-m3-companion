package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

internal val ruleFields get() = linkedMapOf(
    "from" to tr("보낸 사람"), "to" to tr("받는 사람"), "subject" to tr("제목"), "body" to tr("본문"),
    "header" to tr("헤더"), "has_attachment" to tr("첨부파일 있음"), "read_status" to tr("읽음 상태")
)

internal val ruleOperators get() = linkedMapOf(
    "contains" to tr("포함"), "not_contains" to tr("포함하지 않음"), "equals" to tr("일치"),
    "starts_with" to tr("시작 문자"), "ends_with" to tr("끝 문자"), "regex" to tr("정규식")
)

internal val ruleActions get() = linkedMapOf(
    "mark_read" to tr("읽음으로 표시"), "star" to tr("별표 추가"), "notify" to tr("알림 받기"),
    "set_category" to tr("카테고리 지정"), "apply_label" to tr("라벨 적용"), "forward" to tr("전달"),
    "move" to tr("폴더로 이동"), "archive" to tr("보관"), "delete" to tr("삭제")
)
internal val destinations get() = setOf("move", "archive", "delete")

internal data class RuleCondition(
    val field: String = "from", val operator: String = "contains", val value: String = "", val header: String = ""
) {
    fun payload(): JSONObject {
        require(field in ruleFields) { tr("조건을 다시 선택하세요.") }
        val out = json("field" to field)
        if (field == "has_attachment") return out
        require(value.isNotBlank()) { tr("조건 값을 입력하세요.") }
        out.put("value", value)
        if (field == "read_status") {
            require(value == "read" || value == "unread") { tr("읽음 상태를 선택하세요.") }
            return out
        }
        require(operator in ruleOperators) { tr("비교 방식을 선택하세요.") }
        if (operator == "regex") {
            require(field == "header") { tr("정규식은 헤더 조건에서만 사용할 수 있습니다.") }
            if (dangerousRuleRegex(value)) {
                throw IllegalArgumentException(tr("정규식이 올바르지 않거나 너무 복잡합니다."))
            }
        }
        out.put("operator", operator)
        if (field == "header") {
            require(header.isNotBlank() && header.none { it == '\r' || it == '\n' }) { tr("헤더 이름을 입력하세요.") }
            out.put("headerName", header.trim())
        }
        return out
    }
}

// Mirrors backend inboxRules.isDangerousRegex: user patterns run synchronously on the
// server for every incoming message, so reject invalid or catastrophic shapes locally.
internal fun dangerousRuleRegex(src: String): Boolean {
    if (src.isEmpty() || src.length > 200) return true
    if (Regex("""\(.*[+*]\).*[+*]|\(.*\|.*\).*[+*]""").containsMatchIn(src)) return true
    val groupHasQuant = ArrayDeque<Boolean>()
    var i = 0
    while (i < src.length) {
        val c = src[i]
        if (c == '\\') { i += 2; continue }
        if (c == '[') {
            i++
            while (i < src.length && src[i] != ']') {
                if (src[i] == '\\') i++
                i++
            }
            i++
            continue
        }
        if (c == '(') { groupHasQuant.addLast(false); i++; continue }
        if (c == '*' || c == '+' || c == '{' || c == '?') {
            if (groupHasQuant.isNotEmpty()) groupHasQuant[groupHasQuant.lastIndex] = true
            i++
            continue
        }
        if (c == ')') {
            val inner = groupHasQuant.removeLastOrNull() ?: false
            val next = src.getOrNull(i + 1)
            if (inner && (next == '*' || next == '+' || next == '{' || next == '?')) return true
        }
        i++
    }
    return runCatching { Regex(src) }.isFailure
}

internal fun ruleFormForSender(sender: String, senderName: String = ""): RuleForm {
    val value = sender.trim()
    if (value.isEmpty()) return RuleForm()
    return RuleForm(name = senderName.trim().ifBlank { value }, conditions = listOf(
        RuleCondition(operator = if (value.matches(directoryAddress)) "equals" else "contains", value = value)
    ))
}

internal fun ruleFolderLabel(folder: JSONObject): String {
    val path = folder.str("path")
    val delimiter = folder.str("delimiter").ifBlank { "/" }
    val name = folder.str("name").ifBlank { path.substringAfterLast(delimiter).ifBlank { path } }
    val suffix = delimiter + name
    val parent = if (name.isNotBlank() && path.endsWith(suffix)) path.dropLast(suffix.length) else ""
    return if (parent.isBlank()) name else parent.split(delimiter).filter { it.isNotBlank() }.joinToString(" / ") + " / $name"
}

internal fun ruleFolderOptions(folders: List<JSONObject>?): Map<String, String> =
    folders.orEmpty().filter { it.str("path").isNotBlank() && !it.str("path").equals("INBOX", true) }
        .associate { it.str("path") to ruleFolderLabel(it) }

// The editor mirrors the web openEdit step: keep the first destination action only and drop
// a stored Move when the rule no longer has an account to resolve its folder path.
internal fun storedRuleActions(account: String, rows: List<JSONObject>): Map<String, String> {
    var destinationSeen = false
    val actions = linkedMapOf<String, String>()
    for (row in rows) {
        val type = row.str("type")
        if (type in destinations) {
            if (destinationSeen) continue
            destinationSeen = true
        }
        if (type == "move" && account.isBlank()) continue
        actions[type] = row.str("value")
    }
    return actions
}

internal data class RuleForm(
    val id: String = "",
    val name: String = "",
    val account: String = "",
    val logic: String = "AND",
    val conditions: List<RuleCondition> = listOf(RuleCondition()),
    val actions: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val stopProcessing: Boolean = false
) {
    constructor(row: JSONObject) : this(
        row.id, row.str("name"), row.str("account_id"), row.str("condition_logic").ifBlank { "AND" },
        row.optJSONArray("conditions")?.objects().orEmpty().map {
            RuleCondition(it.str("field"), it.str("operator").ifBlank { "contains" }, it.str("value"), it.str("headerName"))
        },
        storedRuleActions(row.str("account_id"), row.optJSONArray("actions")?.objects().orEmpty()),
        row.optBoolean("enabled", true), row.optBoolean("stop_processing")
    )

    fun changeAccount(id: String) = copy(account = id, actions = actions - "move")

    fun toggleAction(type: String, checked: Boolean): RuleForm {
        if (!checked) return copy(actions = actions - type)
        val retained = if (type in destinations) actions - destinations else actions
        return copy(actions = retained + (type to if (type == "set_category") "primary" else ""))
    }

    val warning get() = if (!enabled) "" else listOfNotNull(
        actions["forward"]?.let { tr("조건에 맞는 메일과 첨부파일이 {1} 주소로 전달됩니다.", it) },
        tr("조건에 맞는 메일이 자동으로 삭제됩니다.").takeIf { "delete" in actions }
    ).joinToString("\n")

    fun payload(): JSONObject {
        require(name.isNotBlank() && conditions.isNotEmpty() && actions.isNotEmpty()) { tr("이름, 조건 및 작업을 모두 지정하세요.") }
        require(logic == "AND" || logic == "OR") { tr("조건 결합 방식을 확인하세요.") }
        require(actions.keys.count { it in destinations } <= 1) { tr("이동, 보관, 삭제 중 한 가지만 선택하세요.") }
        val operations = actions.map { (type, raw) ->
            val value = raw.trim()
            require(type in ruleActions) { tr("지원하지 않는 작업입니다.") }
            when (type) {
                "move" -> require(account.isNotBlank() && value.isNotBlank()) { tr("계정과 이동할 폴더를 선택하세요.") }
                "forward" -> require(Regex("""[^\s@<>(),;:\p{Cc}]+@[^\s@<>(),;:\p{Cc}]+\.[^\s@<>(),;:\p{Cc}]+""").matches(value)) {
                    tr("전달할 이메일 주소 한 개를 입력하세요.")
                }
                "set_category" -> require(value in categories) { tr("카테고리를 선택하세요.") }
                "apply_label" -> {
                    val parts = value.split('/')
                    require(value.length in 1..100 && value.none { it in "*%\\" || it.code < 32 || it.code == 127 }
                        && parts.none { it.isBlank() || it == "." || it == ".." } && !parts.first().trim().equals("INBOX", true)) {
                        tr("라벨 이름을 확인하세요. INBOX 또는 특수 문자(*, %, \\)를 사용할 수 없습니다.")
                    }
                }
            }
            json("type" to type).apply { if (value.isNotEmpty()) put("value", value) }
        }
        return json("name" to name.trim(), "accountId" to account.ifEmpty { null }, "conditionLogic" to logic,
            "conditions" to JSONArray(conditions.map { it.payload() }), "actions" to JSONArray(operations),
            "enabled" to enabled, "stopProcessing" to stopProcessing)
    }
}
