package dev.mailflow.m3

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate

// Keep this message in sync with HttpMailApi.restoreBackup: a cleanly ended stream without an
// explicit ok line has an unknown outcome, while a server-sent error line is a known failure.
private const val RESTORE_UNKNOWN_MESSAGE_KEY = "복원 결과를 확인할 수 없습니다. 서버 상태를 확인하세요."

internal fun backupErrorMessage(error: Throwable): String = when {
    error is ApiError && error.status == 413 -> tr("파일이 MailFlow 앞의 프록시가 허용하는 크기보다 큽니다.")
    else -> error.userMessage()
}

internal fun isUnknownRestoreOutcome(error: Throwable): Boolean = when (error) {
    is ApiError -> false
    is IllegalStateException -> error.message == tr(RESTORE_UNKNOWN_MESSAGE_KEY)
    // Anything else after the upload started (dropped connection, socket timeout, truncated
    // stream) cannot prove whether the server committed, so it is watched, never replayed.
    else -> true
}

// The web panel polls every 2s and waits for a restart signal (server went down) or a quiet
// 15s grace window (it restarted too quickly to observe the outage): 8 attempts at 2s.
internal fun backupHealthPollReady(attempt: Int, sawDown: Boolean): Boolean = sawDown || attempt >= 8

internal fun backupRestartStatus(unknown: Boolean, sawDown: Boolean): String =
    if (unknown && !sawDown) tr("서버가 응답합니다. 복원 결과를 확인하고 필요하면 다시 로그인하세요.")
    else tr("서버가 다시 시작됐습니다. 다시 로그인하세요.")

internal fun backupTimeoutMessage(unknown: Boolean): String =
    if (unknown) tr("복원이 완료됐을 수 있지만 서버가 응답하지 않습니다. 서버를 확인하고 다시 로그인하세요.")
    else tr("복원한 서버가 응답하지 않습니다. 서버를 확인하고 다시 로그인하세요.")

// Owned by this signed-in mailbox so a configuration change cannot launch a second restore.
internal class BackupTransfer {
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var failed by mutableStateOf(false)
        private set

    private fun launch(mail: Mailbox, text: String, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = text
        failed = false
        mail.scope.launch {
            try { task() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failed = true
                status = backupErrorMessage(e)
                mail.show(status)
            }
            finally { busy = false }
        }
    }

    fun download(mail: Mailbox, resolver: ContentResolver, uri: Uri, scope: String) {
        launch(mail, tr("백업 파일을 저장하고 있습니다.")) {
            withContext(Dispatchers.IO) {
                check(uri.scheme == ContentResolver.SCHEME_CONTENT)
                val out = checkNotNull(resolver.openOutputStream(uri, "wt")) { tr("파일을 열 수 없습니다.") }
                out.use { mail.api.download("/admin/backup?scope=$scope", it) }
            }
            status = tr("백업 파일을 저장했습니다.")
        }
    }

