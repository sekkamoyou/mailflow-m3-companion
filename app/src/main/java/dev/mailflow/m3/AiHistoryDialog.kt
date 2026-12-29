package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AiHistoryButton(
    history: AiHistory, messageId: String? = null,
    applyLabel: String? = null, initiallyOpen: Boolean = false, apply: (String) -> Unit = {}
) {
    val records = history.records.filter { messageId == null || it.messageId == messageId }
    var open by remember(history, messageId) { mutableStateOf(initiallyOpen) }
    if (records.isEmpty() && !open) return
    var selected by remember { mutableStateOf<AiRecord?>(null) }
    var confirm by remember { mutableStateOf(false) }
    fun close() { selected = null; confirm = false; open = false }
    if (records.isNotEmpty()) {
        if (messageId == null) BarIcon(Icons.Outlined.History, tr("AI 작업 기록")) { open = true }
        else TextButton({ open = true }) {
            Icon(Icons.Outlined.History, null)
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(if (messageId.isEmpty()) tr("최근 작성 결과") else tr("이 메일의 AI 작업 기록"))
        }
    }
    if (!open) return
    val record = selected
    val canApply = !confirm && record != null && applyLabel != null &&
        (messageId == "" || record.actionId == "reply")
    AlertDialog(
        onDismissRequest = { if (confirm) confirm = false else if (record != null) selected = null else close() },
        title = { Text(if (confirm) tr("모든 AI 작업 기록을 삭제할까요?") else record?.title ?: tr("AI 작업 기록"),
            maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            when {
                confirm -> Text(tr("이 기기에 저장된 작성 도우미와 메일 도구 결과를 모두 삭제합니다. 서버에 저장한 본문 번역과 맞춤 작업 설정은 유지됩니다."))
                record != null -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (record.clipped && record.total <= 0) {
                        ToolInfo(tr("본문 앞부분만 처리한 결과입니다."))
                    }
                    AiResultBox(
                        title = tr("AI 결과"),
                        status = "done",
                        text = record.result,
                        truncated = record.truncated
                    )
                }
                else -> LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    item { ToolInfo(tr("이 기기에 이 계정의 AI 작업 결과를 암호화해 보관합니다. 전체 삭제로 지울 수 있습니다.")) }
                    items(records) { entry ->
                        ListItem(onClick = { selected = entry },
                            content = { Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(entry.result, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            trailingContent = {
                                BarIcon(Icons.Outlined.DeleteOutline, tr("{1} 기록 삭제", entry.title)) { history.forget(entry) }
                            })
                    }
                }
            }
        },
        confirmButton = {
            when {
                confirm -> TextButton({ history.deleteAll(); close() }) { Text(tr("전체 삭제")) }
                canApply -> TextButton({ close(); apply(checkNotNull(record).result) }) { Text(applyLabel.orEmpty()) }
                else -> TextButton(::close) { Text(tr("닫기")) }
            }
        },
        dismissButton = {
            when {
                confirm -> TextButton({ confirm = false }) { Text(tr("취소")) }
                record != null -> TextButton({ selected = null }) { Text(tr("목록")) }
                messageId == null && records.isNotEmpty() -> TextButton({ confirm = true }) { Text(tr("전체 삭제")) }
                else -> Unit
            }
        }
    )
}
