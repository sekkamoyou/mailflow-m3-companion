package dev.mailflow.m3

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

// Switching a condition's field mirrors the web editor: the header name is dropped unless it is
// still a header, regex remains header-only, and special fields reset their value appropriately.
internal fun ruleConditionForField(condition: RuleCondition, field: String): RuleCondition {
    val operator = when {
        field != "header" && condition.operator == "regex" -> "contains"
        condition.operator.isBlank() -> "contains"
        else -> condition.operator
    }
    val value = when {
        field == "read_status" ->
            if (condition.field == "read_status" && condition.value in setOf("read", "unread")) condition.value else "unread"
        field == "has_attachment" -> ""
        condition.field == "read_status" || condition.field == "has_attachment" -> ""
        else -> condition.value
    }
    val header = if (field == "header") condition.header else ""
    return RuleCondition(field = field, operator = operator, value = value, header = header)
}

internal fun reorderedRules(rules: List<JSONObject>, from: Int, to: Int): List<JSONObject> {
    if (from !in rules.indices || to !in rules.indices || from == to) return rules
    return rules.toMutableList().apply { add(to, removeAt(from)) }
}

/** Final id order after dropping [dragged] before or after [target]; null when no move applies. */
internal fun ruleReorderIds(ids: List<String>, dragged: String, target: String, after: Boolean): List<String>? {
    if (dragged == target || dragged !in ids || target !in ids) return null
    val rest = ids.filterNot { it == dragged }
    val pivot = rest.indexOf(target)
    if (pivot < 0) return null
    return rest.toMutableList().apply { add(pivot + if (after) 1 else 0, dragged) }
}

internal fun ruleMovedByIds(rules: List<JSONObject>, ids: List<String>): List<JSONObject> {
    val byId = rules.associateBy { it.id }
    return ids.mapNotNull { byId[it] }
}

internal class RuleDragState {
    var dragId by mutableStateOf<String?>(null)
        private set
    var dragY by mutableFloatStateOf(0f)
        private set
    var dropTarget by mutableStateOf<Pair<String, Boolean>?>(null)
        private set
    val bounds = mutableStateMapOf<String, Rect>()
    var order: List<String> = emptyList()

    fun start(id: String, y: Float) {
        dragId = id
        dragY = y
        dropTarget = null
    }

    fun move(deltaY: Float) {
        val dragged = dragId ?: return
        dragY += deltaY
        val target = order.firstOrNull { id ->
            id != dragged && bounds[id]?.let { rect -> dragY >= rect.top && dragY <= rect.bottom } == true
        }
        dropTarget = target?.let { id ->
            val rect = bounds.getValue(id)
            id to (dragY > rect.center.y)
        }
    }

    fun clear() {
        dragId = null
        dragY = 0f
        dropTarget = null
    }
}