    fun restore(mail: Mailbox, resolver: ContentResolver, uri: Uri) {
        val api = mail.api as? HttpMailApi ?: return
        launch(mail, tr("백업 파일을 확인하고 있습니다.")) {
            val stream = withContext(Dispatchers.IO) {
                check(uri.scheme == ContentResolver.SCHEME_CONTENT) { tr("파일을 열 수 없습니다.") }
                checkNotNull(resolver.openInputStream(uri)) { tr("파일을 읽을 수 없습니다.") }
            }
            var unknown = false
            try {
                withContext(Dispatchers.IO) {
                    stream.use {
                        api.restoreBackup(it) { event ->
                            val rows = event.optLong("rows")
                            mail.scope.launch { if (busy) status = tr("복원 중 · {1}개 행 처리", rows) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                throw e
            } catch (e: Exception) {
                if (!isUnknownRestoreOutcome(e)) throw e
                unknown = true
            }
            status = if (unknown) tr("연결이 끊어져 복원 결과를 알 수 없습니다. 복원이 이미 완료됐을 수 있습니다. 서버가 다시 응답하는지 확인합니다.")
                else tr("복원을 완료했습니다. 서버가 다시 시작될 때까지 기다리는 중입니다.")
            var down = false
            for (attempt in 1..60) {
                delay(2000)
                val healthy = try { api.getAdmin("/health").str("status") == "ok" }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
                if (!healthy) down = true
                else if (backupHealthPollReady(attempt, down)) {
                    status = backupRestartStatus(unknown, down)
                    // A restore invalidates every stored session. Let the regular session gate
                    // handle 401; it is the expected outcome, not a failed restore.
                    try {
                        api.request("GET", "/auth/me")
                    } catch (e: ApiError) {
                        if (e.status != 401) throw e
                    }
                    return@launch
                }
            }
            error(backupTimeoutMessage(unknown))
        }
    }
}

@Composable
internal fun BackupScreen(mail: Mailbox, back: () -> Unit) {
    val actions = rememberAdminActions()
    val transfer = mail.backupTransfer
    val resolver = LocalContext.current.applicationContext.contentResolver
    var scope by rememberSaveable { mutableStateOf("") }
    var file by remember { mutableStateOf<Uri?>(null) }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        if (uri != null && scope in setOf("setup", "full")) transfer.download(mail, resolver, uri, scope)
        scope = ""
    }
    val input = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == ContentResolver.SCHEME_CONTENT) file = uri
    }
    val enabled = !transfer.busy && !actions.busy && scope.isEmpty()
    // Leaving the screen is safe: transfer state lives on the mailbox, keeps running, and
    // reports failures through the global snackbar.
    AdminFrame(tr("백업 및 복원"), back, actions) {
        if (transfer.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (transfer.status.isNotBlank()) AdminNote(transfer.status, transfer.failed)
        AdminHeading(tr("백업 만들기"))
        AdminNote(tr("모든 사용자의 계정, 자격 증명, 설정, 연락처와 예약 메일을 포함합니다. 암호화 키와 별도로 안전한 위치에 보관하세요."))
        AdminLoad(actions, { mail.api.getAdmin("/admin/settings") }) { data ->
            val includeMail = data.getJSONObject("settings").optBoolean("backup_include_mail")
            AdminSwitch(tr("메일 캐시 포함"), includeMail, enabled, tr("이 서버의 모든 관리자에게 적용되는 기본값입니다.")) { include ->
                actions.confirm(tr("백업 범위 변경"), if (include) tr("백업 파일에 메일 본문 등 캐시 데이터도 포함합니다.")
                    else tr("백업 파일에서 메일 캐시를 제외합니다. 복원 후 IMAP 서버와 다시 동기화합니다.")) {
                    mail.api.request("PATCH", "/admin/settings", json("backup_include_mail" to include))
                    actions.reload()
                }
            }
            Button({
                val type = if (includeMail) "full" else "setup"
                actions.confirm(tr("백업 저장"), tr("백업 파일에 서버 전체의 민감한 정보가 포함됩니다. 신뢰하는 저장 위치를 선택하세요.")) {
                    mail.api.request("GET", "/admin/backup/check?scope=$type")
                    scope = type
                    try { output.launch("mailflow-backup-${LocalDate.now()}-$type.json.gz") }
                    catch (e: Exception) { scope = ""; throw e }
                }
            }, enabled = enabled) { Text(tr("백업 파일 저장")) }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        AdminHeading(tr("서버 복원"))
        AdminNote(tr("현재 서버의 데이터를 백업 내용으로 교체합니다. 암호화 키가 같고 버전이 호환되는 백업만 복원할 수 있습니다."))
        AdminDelete(tr("복원할 파일 선택"), enabled) {
            input.launch(arrayOf("application/gzip", "application/x-gzip", "application/octet-stream"))
        }
    }
    val selected = file ?: return
    var confirmation by remember(selected) { mutableStateOf("") }
    val name by produceState<String?>(null, selected) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                resolver.query(selected, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull()?.take(160) ?: tr("선택한 백업 파일")
        }
    }
    AlertDialog(
        onDismissRequest = { file = null },
        title = { Text(tr("서버 전체를 복원할까요?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name ?: tr("파일 확인 중"), style = MaterialTheme.typography.titleMedium)
                AdminNote(tr("{1}의 모든 데이터가 교체됩니다. 모든 사용자가 로그아웃되고 API 토큰은 폐기됩니다. 되돌릴 수 없습니다.", (mail.api as? HttpMailApi)?.origin.orEmpty()), true)
                AdminField(tr("확인하려면 RESTORE 입력"), confirmation) { confirmation = it }
            }
        },
        confirmButton = {
            TextButton({ file = null; transfer.restore(mail, resolver, selected) },
                enabled = enabled && name != null && confirmation == "RESTORE") { Text(tr("서버 복원")) }
        },
        dismissButton = { TextButton({ file = null }) { Text(tr("취소")) } }
    )
}
