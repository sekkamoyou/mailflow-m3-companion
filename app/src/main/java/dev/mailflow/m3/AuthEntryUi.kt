package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun AuthEntryConfirmDialog(vm: MailViewModel) {
    val entry = vm.authEntry ?: return
    val matches = vm.authEntryMatchesServer(entry)
    val invite = entry.type == AuthLink.INVITE
    AlertDialog(
        onDismissRequest = { if (!vm.busy) vm.dismissAuthEntry() },
        title = { Text(if (invite) tr("초대 링크 확인") else tr("비밀번호 재설정 링크 확인")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (invite) tr("이 초대 링크는 {1} 서버용입니다.", entry.origin)
                else tr("이 비밀번호 재설정 링크는 {1} 서버용입니다.", entry.origin))
                Text(tr("링크의 주소로 서버를 자동으로 선택하지 않습니다. 서버 주소를 직접 입력해 확인하세요."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    vm.server,
                    vm::editServer,
                    Modifier.fillMaxWidth(),
                    enabled = !vm.busy,
                    singleLine = true,
                    label = { Text(tr("서버 주소")) },
                    placeholder = { Text("https://mail.example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = vm.server.isNotBlank() && !matches,
                    shape = MaterialTheme.shapes.medium
                )
                when {
                    vm.server.isBlank() -> Text(tr("서버 주소를 입력하세요."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    !matches -> Text(tr("서버 주소가 링크의 서버와 일치하지 않습니다."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    invite -> Text(tr("확인을 누르면 {1} 서버에서 초대를 검증합니다.", entry.origin),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                    else -> Text(tr("확인을 누르면 새 비밀번호 설정으로 이동합니다."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                if (vm.authError.isNotBlank()) {
                    Text(vm.authError, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton({ vm.confirmAuthEntry() }, enabled = matches && !vm.busy) {
                Text(if (invite) tr("초대 확인") else tr("계속"))
            }
        },
        dismissButton = {
            TextButton({ vm.dismissAuthEntry() }, enabled = !vm.busy) { Text(tr("취소")) }
        }
    )
}

@Composable
internal fun AuthResetEntryDialog(vm: MailViewModel) {
    val entry = vm.authReset ?: return
    var password by remember(entry) { mutableStateOf("") }
    var confirmation by remember(entry) { mutableStateOf("") }
    val matches = vm.authEntryMatchesServer(entry)
    AlertDialog(
        onDismissRequest = { if (!vm.busy) vm.dismissAuthReset() },
        title = { Text(tr("새 비밀번호 설정")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("이 재설정 링크는 {1} 서버용입니다.", entry.origin))
                Text(tr("아래에 새 비밀번호를 입력하세요."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!matches) {
                    Text(tr("서버 주소가 링크의 서버와 일치하지 않습니다."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                AuthSecretField(tr("새 비밀번호"), password, !vm.busy) { password = it; vm.authError = "" }
                AuthSecretField(tr("새 비밀번호 확인"), confirmation, !vm.busy) { confirmation = it; vm.authError = "" }
                if (vm.authError.isNotBlank()) {
                    Text(vm.authError, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton({ vm.submitAuthReset(password, confirmation) },
                enabled = !vm.busy && matches && password.isNotBlank() && confirmation.isNotBlank()) {
                Text(tr("변경"))
            }
        },
        dismissButton = {
            TextButton({ vm.dismissAuthReset() }, enabled = !vm.busy) { Text(tr("취소")) }
        }
    )
}