@Composable
fun RulesScreen(mail: Mailbox, back: () -> Unit, sender: String = "") {
    val work = rememberRuleWork(mail)
    val run = remember(mail) { RuleRun.tracker(mail) }
    LaunchedEffect(mail) { RuleRun.bind(mail) }
    val initialEntry = LocalSettingsEntry.current
    var rules by remember { mutableStateOf(emptyList<JSONObject>()) }
    var draft by remember { mutableStateOf(ruleFormForSender(sender, GtdRulePrefill.nameFor(sender)).takeIf { sender.isNotBlank() }) }
    var sieve by rememberSaveable { mutableStateOf(initialEntry == "rules-sieve") }
    var runFocus by rememberSaveable { mutableStateOf(initialEntry == "rules-run") }
    var scope by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    val drag = remember { RuleDragState() }
    suspend fun load() { rules = (mail.api.request("GET", "/rules") as JSONArray).objects() }
    LaunchedEffect(mail, sieve) { if (!sieve) work.attempt { load() } }
    SideEffect { drag.order = rules.map { it.id } }
    LaunchedEffect(runFocus, rules.size, work.busy) {
        if (!runFocus || work.busy) return@LaunchedEffect
        var frames = 0
        while (scroll.maxValue == Int.MAX_VALUE && frames < 20) {
            withFrameNanos { }
            frames++
        }
        if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
        runFocus = false
    }

    if (sieve) {
        SieveScreen(mail) { sieve = false }
        return
    }
    draft?.let { original ->
        RuleEditor(mail, original, { draft = null }) { row ->
            rules = if (original.id.isEmpty()) rules + row else rules.map { if (it.id == row.id) row else it }
            draft = null
        }
        return
    }

    fun applyOrder(next: List<JSONObject>) {
        if (work.busy || next == rules) return
        val before = rules
        rules = next
        work.run {
            try {
                mail.api.request("PATCH", "/rules/reorder", json("ids" to JSONArray(next.map { it.id })))
            } catch (e: CancellationException) {
                rules = before
                throw e
            } catch (e: Exception) {
                rules = before
                throw e
            }
        }
    }
    fun reorder(from: Int, to: Int) = applyOrder(reorderedRules(rules, from, to))
    fun finishRuleDrag() {
        val dragged = drag.dragId
        val target = drag.dropTarget
        drag.clear()
        if (dragged == null || target == null || work.busy) return
        val nextIds = ruleReorderIds(rules.map { it.id }, dragged, target.first, target.second) ?: return
        applyOrder(ruleMovedByIds(rules, nextIds))
    }

    RulePanel(tr("메일 규칙"), work, back, scrollState = scroll, actions = {
        IconButton({ work.run { load() } }, enabled = !work.busy) { Icon(Icons.Outlined.Refresh, tr("새로고침")) }
        IconButton({ draft = RuleForm() }, enabled = !work.busy) { Icon(Icons.Outlined.Add, tr("규칙 추가")) }
    }) {
        OutlinedCard(onClick = { sieve = true }, Modifier.fillMaxWidth(), enabled = !work.busy) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.FilterAlt, null)
                Text(tr("서버 필터 · Sieve"), Modifier.weight(1f).padding(horizontal = 12.dp))
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
            }
        }
        DirectorySection(tr("받은편지함 규칙"))
        RuleNote(tr("새 메일에 위에서 아래 순서로 적용합니다. 순서를 바꾸려면 규칙 옆의 화살표를 누르세요."))
        if (rules.isEmpty() && !work.busy && work.error.isBlank()) {
            FilledTonalButton({ draft = RuleForm() }) { Text(tr("첫 규칙 만들기")) }
        }
        rules.forEachIndexed { index, row ->
            key(row.id) {
                val rule = remember(row) { RuleForm(row) }
                val dropHere = drag.dropTarget?.takeIf { it.first == rule.id }
                Column(Modifier.fillMaxWidth().onGloballyPositioned { drag.bounds[rule.id] = it.boundsInRoot() }) {
                    if (dropHere?.second == false) {
                        HorizontalDivider(Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.primary, thickness = 2.dp)
                    }
                    OutlinedCard(onClick = { draft = rule }, modifier = Modifier.fillMaxWidth(), enabled = !work.busy) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (rules.size > 1) {
                                Box(
                                    Modifier.size(32.dp)
                                        .pointerInput(rule.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    drag.start(rule.id, drag.bounds[rule.id]?.center?.y ?: 0f)
                                                },
                                                onDrag = { change, amount ->
                                                    change.consume()
                                                    drag.move(amount.y)
                                                },
                                                onDragEnd = { finishRuleDrag() },
                                                onDragCancel = { finishRuleDrag() }
                                            )
                                        }
                                        .semantics { contentDescription = tr("끌어서 규칙 순서 변경") },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Outlined.DragIndicator, null, Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .4f))
                                }
                            }
                            Box(Modifier.weight(1f)) {
                                DirectorySwitch(rule.name, rule.enabled, !work.busy) { enable ->
                                    val next = rule.copy(enabled = enable)
                                    val update: suspend () -> Unit = {
                                        val saved = mail.api.request("PUT", "/rules/${encode(rule.id)}", next.payload()) as JSONObject
                                        rules = rules.map { if (it.id == rule.id) saved else it }
                                    }
                                    if (next.warning.isEmpty()) work.run(update)
                                    else work.ask(tr("규칙을 사용할까요?"), next.warning, tr("사용"), update)
                                }
                            }
                        }
                        Text(mail.ruleAccounts()[rule.account].orEmpty(), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary)
                        Text(rule.conditions.joinToString(if (rule.logic == "OR") tr(" 또는 ") else tr(" 및 ")) {
                            listOfNotNull(ruleFields[it.field], it.header.ifBlank { null },
                                when (it.field) {
                                    "has_attachment" -> null
                                    "read_status" -> if (it.value == "read") tr("읽음") else tr("안 읽음")
                                    else -> "${ruleOperators[it.operator]} · ${it.value}"
                                }).joinToString(" ")
                        }, style = MaterialTheme.typography.bodyMedium)
                        Text(rule.actions.entries.joinToString { (type, value) ->
                            val detail = when {
                                value.isEmpty() -> ""
                                type == "set_category" -> categories[value] ?: value
                                else -> value
                            }
                            ruleActions[type].orEmpty() + if (detail.isNotEmpty()) " · $detail" else ""
                        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        row.optJSONObject("label_failures")?.let { failures ->
                            for (account in failures.keys()) {
                                val details = failures.optJSONObject(account)
                                Text(tr("{1} · 라벨 적용 실패", mail.ruleAccounts()[account].orEmpty()),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                if (details != null) Text(
                                    listOf(details.str("label"), details.str("error"), messageDate(details.str("at"), true))
                                        .filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton({ reorder(index, index - 1) }, enabled = index > 0 && !work.busy) {
                                Icon(Icons.Outlined.ArrowUpward, tr("위로 이동"))
                            }
                            IconButton({ reorder(index, index + 1) }, enabled = index < rules.lastIndex && !work.busy) {
                                Icon(Icons.Outlined.ArrowDownward, tr("아래로 이동"))
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton({ draft = rule }, enabled = !work.busy) { Text(tr("수정")) }
                            IconButton({
                                work.ask(tr("규칙을 삭제할까요?"), rule.name, tr("삭제")) {
                                    mail.api.request("DELETE", "/rules/${encode(rule.id)}")
                                    rules = rules.filterNot { it.id == rule.id }
                                }
                            }, enabled = !work.busy) { Icon(Icons.Outlined.Delete, tr("규칙 삭제")) }
                        }
                    }
                    }
                    if (dropHere?.second == true) {
                        HorizontalDivider(Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.primary, thickness = 2.dp)
                    }
                }
            }
        }
        if (rules.isNotEmpty()) {
            DirectorySection(tr("기존 메일에 적용"))
            DirectoryChoice(tr("받은편지함"), scope, mail.ruleAccounts(), !work.busy) { scope = it }
            if (mail.api.demo) RuleNote(tr("체험 모드에서는 규칙을 실제로 실행하지 않습니다."))
            else FilledTonalButton({
                work.ask(tr("활성 규칙을 실행할까요?"),
                    tr("{1}의 받은편지함에 적용됩니다. 메일이 이동, 삭제 또는 전달될 수 있습니다.", mail.ruleAccounts()[scope]), tr("실행")) {
                    RuleRun.bind(mail)
                    RuleRun.start(mail)
                    try {
                        mail.api.request("POST", "/rules/run", if (scope.isEmpty()) JSONObject() else json("accountId" to scope))
                    } catch (e: CancellationException) {
                        run.failed("")
                        throw e
                    } catch (e: Exception) {
                        run.failed(ruleRunFailure(e))
                    }
                }
            }, enabled = !work.busy && !run.running && rules.any { it.optBoolean("enabled") }) {
                Text(if (run.running) tr("실행 중…") else tr("규칙 실행"))
            }
            if (run.running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                RuleNote(tr("백그라운드에서 실행 중 — 완료되면 알림을 받게 됩니다."))
            }
            run.result?.let {
                RuleNote(ruleRunMessage(it))
            }
            if (run.error.isNotBlank()) {
                Text(run.error, Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun RuleEditor(mail: Mailbox, original: RuleForm, close: () -> Unit, saved: (JSONObject) -> Unit) {
    val work = rememberRuleWork(mail)
    var form by remember(original) { mutableStateOf(original) }
    val edit = !work.busy
    val create = form.id.isBlank()
    LaunchedEffect(form.account) {
        if (form.account.isNotBlank()) mail.getFolders(form.account)
    }
    fun submit() {
        val action: suspend () -> Unit = {
            val path = if (create) "/rules" else "/rules/${encode(form.id)}"
            saved(mail.api.request(if (create) "POST" else "PUT", path, form.payload()) as JSONObject)
        }
        if (form.warning.isEmpty()) work.run(action)
        else work.ask(tr("규칙을 저장할까요?"), form.warning, tr("저장"), action)
    }
    RulePanel(if (create) tr("새 규칙") else tr("규칙 수정"), work, close, dirty = form != original, actions = {
        TextButton(::submit, enabled = edit && (create || form != original)) { Text(tr("저장")) }
    }) {
        DirectoryField(tr("규칙 이름"), form.name, edit) { form = form.copy(name = it) }
        DirectoryChoice(tr("적용 계정"), form.account, mail.ruleAccounts(), edit) { form = form.changeAccount(it) }
        DirectorySwitch(tr("규칙 사용"), form.enabled, edit) { form = form.copy(enabled = it) }
        DirectorySection(tr("조건"))
        DirectoryChoice(tr("다음 조건을 만족할 때"), form.logic, mapOf("AND" to tr("모든 조건"), "OR" to tr("하나 이상의 조건")), edit) {
            form = form.copy(logic = it)
        }
        form.conditions.forEachIndexed { index, condition ->
            fun update(next: RuleCondition) {
                form = form.copy(conditions = form.conditions.toMutableList().apply { set(index, next) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    DirectoryChoice(tr("조건 {1}", index + 1), condition.field, ruleFields, edit) { field ->
                        update(ruleConditionForField(condition, field))
                    }
                }
                if (form.conditions.size > 1) IconButton({
                    form = form.copy(conditions = form.conditions.filterIndexed { i, _ -> i != index })
                }, enabled = edit) { Icon(Icons.Outlined.RemoveCircleOutline, tr("조건 삭제")) }
            }
            when (condition.field) {
                "has_attachment" -> Unit
                "read_status" -> {
                    DirectoryChoice(tr("읽음 상태"), condition.value, mapOf("read" to tr("읽음"), "unread" to tr("안 읽음")), edit) {
                        update(condition.copy(value = it))
                    }
                    RuleNote(tr("읽기 상태 규칙은 기존 메일에 대해 규칙을 실행할 때 가장 유용합니다. 새로 도착한 메시지는 항상 읽지 않은 상태입니다."))
                }
                else -> {
                    if (condition.field == "header") DirectoryField(tr("헤더 이름"), condition.header, edit) { update(condition.copy(header = it)) }
                    val operators = if (condition.field == "header") ruleOperators else ruleOperators - "regex"
                    DirectoryChoice(tr("비교 방식"), condition.operator, operators, edit) { update(condition.copy(operator = it)) }
                    DirectoryField(tr("조건 값"), condition.value, edit) { update(condition.copy(value = it)) }
                    if (condition.field == "body") {
                        RuleNote(tr("본문 규칙은 메시지 본문이 이미 다운로드된 경우에만 실행됩니다. 메시지가 도착했을 때 본문을 아직 가져오지 않은 경우 규칙을 건너뛰고 메시지는 받은편지함에 유지됩니다. 본문 규칙은 소급 적용되지 않습니다."))
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
        }
        TextButton({ form = form.copy(conditions = form.conditions + RuleCondition()) }, enabled = edit) { Text(tr("조건 추가")) }
        DirectorySection(tr("작업"))
        ruleActions.forEach { (type, label) ->
            val checked = type in form.actions
            val enabled = edit && (type != "move" || form.account.isNotEmpty())
            val value = form.actions[type].orEmpty()
            fun change(next: String) { form = form.copy(actions = form.actions + (type to next)) }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, enabled = enabled, role = Role.Checkbox) {
                form = form.toggleAction(type, it)
            }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked, onCheckedChange = null, enabled = enabled)
                Text(if (type == "move" && form.account.isEmpty()) tr("{1} (계정 선택 필요)", label) else label,
                    Modifier.padding(start = 12.dp), color = if (enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(checked) {
                when (type) {
                    "forward" -> DirectoryField(tr("전달할 이메일"), value, edit, keyboard = KeyboardType.Email, onChange = ::change)
                    "set_category" -> DirectoryChoice(tr("카테고리"), value, categories, edit, ::change)
                    "apply_label" -> DirectoryField(tr("라벨 이름"), value, edit, onChange = ::change)
                    "move" -> {
                        val options = ruleFolderOptions(mail.folders[form.account])
                        if (options.isEmpty()) DirectoryField(tr("폴더 경로"), value, edit, onChange = ::change)
                        else DirectoryChoice(tr("이동할 폴더"), value, mapOf("" to tr("폴더를 선택하세요…")) + options, edit, ::change)
                    }
                }
            }
        }
        HorizontalDivider()
        DirectorySwitch(tr("일치하면 이후 규칙 실행 중지"), form.stopProcessing, edit) { form = form.copy(stopProcessing = it) }
    }
}
