package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun BlocklistScreen(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    var entries by remember { mutableStateOf(emptyList<JSONObject>()) }
    var email by remember { mutableStateOf("") }
    suspend fun load() { entries = (mail.api.request("GET", "/block-list") as JSONArray).objects() }
    LaunchedEffect(mail) { work.attempt { load() } }
    RulePanel(tr("차단한 주소"), work, back, dirty = email.isNotBlank(), actions = {
        IconButton({ work.run { load() } }, enabled = !work.busy) { Icon(Icons.Outlined.Refresh, tr("새로고침")) }
    }) {
        RuleNote(tr("차단한 주소의 새 메일은 규칙을 적용하기 전에 휴지통으로 이동합니다. 휴지통이 없으면 영구 삭제될 수 있습니다."))
        DirectoryField(tr("이메일 주소"), email, !work.busy, keyboard = KeyboardType.Email) { email = it }
        FilledTonalButton({
            val value = email.trim().lowercase()
            if (!value.matches(directoryAddress)) work.error = tr("이메일 주소를 확인하세요.")
            else work.ask(tr("이 주소를 차단할까요?"), tr("모든 계정에서 {1} 주소로부터 받는 메일을 차단합니다.", value), tr("차단")) {
                mail.api.request("POST", "/block-list", json("emailAddress" to value))
                email = ""
                load()
            }
        }, enabled = !work.busy && email.isNotBlank()) { Text(tr("주소 차단")) }
        HorizontalDivider()
        if (!work.busy && entries.isEmpty() && work.error.isBlank()) RuleNote(tr("차단한 주소가 없습니다."))
        entries.forEach { row ->
            val address = row.str("email_address")
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(address, Modifier.weight(1f))
                TextButton({
                    work.ask(tr("차단을 해제할까요?"), address, tr("해제")) {
                        mail.api.request("DELETE", "/block-list/${encode(row.id)}")
                        entries = entries.filterNot { it.id == row.id }
                    }
                }, enabled = !work.busy) { Text(tr("차단 해제")) }
            }
        }
    }
}
