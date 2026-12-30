package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun GtdScreen(mail: Mailbox, back: () -> Unit) {
    val active = mail.pluginActive("gtd")
    val accounts = mail.accounts.filter { it.gtdActive && it.optBoolean("enabled", true) }
    var settings by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var account by remember(mail) { mutableStateOf(gtdScopeFor(mail.accounts, mail.query.account)) }
    var section by remember { mutableStateOf("todo") }
    var sections by remember(mail) { mutableStateOf<JSONObject?>(null) }
    var error by remember(mail) { mutableStateOf("") }
    var refreshing by remember(mail) { mutableStateOf(false) }
    val task = rememberToolTask()

    if (settings) return GtdSettings(mail) { settings = false; generation++ }

    val accountsKey = accounts.joinToString("|") {
        it.id + ":" + it.optJSONObject("gtd_folders")?.toString().orEmpty()
    }
    LaunchedEffect(mail, account, active, accountsKey, mail.gtdRevision, GtdOpenTracker.revision, generation) {
        if (!active || accounts.isEmpty()) {
            sections = null
            refreshing = false
            error = ""
            return@LaunchedEffect
        }
        if (account.isNotEmpty() && accounts.none { it.id == account }) {
            sections = null
            account = ""
            return@LaunchedEffect
        }
        refreshing = true
        error = ""
        try {
            val fresh = gtdLoadSections(mail.api, account, 50)
            ensureActive()
            sections = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            error = e.userMessage()
        } finally {
            if (isActive) refreshing = false
        }
    }

    val data = sections
    val display = remember(data) { gtdDisplaySections(data) }
    val currentSection = display.firstOrNull { it.key == section } ?: display.firstOrNull()
    val openInbox = {
        back()
        mail.navigate(MailQuery(account = account))
    }

    Scaffold(topBar = {
        DirectoryBar(tr("업무 정리 (GTD)"), back) {
            if (active) {
                BarIcon(Icons.Outlined.Refresh, tr("목록 새로고침"), !refreshing) { generation++ }
                BarIcon(Icons.Outlined.Settings, tr("업무 정리 설정")) { settings = true }
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                ToolProgress(task)
                when {
                    !active -> Box(
                        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    ) {
                        StatusPanel(Icons.Outlined.TaskAlt, tr("GTD 플러그인"), tr("메일을 할 일, 대기 중, 참조 및 언젠가로 분류할 수 있습니다."),
                            tr("플러그인 켜기")) {
                            task.run {
                                mail.api.request("PATCH", "/plugins/gtd", json("activated" to true))
                                mail.load()
                            }
                        }
                    }
                    accounts.isEmpty() -> Box(
                        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    ) {
                        StatusPanel(Icons.Outlined.Mail, tr("이메일 계정에서 GTD를 켜세요"),
                            tr("업무 정리 전용 폴더에 메일의 사본을 저장합니다."), tr("계정 설정")) { settings = true }
                    }
                    else -> {
                        Column(Modifier.fillMaxWidth()) {
                            ToolChoice(tr("이메일 계정"), account,
                                mapOf("" to tr("통합 받은편지함")) + accounts.associate { it.id to it.str("email_address") }) {
                                sections = null
                                account = it
                                generation++
                            }
                            GtdTabStrip(mail, data, section, account) { chosen ->
                                if (chosen == null) openInbox() else section = chosen
                            }
                            if (currentSection != null && currentSection.total > currentSection.rows.size) {
                                Text(tr("최근 대화 {1}개를 표시합니다.", currentSection.rows.size), Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        val rows = currentSection?.rows.orEmpty()
                        when {
                            rows.isEmpty() && data != null -> Column(
                                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                GtdPet(mail, Modifier, 88.dp)
                                Text(tr("이 목록에 메일이 없습니다."), Modifier.padding(top = 12.dp),
                                    style = MaterialTheme.typography.titleMedium)
                                ToolInfo(tr("메일을 열고 메일 도구에서 GTD를 선택하세요."))
                            }
                            data != null && rows.isNotEmpty() -> Box(Modifier.fillMaxWidth().weight(1f)) {
                                GtdTabListPane(
                                    mail = mail, activeTab = section, sections = data, accountScope = account,
                                    onSelect = { chosen -> if (chosen == null) openInbox() else section = chosen },
                                    onRefresh = { generation++ }
                                )
                            }
                            else -> Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            GtdRefreshOverlay(refreshing, error, onRetry = { generation++ },
                onDismiss = if (data != null) ({ error = "" }) else null)
        }
    }
}

@Composable
private fun GtdActionRow(label: String, icon: ImageVector, enabled: Boolean = true, action: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(enabled = enabled, onClick = action),
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        content = { Text(label) }
    )
}

@Composable
private fun GtdMoveDialog(mail: Mailbox, row: JSONObject, close: () -> Unit, onMoved: () -> Unit) {
    val accountId = row.str("account_id")
    val account = mail.accounts.find { it.id == accountId }
    val folderMap = account?.let { gtdFolderMap(it) }.orEmpty()
    var query by remember { mutableStateOf("") }
    var folders by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(accountId) {
        try {
            folders = mail.fetchFolders(accountId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
    }
    val excluded = folderMap.values.toSet() + row.str("folder")
    val options = remember(folders, query, accountId, mail.prefs) {
        moveOptions(folders.orEmpty(), mail.prefs, accountId, excluded, query, account)
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("폴더로 이동")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, label = { Text(tr("폴더 검색")) })
                when {
                    error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
                    folders == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    options.isEmpty() -> Text(tr("선택할 폴더가 없습니다."), Modifier.padding(top = 12.dp))
                    else -> options.forEachIndexed { index, option ->
                        if (option.section != options.getOrNull(index - 1)?.section) DirectorySection(option.section)
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                mail.change(listOf(row), "move", option.path)
                                close()
                                onMoved()
                            }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) { Text(option.label) }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
private fun GtdHeaderDialog(mail: Mailbox, message: JSONObject, close: () -> Unit) {
    var raw by remember(message.id) { mutableStateOf<String?>(null) }
    var error by remember(message.id) { mutableStateOf("") }
    LaunchedEffect(message.id) {
        try {
            if (mail.api.demo) {
                raw = listOfNotNull(
                    "From: ${message.str("from_name").ifBlank { message.str("from_email") }}",
                    "To: ${message.str("to_addresses")}".takeIf { message.str("to_addresses").isNotBlank() },
                    "Subject: ${message.str("subject")}",
                    "Date: ${message.str("date")}",
                    "Message-ID: ${message.str("message_id")}"
                ).joinToString("\n")
            } else {
                val response = mail.api.request("GET", "/mail/messages/${encode(message.id)}/headers") as JSONObject
                raw = response.str("headers")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = gtdErrorText(e)
        }
    }
    val parsed = remember(raw) { raw?.let(::parseRawHeaders).orEmpty() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("메일 헤더")) },
        text = {
            when {
                error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
                raw == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(tr("헤더 로드 중…"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                parsed.isNotEmpty() -> Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 420.dp)) {
                    parsed.forEachIndexed { index, field ->
                        if (index > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        Text(field.key, style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(field.value, style = MaterialTheme.typography.bodySmall)
                    }
                }
                else -> Text(raw.orEmpty().ifBlank { tr("사용 가능한 헤더가 없습니다.") })
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
internal fun GtdActions(mail: Mailbox, row: JSONObject, represented: List<String>? = null,
                        shortcut: String = "", close: () -> Unit) {
    val task = rememberToolTask()
    val context = LocalContext.current
    var meta by remember(row.id) { mutableStateOf<GtdMetadata?>(null) }
    var ready by remember(row.id) { mutableStateOf(represented != null) }
    var loaded by remember(row.id) { mutableStateOf(false) }
    var handledShortcut by remember(row.id) { mutableStateOf(false) }
    var remove by remember(row.id) { mutableStateOf<String?>(null) }
    var done by remember(row.id) { mutableStateOf(false) }
    var shortcutScope by remember(row.id) { mutableStateOf<List<String>?>(null) }
    var move by remember(row.id) { mutableStateOf(false) }
    var deleteAsk by remember(row.id) { mutableStateOf(false) }
    var blockAsk by remember(row.id) { mutableStateOf(false) }
    var headerMessage by remember(row.id) { mutableStateOf<JSONObject?>(null) }
    val (savingEml, saveEml) = attachmentSaveAction(mail.api, emptyList())

    fun loadMeta() {
        if (task.busy) return
        task.run {
            try {
                val result = mail.api.request("POST", "/gtd/metadata",
                    json("accountId" to row.str("account_id"), "messageIds" to JSONArray().put(row.id))) as JSONObject
                meta = gtdMetadataFor(result, row.id)
                loaded = true
                ready = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loaded = true
                if (represented != null) ready = true
                task.error = gtdErrorText(e)
            }
        }
    }
    LaunchedEffect(row.id) { if (!loaded) loadMeta() }

    val knownStates = meta?.states ?: represented.orEmpty()
    val removeStates = knownStates.distinct()

    fun finish(message: String, removedSource: Boolean = false, undo: JSONObject? = null) {
        if (removedSource && mail.current?.id == row.id) mail.closeMessage()
        mail.refresh()
        mail.gtdIndex.reload(mail)
        GtdOpenTracker.revision++
        mail.scope.launch {
            mail.snackbar.currentSnackbarData?.dismiss()
            if (undo == null) mail.show(message)
            else if (mail.snackbar.showSnackbar(message, tr("실행 취소"), duration = SnackbarDuration.Long) ==
                SnackbarResult.ActionPerformed) {
                try {
                    val result = mail.api.request("POST", "/gtd/classify/undo", undo) as JSONObject
                    mail.show(if (result.optBoolean("removed")) tr("분류를 취소했습니다.") else tr("이미 변경된 분류입니다."))
                    mail.refresh()
                    mail.gtdIndex.reload(mail)
                    GtdOpenTracker.revision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mail.show(gtdErrorText(e))
                }
            }
        }
        close()
    }

    fun classify(key: String) {
        if (task.busy) return
        task.run {
            GtdOpenTracker.cancelAutoRead()
            try {
                val result = mail.api.request("POST", "/gtd/classify",
                    json("messageId" to row.id, "state" to key)) as JSONObject
                val undo = result.optJSONObject("undoToken")?.takeIf { result.optBoolean("applied") }
                finish(tr("{1} 분류를 적용했습니다.", gtdNames[key] ?: key),
                    result.optBoolean("sourceRemoved"), undo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun removeState(key: String) {
        if (task.busy) return
        task.run {
            GtdOpenTracker.cancelAutoReadFor(row)
            try {
                val result = mail.api.request("DELETE", "/gtd/classify",
                    json("messageId" to row.id, "state" to key)) as JSONObject
                val removed = result.optBoolean("removed")
                finish(
                    if (removed) tr("분류를 해제했습니다.") else tr("이미 해제된 분류입니다."),
                    removedSource = removed && result.str("folder") == row.str("folder")
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun completeRow() {
        if (task.busy) return
        task.run {
            GtdOpenTracker.cancelAutoReadFor(row)
            try {
                val scopeStates = represented ?: shortcutScope
                val payload = if (!scopeStates.isNullOrEmpty())
                    json("id" to row.id, "states" to JSONArray(scopeStates))
                else json("id" to row.id, "states" to "all")
                val result = mail.api.request("POST", "/gtd/done", payload) as JSONObject
                val notices = gtdDoneNotices(result).ifEmpty { listOf(tr("완료했습니다.")) }
                finish(notices.joinToString("\n"), removedSource = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun setRead(read: Boolean) {
        if (task.busy) return
        task.run {
            GtdOpenTracker.cancelAutoReadFor(row)
            try {
                gtdSetThreadRead(mail, row, read)
                finish(if (read) tr("읽음으로 표시했습니다.") else tr("안 읽음으로 표시했습니다."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun toggleStar() {
        if (task.busy) return
        task.run {
            val next = !row.starred
            try {
                if (mail.api.demo) {
                    mail.api.request("POST", "/mail/messages/bulk-star",
                        json("ids" to JSONArray().put(row.id), "starred" to next))
                } else {
                    mail.api.request("PATCH", "/mail/messages/${encode(row.id)}/star", json("starred" to next))
                }
                finish(if (next) tr("별표를 추가했습니다.") else tr("별표를 해제했습니다."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun deleteCopy() {
        if (task.busy) return
        task.run {
            GtdOpenTracker.cancelAutoReadFor(row)
            try {
                mail.api.request("DELETE", "/mail/messages/${encode(row.id)}")
                finish(tr("메일을 삭제했습니다."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun openInReader() {
        if (task.busy) return
        task.run {
            try {
                val opened = gtdOpenRowFromSurface(
                    mail, row, represented ?: meta?.states.orEmpty(), row.str("account_id")
                )
                if (opened) close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun composeFromRow(mode: String) {
        if (task.busy) return
        task.run {
            try {
                val message = gtdResolveMessage(
                    mail.api, row, { GtdOpenTracker.revision++ },
                    singleAccountView = row.str("account_id").isNotBlank()
                )
                if (message == null) {
                    task.error = tr("메일을 찾을 수 없습니다. 목록을 새로고침했습니다.")
                    return@run
                }
                GtdOpenTracker.cancelAutoReadFor(row)
                mail.page = Page.MAIL
                mail.open(message, reply = mode)
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun forwardAsAttachment() {
        if (task.busy) return
        task.run {
            try {
                val message = gtdResolveMessage(
                    mail.api, row, { GtdOpenTracker.revision++ },
                    singleAccountView = row.str("account_id").isNotBlank()
                )
                if (message == null) {
                    task.error = tr("메일을 찾을 수 없습니다. 목록을 새로고침했습니다.")
                    return@run
                }
                GtdOpenTracker.cancelAutoReadFor(row)
                mail.page = Page.MAIL
                mail.composeForwardAsAttachment(message)
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun openDetached() {
        if (task.busy) return
        task.run {
            try {
                val message = gtdResolveMessage(
                    mail.api, row, { GtdOpenTracker.revision++ },
                    singleAccountView = row.str("account_id").isNotBlank()
                )
                if (message == null) {
                    task.error = tr("메일을 찾을 수 없습니다. 목록을 새로고침했습니다.")
                    return@run
                }
                val body = mail.api.request("GET", "/mail/messages/${encode(message.id)}/body") as JSONObject
                GtdOpenTracker.cancelAutoReadFor(row)
                mail.page = Page.MAIL
                mail.detach(message, body)
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun showHeaders() {
        if (task.busy) return
        task.run {
            try {
                val message = gtdResolveMessage(
                    mail.api, row, { GtdOpenTracker.revision++ },
                    singleAccountView = row.str("account_id").isNotBlank()
                )
                if (message == null) {
                    task.error = tr("메일을 찾을 수 없습니다. 목록을 새로고침했습니다.")
                    return@run
                }
                headerMessage = message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun saveRawEml() {
        if (task.busy || savingEml) return
        task.run {
            try {
                val message = gtdResolveMessage(
                    mail.api, row, { GtdOpenTracker.revision++ },
                    singleAccountView = row.str("account_id").isNotBlank()
                )
                if (message == null) {
                    task.error = tr("메일을 찾을 수 없습니다. 목록을 새로고침했습니다.")
                    return@run
                }
                val base = message.str("subject").ifBlank { "message" }
                    .replace(Regex("""[\\/:*?"<>|]"""), "_").take(72)
                saveEml("/mail/messages/${encode(message.id)}/raw.eml", "$base.eml")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                task.error = gtdErrorText(e)
            }
        }
    }

    fun search(field: String, value: String) {
        val clean = value.trim()
        if (clean.isEmpty()) return
        close()
        mail.navigate(relatedMail(row.str("account_id"), field, clean))
    }

    fun createRule() {
        val email = row.str("from_email").trim()
        if (email.isEmpty()) return
        mail.ruleSender = email
        GtdRulePrefill.remember(email, row.str("from_name"))
        close()
        mail.page = Page.RULES
    }

    fun copyText(label: String, value: String) {
        val clean = value.trim()
        if (clean.isEmpty()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val ok = runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(label, clean)) }.isSuccess
        if (!ok) mail.show(tr("복사하지 못했습니다."))
        else if (Build.VERSION.SDK_INT < 33) mail.show(tr("복사했습니다."))
        close()
    }

    val fromEmail = row.str("from_email").trim()
    val fromName = row.str("from_name").trim()
    val subjectText = row.str("subject")
    val canBlock = fromEmail.matches(directoryAddress) && !isOwnMail(row, mail.accounts, mail.folders)
    val link = (mail.api as? HttpMailApi)?.let { messageLink(it.origin, row) }

    LaunchedEffect(ready, loaded, shortcut, row.id, task.busy) {
        if (!ready || handledShortcut || task.busy) return@LaunchedEffect
        if (shortcut in gtdNames) {
            handledShortcut = true
            classify(shortcut)
        } else if (shortcut == "done") {
            handledShortcut = true
            shortcutScope = GtdOpenTracker.scopeStatesFor(row)
            done = true
        }
    }

    ToolSheet(tr("업무 정리"), close) {
        ToolProgress(task)
        if (!ready) {
            if (!task.busy) TextButton(::loadMeta) { Text(tr("다시 시도")) }
            return@ToolSheet
        }
        Text(row.msgSubject(), style = MaterialTheme.typography.titleMedium)
        val subtitle = listOf(fromName, fromEmail, messageDate(row.str("date")))
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (subtitle.isNotBlank()) ToolInfo(subtitle)
        meta?.let { GtdIndicatorsRow(it) }
        ToolInfo(tr("새 분류를 선택하면 대화의 기존 GTD 분류를 대체합니다. 같은 분류를 다시 눌러도 재적용되며, 해제는 아래 제거 메뉴를 사용하세요."))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            gtdNames.forEach { (key, name) ->
                FilterChip(key in knownStates, { classify(key) }, label = { Text(name) }, enabled = !task.busy)
            }
        }
        if (removeStates.isNotEmpty()) {
            Text(tr("분류에서 제거"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                removeStates.forEach { state ->
                    OutlinedButton({ remove = state }, enabled = !task.busy) {
                        Text(tr("{1}에서 제거", gtdNames[state] ?: state))
                    }
                }
            }
        }
        HorizontalDivider()
        GtdActionRow(if (row.read) tr("안 읽음으로 표시") else tr("읽음으로 표시"),
            if (row.read) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MarkEmailRead,
            !task.busy) { setRead(!row.read) }
        GtdActionRow(if (row.starred) tr("별표 삭제") else tr("별표 추가"),
            if (row.starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
            !task.busy) { toggleStar() }
        GtdActionRow(tr("완료로 표시"), Icons.Outlined.Check, !task.busy) { done = true }
        GtdActionRow(tr("폴더로 이동"), Icons.AutoMirrored.Outlined.DriveFileMove, !task.busy) { move = true }
        GtdActionRow(tr("삭제"), Icons.Outlined.Delete, !task.busy) { deleteAsk = true }
        HorizontalDivider()
        GtdActionRow(tr("메일 열기"), Icons.Outlined.Mail, !task.busy) { openInReader() }
        GtdActionRow(tr("답장"), Icons.AutoMirrored.Outlined.Reply, !task.busy) { composeFromRow("reply") }
        GtdActionRow(tr("전체 답장"), Icons.AutoMirrored.Outlined.ReplyAll, !task.busy) { composeFromRow("replyAll") }
        GtdActionRow(tr("전달"), Icons.AutoMirrored.Outlined.Forward, !task.busy) { composeFromRow("forward") }
        GtdActionRow(tr("첨부 파일로 전달"), Icons.Outlined.AttachEmail, !task.busy) { forwardAsAttachment() }
        GtdActionRow(tr("새 창에서 열기"), Icons.AutoMirrored.Outlined.OpenInNew, !task.busy) { openDetached() }
        GtdActionRow(tr("메일 헤더 보기"), Icons.Outlined.Description, !task.busy) { showHeaders() }
        GtdActionRow(tr(".eml 다운로드"), Icons.Outlined.Download, !task.busy && !savingEml) { saveRawEml() }
        HorizontalDivider()
        if (fromEmail.isNotBlank()) {
            GtdActionRow(tr("같은 보낸 사람 검색"), Icons.Outlined.PersonSearch, !task.busy) {
                search("from", fromEmail)
            }
        }
        if (subjectText.isNotBlank()) {
            GtdActionRow(tr("같은 제목의 메일 찾기"), Icons.Outlined.Search, !task.busy) {
                search("subject", subjectText)
            }
        }
        if (fromEmail.isNotBlank()) {
            GtdActionRow(tr("메시지에서 규칙 만들기"), Icons.AutoMirrored.Outlined.Rule, !task.busy) { createRule() }
        }
        if (canBlock) {
            GtdActionRow(tr("차단 목록에 추가"), Icons.Outlined.Block, !task.busy) { blockAsk = true }
        }
        HorizontalDivider()
        if (subjectText.isNotBlank()) {
            GtdActionRow(tr("제목 복사"), Icons.Outlined.ContentCopy, !task.busy) {
                copyText(tr("제목"), subjectText)
            }
        }
        if (fromEmail.isNotBlank()) {
            GtdActionRow(tr("보낸 사람 주소 복사"), Icons.Outlined.ContentCopy, !task.busy) {
                copyText(tr("보낸 사람"), fromEmail)
            }
        }
        if (link != null) {
            GtdActionRow(tr("메일 링크 복사"), Icons.Outlined.Link, !task.busy) {
                copyText("MailFlow", link)
            }
        }
    }

    if (done) {
        AlertDialog(
            onDismissRequest = { done = false },
            title = { Text(tr("완료 처리할까요?")) },
            text = {
                Text(when {
                    represented == null && shortcutScope == null ->
                        tr("GTD 분류를 해제하고 이 메일을 읽음으로 표시한 뒤 보관합니다.")
                    else -> tr("이 목록의 분류를 해제하고 선택한 메일을 읽음으로 표시합니다. 대화에 포함된 다른 받은편지함 메일도 함께 보관합니다.")
                })
            },
            confirmButton = {
                TextButton({
                    done = false
                    completeRow()
                }) { Text(tr("확인")) }
            },
            dismissButton = { TextButton({ done = false }) { Text(tr("취소")) } }
        )
    }
    remove?.let { state ->
        val key = state
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text(tr("분류를 해제할까요?")) },
            text = { Text(tr("해당 GTD 폴더에서 이 메일의 사본을 삭제합니다.")) },
            confirmButton = {
                TextButton({
                    remove = null
                    removeState(key)
                }) { Text(tr("확인")) }
            },
            dismissButton = { TextButton({ remove = null }) { Text(tr("취소")) } }
        )
    }
    if (deleteAsk) {
        AlertDialog(
            onDismissRequest = { deleteAsk = false },
            title = { Text(tr("메일을 삭제할까요?")) },
            text = { Text(tr("이 GTD 분류 폴더의 사본을 휴지통으로 이동합니다. 임시 메일이거나 휴지통이 없는 계정에서는 영구 삭제될 수 있습니다.")) },
            confirmButton = {
                TextButton({
                    deleteAsk = false
                    deleteCopy()
                }) { Text(tr("삭제")) }
            },
            dismissButton = { TextButton({ deleteAsk = false }) { Text(tr("취소")) } }
        )
    }
    if (move) {
        GtdMoveDialog(mail, row, { move = false }) {
            mail.gtdIndex.reload(mail)
            GtdOpenTracker.revision++
        }
    }
    if (blockAsk && canBlock) {
        BlockSenderDialog(mail, fromEmail, close = {
            blockAsk = false
            mail.gtdIndex.reload(mail)
            GtdOpenTracker.revision++
        })
    }
    headerMessage?.let { message ->
        GtdHeaderDialog(mail, message) { headerMessage = null }
    }
}

private fun JSONObject.msgSubject(): String = str("subject").ifBlank { tr("(제목 없음)") }
