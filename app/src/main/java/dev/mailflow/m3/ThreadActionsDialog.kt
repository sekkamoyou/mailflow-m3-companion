package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
internal fun ThreadActionDialog(mail: Mailbox, anchor: JSONObject, close: () -> Unit) {
    val account = anchor.str("account_id")
    val query = remember { mail.readerQueryFor(anchor) }
    val folder = if (query.search.isBlank() && query.folder != "Snoozed") query.folder else anchor.str("folder")
    val unified = query.account.isBlank()
    var all by remember { mutableStateOf(unified) }
    val request = ThreadScope(anchor.str("thread_id"), anchor.id, if (all) "" else account, folder, unified)
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    var action by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    val labels = mail.accounts.associate { it.id to it.str("email_address") }
    LaunchedEffect(anchor.id) {
        try {
            val found = request.read(mail.api)
            if (found.none { it.id == anchor.id && it.str("account_id") == account }) {
                error = tr("선택한 메일이 대화에 없습니다. 목록을 새로고침하세요.")
            } else rows = found
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    LaunchedEffect(rows) {
        rows?.map { it.str("account_id") }?.distinct()?.filter { mail.folders[it] == null }
            ?.forEach { mail.getFolders(it) }
    }
    val choices = threadLabels.keys.associateWith { name ->
        val targets = request.targets(rows.orEmpty(), name, mail.accounts, mail.folders)
        if (name == "spam") targets.filter { mail.spamPaths(it.str("account_id"))?.isNotEmpty() == true } else targets
    }
    val back = { action = ""; target = "" }
    if (action.isEmpty()) {
        AlertDialog(onDismissRequest = close, title = { Text(tr("대화 작업")) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(anchor.subject, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                when {
                    error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
                    rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        if (unified && rows.orEmpty().any { it.str("account_id") != account }) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(!all, { all = false }, { Text(tr("현재 계정")) })
                                FilterChip(all, { all = true }, { Text(tr("모든 계정")) })
                            }
                        }
                        Text(if (all) tr("모든 계정의 사본을 대상으로 합니다.") else labels[account].orEmpty(),
                            style = MaterialTheme.typography.bodySmall)
                        Text(tr("임시 메일과 일반 메일은 별도로 처리합니다. 보관은 보고 있는 폴더에만 적용됩니다."),
                            style = MaterialTheme.typography.bodyMedium)
                        for ((name, label) in threadLabels) {
                            val count = choices.getValue(name).size
                            val icon = when (name) {
                                "archive" -> Icons.Outlined.Archive
                                "move" -> Icons.AutoMirrored.Outlined.DriveFileMove
                                "snooze" -> Icons.Outlined.Schedule
                                "spam" -> Icons.Outlined.Report
                                else -> Icons.Outlined.Delete
                            }
                            TextButton({ action = name }, Modifier.fillMaxWidth(),
                                enabled = count > 0) {
                                Icon(icon, null)
                                Spacer(Modifier.width(12.dp))
                                Text(label, Modifier.weight(1f))
                                Text(tr("{1}개", count))
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(close) { Text(tr("닫기")) } })
        return
    }
    val targets = choices.getValue(action)
    if (action == "snooze" && target.isBlank()) {
        SnoozePicker(back) { target = it.toString() }
        return
    }
    if (action == "move" && target.isBlank() && targets.isNotEmpty()) {
        MailFolderDialog(mail, targets, "threadMove", back, onGtdClassified = close) { target = it }
        return
    }
    val label = threadLabels.getValue(action)
    val selectedAction = action
    val selectedTarget = target
    AlertDialog(onDismissRequest = back, title = { Text(tr("대화에서 메일 {1}개 {2}", targets.size, label)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (selectedAction) {
                    "snooze" -> Text(tr("같은 계정의 받은편지함에 있는 대화 메일을 {1}에 다시 알립니다.", messageDate(selectedTarget, true)))
                    "archive" -> Text(tr("표시된 폴더의 메일을 보관함으로 이동합니다."))
                    "move" -> Text(tr("‘{1}’ 폴더로 이동합니다.", folderName(selectedTarget)))
                    "spam" -> Text(tr("직접 보낸 메일을 제외하고 스팸으로 신고합니다."))
                    "delete" -> Text(tr("임시 메일이나 휴지통의 메일, 휴지통이 없는 계정의 메일은 영구 삭제될 수 있습니다."),
                        color = MaterialTheme.colorScheme.error)
                }
                for ((id, members) in targets.groupBy { it.str("account_id") }) {
                    Text(labels[id].orEmpty(), style = MaterialTheme.typography.titleSmall)
                    Text(members.groupingBy { it.str("folder") }.eachCount().entries.joinToString(" · ") {
                        tr("{1} {2}개", folderName(it.key), it.value)
                    }, style = MaterialTheme.typography.bodyMedium)
                }
                if (targets.isEmpty()) Text(tr("처리할 수 있는 메일이 없습니다."))
            }
        },
        confirmButton = {
            TextButton({
                mail.actOnThread(request, selectedAction, targets, selectedTarget)
                close()
            }, enabled = targets.isNotEmpty() && !mail.mutating) { Text(label) }
        },
        dismissButton = { TextButton(back) { Text(tr("취소")) } })
}
