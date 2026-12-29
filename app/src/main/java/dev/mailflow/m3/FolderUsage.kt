package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun validatedCleanupIds(preview: JSONObject, account: String, email: String): List<String> {
    val target = email.trim()
    require(target.isNotEmpty() && preview.str("accountId") == account &&
        preview.str("fromEmail").trim().equals(target, true)) {
        tr("정리할 메일 목록을 다시 불러오세요.")
    }
    val ids = preview.optJSONArray("ids")
        ?: throw IllegalArgumentException(tr("정리할 메일 목록을 다시 불러오세요."))
    val result = (0 until ids.length()).map { index -> (ids.opt(index) as? String).orEmpty() }
    require(result.none { it.isBlank() } && preview.has("count") && result.size == preview.optInt("count") &&
        result.distinct().size == result.size) {
        tr("정리할 메일 목록을 다시 불러오세요.")
    }
    return result
}

internal fun cleanupBloatPercent(inboxTotal: Int, bulkTotal: Int): Int =
    if (inboxTotal <= 0) 0 else ((bulkTotal.toDouble() / inboxTotal) * 100).roundToInt()

internal data class CleanupBatch(val fromEmail: String, val ids: List<String>)

/**
 * Validate each preview against the originally requested sender/account, then reject duplicate
 * ids across the whole batch before any combined archive/trash execution.
 */
internal fun cleanupPlan(account: String, previews: List<Pair<String, JSONObject>>): List<CleanupBatch> {
    require(account.isNotBlank()) { tr("정리할 메일 목록을 다시 불러오세요.") }
    val requested = mutableSetOf<String>()
    val seenIds = mutableSetOf<String>()
    val batches = mutableListOf<CleanupBatch>()
    for ((rawEmail, preview) in previews) {
        val email = rawEmail.trim()
        require(email.isNotEmpty() && requested.add(email.lowercase())) {
            tr("정리할 메일 목록을 다시 불러오세요.")
        }
        val ids = validatedCleanupIds(preview, account, email)
        for (id in ids) {
            require(seenIds.add(id)) { tr("정리할 메일 목록에 중복된 메일이 있습니다. 다시 불러오세요.") }
        }
        if (ids.isNotEmpty()) batches.add(CleanupBatch(email, ids))
    }
    return batches
}

internal fun cleanupSelectionCurrent(report: JSONObject?, emails: Collection<String>): Boolean {
    if (report == null || emails.isEmpty()) return false
    val current = report.optJSONArray("tier1Senders")?.objects().orEmpty()
        .map { it.str("fromEmail").trim().lowercase() }.toSet()
    return emails.all { it.trim().lowercase() in current }
}

internal fun cleanupKeywords(report: JSONObject): List<JSONObject> =
    report.optJSONArray("tier2Keywords")?.objects().orEmpty().filter { it.optInt("count") > 0 }

internal fun cleanupSenderLong(sender: JSONObject): String {
    val email = sender.str("fromEmail")
    val name = sender.str("fromName")
    return if (name.isNotBlank()) "$name <$email>" else email
}

private data class CleanupPending(
    val account: String,
    val plan: List<CleanupBatch>,
    val archive: Boolean,
    val senderLabel: String,
    val total: Int
)

@Composable
internal fun FolderUsage(
    mail: Mailbox, account: JSONObject, onAccountChange: ((String) -> Unit)? = null, back: () -> Unit
) {
    val key = account.id
    val activeAccount = rememberUpdatedState(key)
    var report by remember(key) { mutableStateOf<JSONObject?>(null) }
    var refresh by remember(key) { mutableIntStateOf(0) }
    var error by remember(key) { mutableStateOf("") }
    var processing by remember(key) { mutableStateOf(false) }
    var pending by remember(key) { mutableStateOf<CleanupPending?>(null) }
    var selected by remember(key) { mutableStateOf(emptySet<String>()) }
    var action by remember(key) { mutableStateOf("") }
    var actionInitialized by remember(key) { mutableStateOf(false) }
    var progress by remember(key) { mutableStateOf<Pair<Int, Int>?>(null) }
    var outcome by remember(key) { mutableStateOf("") }
    var outcomeError by remember(key) { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val id = encode(key)

    DisposableEffect(key) {
        onDispose {
            activeJob?.cancel()
            activeJob = null
        }
    }

    fun archiveUnavailableMessage() =
        tr("보관 폴더가 없어 보관 작업을 완료할 수 없습니다. 휴지통으로 이동을 명시적으로 선택하세요.")

    LaunchedEffect(refresh, key) {
        error = ""
        try {
            val data = mail.api.request("GET", "/mail/mailbox-usage?accountId=$id") as JSONObject
            if (activeAccount.value != key) return@LaunchedEffect
            report = data
            val canArchive = data.optBoolean("archiveAvailable", true)
            if (!actionInitialized) {
                action = if (canArchive) "archive" else "trash"
                actionInitialized = true
            } else if (action == "archive" && !canArchive) {
                // Never silently turn an in-progress Archive choice into Trash/deletion.
                action = ""
                pending = null
                outcome = archiveUnavailableMessage()
                outcomeError = true
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }

    fun preflight(list: List<JSONObject>) {
        if (processing || list.isEmpty()) return
        val requestedAccount = key
        val currentReport = report
        val chosenAction = action
        val emails = list.map { it.str("fromEmail").trim() }
        if (chosenAction != "archive" && chosenAction != "trash") {
            outcome = tr("정리 작업을 선택하세요.")
            outcomeError = true
            return
        }
        if (!cleanupSelectionCurrent(currentReport, emails)) {
            selected = emptySet()
            outcome = tr("선택한 발신자 정보가 바뀌었습니다. 다시 분석하세요.")
            outcomeError = true
            refresh++
            return
        }
        if (chosenAction == "archive" && currentReport?.optBoolean("archiveAvailable", true) != true) {
            action = ""
            outcome = archiveUnavailableMessage()
            outcomeError = true
            return
        }
        val archive = chosenAction == "archive"
        processing = true
        pending = null
        outcome = ""
        outcomeError = false
        activeJob = scope.launch {
            var cancelled = false
            try {
                val previews = mutableListOf<Pair<String, JSONObject>>()
                for (sender in list) {
                    if (activeAccount.value != requestedAccount) throw CancellationException()
                    val email = sender.str("fromEmail").trim()
                    val preview = mail.api.request("GET",
                        "/mail/cleanup-preview?accountId=${encode(requestedAccount)}&fromEmail=${encode(email)}") as JSONObject
                    previews.add(email to preview)
                }
                if (activeAccount.value != requestedAccount) throw CancellationException()
                val plan = cleanupPlan(requestedAccount, previews)
                if (plan.isEmpty()) {
                    mail.show(tr("정리할 메일이 없습니다."))
                    refresh++
                } else {
                    val latestReport = report
                    if (activeAccount.value != requestedAccount ||
                        !cleanupSelectionCurrent(latestReport, plan.map { it.fromEmail })) {
                        selected = emptySet()
                        outcome = tr("선택한 발신자 정보가 바뀌었습니다. 다시 분석하세요.")
                        outcomeError = true
                        refresh++
                    } else if (archive && latestReport?.optBoolean("archiveAvailable", true) != true) {
                        action = ""
                        outcome = archiveUnavailableMessage()
                        outcomeError = true
                        refresh++
                    } else {
                        val byEmail = list.associateBy { it.str("fromEmail").trim().lowercase() }
                        val labels = plan.map { byEmail[it.fromEmail.lowercase()]?.let(::cleanupSenderLong) ?: it.fromEmail }
                        val shown = labels.take(3).joinToString(", ")
                        val label = if (labels.size > 3) "$shown +${labels.size - 3}" else shown
                        pending = CleanupPending(requestedAccount, plan, archive, label, plan.sumOf { it.ids.size })
                    }
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Exception) {
                if (activeAccount.value == requestedAccount) {
                    mail.show(e.userMessage())
                    refresh++
                }
            } finally {
                if (!cancelled && activeAccount.value == requestedAccount) processing = false
            }
        }
    }

    fun runCleanup(data: CleanupPending) {
        if (processing) return
        if (activeAccount.value != data.account) {
            pending = null
            return
        }
        val expectedAction = if (data.archive) "archive" else "trash"
        val emails = data.plan.map { it.fromEmail }
        if (action != expectedAction || !cleanupSelectionCurrent(report, emails)) {
            pending = null
            outcome = tr("선택한 발신자 정보가 바뀌었습니다. 다시 분석하세요.")
            outcomeError = true
            refresh++
            return
        }
        if (data.archive && report?.optBoolean("archiveAvailable", true) != true) {
            // Archive became unavailable after confirmation: abort instead of falling back to delete.
            pending = null
            action = ""
            outcome = archiveUnavailableMessage()
            outcomeError = true
            refresh++
            return
        }
        val operation = if (data.archive) "archive" else "delete"
        val total = data.total
        processing = true
        pending = null
        progress = 0 to total
        outcome = ""
        outcomeError = false
        activeJob = scope.launch {
            var done = 0
            var failure: String? = null
            var cancelled = false
            try {
                // Only act on the validated confirmed snapshot. No subsequent arrivals are included.
                for (sender in data.plan) {
                    if (activeAccount.value != data.account) throw CancellationException()
                    if (action != expectedAction) {
                        failure = tr("정리 작업이 변경되었습니다.")
                        break
                    }
                    if (data.archive && report?.optBoolean("archiveAvailable", true) != true) {
                        failure = tr("보관 폴더가 없어 보관 작업을 중단했습니다.")
                        break
                    }
                    for (batch in sender.ids.chunked(500)) {
                        if (activeAccount.value != data.account) throw CancellationException()
                        if (action != expectedAction) {
                            failure = tr("정리 작업이 변경되었습니다.")
                            break
                        }
                        if (data.archive && report?.optBoolean("archiveAvailable", true) != true) {
                            failure = tr("보관 폴더가 없어 보관 작업을 중단했습니다.")
                            break
                        }
                        val result = mail.api.request("POST", "/mail/messages/bulk-$operation",
                            json("ids" to JSONArray(batch))) as JSONObject
                        val count = result.optJSONArray(if (data.archive) "archived" else "deleted")?.length() ?: 0
                        done += count
                        if (activeAccount.value == data.account) progress = done to total
                        if (count != batch.size) {
                            failure = tr("일부 메일을 처리하지 못했습니다.")
                            break
                        }
                    }
                    if (failure != null) break
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Exception) { failure = e.userMessage() }
            finally {
                if (!cancelled) {
                    if (activeAccount.value == data.account) {
                        processing = false
                        progress = null
                        val problem = failure
                        val message = if (problem == null) {
                            tr("메일 {1}개 중 {2}개를 처리했습니다.", total, done)
                        } else {
                            tr("{1}개 처리 후 중단되었습니다. {2}", done, problem)
                        }
                        outcome = message
                        outcomeError = problem != null
                        mail.show(message)
                        refresh++
                    }
                    mail.refresh()
                    mail.getFolders(data.account)
                }
            }
        }
    }

    Scaffold(topBar = {
        DirectoryBar(tr("받은편지함 정리"), { if (!processing) back() }) {
            BarIcon(Icons.Outlined.Refresh, tr("다시 분석"), !processing) { refresh++ }
        }
    }) { padding ->
        val data = report
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
            item {
                val choices = mail.accounts.filter { it.optBoolean("enabled", true) && it.id.isNotBlank() }
                    .associate { it.id to it.str("email_address").ifBlank { it.str("name") } }
                if (choices.size > 1 && onAccountChange != null) {
                    DirectoryChoice(tr("계정 선택"), key, choices, enabled = !processing && pending == null) { next ->
                        if (!processing && pending == null && next != key && next in choices) onAccountChange(next)
                    }
                } else Text(account.str("email_address"))
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                if (data == null && error.isBlank() || processing) LinearProgressIndicator(Modifier.fillMaxWidth())
                val current = progress
                if (processing) {
                    Text(if (current != null) tr("처리 중 {1}/{2}", current.first, current.second) else tr("확인 중…"),
                        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                }
                if (outcome.isNotBlank()) {
                    Text(outcome, Modifier.padding(top = 6.dp),
                        color = if (outcomeError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (data != null) {
                val senders = data.optJSONArray("tier1Senders")?.objects().orEmpty()
                val selectedSenders = senders.filter { it.str("fromEmail") in selected }
                val allSelected = senders.isNotEmpty() && selectedSenders.size == senders.size
                val archiveAvailable = data.optBoolean("archiveAvailable", true)
                item {
                    val inboxTotal = data.optInt("inboxTotal")
                    val bulkTotal = data.optInt("bulkTotal")
                    Text(tr("전체 {1}개 중 대량 메일 {2}개 ({3}%)", inboxTotal, bulkTotal,
                        cleanupBloatPercent(inboxTotal, bulkTotal)),
                        Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.titleMedium)
                    DirectorySection(tr("정리 작업"))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(action == "archive", { action = "archive" }, { Text(tr("보관처리(권장)")) },
                            enabled = !processing && archiveAvailable)
                        FilterChip(action == "trash", { action = "trash" }, { Text(tr("휴지통으로 이동")) },
                            enabled = !processing)
                    }
                    if (!archiveAvailable) {
                        RuleNote(tr("이 계정에는 보관 폴더가 없으므로 휴지통으로 이동만 가능합니다."))
                        Text(tr("휴지통이 없는 계정은 삭제한 메일을 복구할 수 없습니다."),
                            Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    DirectorySection(tr("대량 메일 발신자 상위 목록"))
                    RuleNote(tr("받은편지함에서 메일을 가장 많이 보낸 뉴스레터 및 마케팅 발신자입니다. 발신자 하나에 작업을 실행하면 그 발신자가 보낸 받은편지함 메일 전체가 선택한 작업으로 처리됩니다."))
                    if (senders.isEmpty()) Text(tr("대량 발신자를 찾을 수 없습니다."), Modifier.padding(vertical = 12.dp))
                }
                if (senders.isNotEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(allSelected, {
                                selected = if (it) senders.map { sender -> sender.str("fromEmail") }.toSet() else emptySet()
                            }, enabled = !processing)
                            Text(if (allSelected) tr("전체 선택 해제") else tr("모든 발신자 선택"),
                                Modifier.weight(1f).clickable(enabled = !processing, onClickLabel = null) {
                                    selected = if (allSelected) emptySet() else senders.map { sender -> sender.str("fromEmail") }.toSet()
                                })
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton({ preflight(selectedSenders) },
                                enabled = !processing && selectedSenders.isNotEmpty() && action.isNotBlank()) {
                                Text(when (action) {
                                    "archive" -> tr("보관 ({1})", selectedSenders.size)
                                    "trash" -> tr("휴지통으로 이동 ({1})", selectedSenders.size)
                                    else -> tr("작업 선택")
                                })
                            }
                        }
                    }
                    items(senders, key = { it.str("fromEmail") }) { sender ->
                        val email = sender.str("fromEmail")
                        val name = sender.str("fromName")
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(email in selected, { checked ->
                                selected = if (checked) selected + email else selected - email
                            }, enabled = !processing)
                            Column(Modifier.weight(1f).clickable(enabled = !processing) {
                                selected = if (email in selected) selected - email else selected + email
                            }) {
                                Text(name.ifBlank { email }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                                if (name.isNotBlank()) Text(email, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(sender.optInt("count").toString(), Modifier.padding(horizontal = 8.dp),
                                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton({ preflight(listOf(sender)) }, enabled = !processing && action.isNotBlank()) {
                                Text(when (action) {
                                    "archive" -> tr("보관")
                                    "trash" -> tr("휴지통으로 이동")
                                    else -> tr("작업 선택")
                                })
                            }
                        }
                    }
                }
                item {
                    DirectorySection(tr("일반적인 프로모션 용어"))
                    RuleNote(tr("이 용어를 검색하여 나머지 항목을 직접 검토하고 삭제하세요. 보낸 사람이 많으므로 삭제하기 전에 결과를 훑어보세요."))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        cleanupKeywords(data).forEach {
                            Text(tr("{1}  {2}개", it.str("keyword"), it.optInt("count")), Modifier.padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    DirectorySection(tr("나머지 청소하기"))
                    RuleNote(tr("그 외의 경우에는 보낸 사람이나 키워드로 검색하여 모두 선택하고 삭제하세요. 삭제된 항목은 항상 먼저 휴지통으로 이동하므로 비우기 전에 검토할 수 있습니다."))
                }
            }
        }
    }
    pending?.let { data ->
        AlertDialog(onDismissRequest = { if (!processing) pending = null },
            title = { Text(if (data.archive) tr("보관할까요?") else tr("휴지통으로 이동할까요?")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(if (data.archive)
                        tr("받은편지함에 있는 {1}의 메시지 {2}개를 모두 보관하시겠습니까? 보관 폴더에 남아 있으며 검색 가능한 상태로 유지됩니다.",
                            data.senderLabel, data.total)
                    else tr("받은편지함에 있는 {1}의 메시지 {2}개를 모두 휴지통으로 이동하시겠습니까? 휴지통을 비울 때까지 휴지통에서 복구할 수 있습니다.",
                        data.senderLabel, data.total))
                    if (!data.archive) {
                        Text(tr("휴지통이 없는 계정은 삭제한 메일을 복구할 수 없습니다."),
                            Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton({ runCleanup(data) }) {
                    if (data.archive) Text(tr("보관"))
                    else Text(tr("휴지통으로 이동"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton({ pending = null }) { Text(tr("취소")) } })
    }
}
