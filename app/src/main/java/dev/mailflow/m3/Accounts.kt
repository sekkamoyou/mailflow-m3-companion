package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

private data class AddSignIn(val provider: String, val mode: String? = null)

@Composable
fun AccountsScreen(api: MailApi, accounts: List<JSONObject>, onBack: () -> Unit, onChanged: () -> Unit,
                   onOpenIntegrations: (() -> Unit)? = null, sidebarTarget: Pair<String, Boolean>? = null,
                   onOAuth: (() -> Unit)? = null) {
    var editing by retain(api) { mutableStateOf<JSONObject?>(null) }
    var aliases by retain(api) { mutableStateOf<JSONObject?>(null) }
    var mapping by retain(api) { mutableStateOf<JSONObject?>(null) }
    var removing by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var chooser by remember { mutableStateOf(false) }
    var addForm by retain(api) { mutableStateOf<JSONObject?>(null) }
    var signIn by remember { mutableStateOf<AddSignIn?>(null) }
    var repair by remember { mutableStateOf<JSONObject?>(null) }
    var caps by remember { mutableStateOf<IntegrationCaps?>(null) }
    var capsLoaded by remember { mutableStateOf(false) }
    var isAdmin by remember { mutableStateOf(false) }
    var globalCategorization by remember { mutableStateOf(false) }
    val progress = remember { mutableStateMapOf<String, JSONObject>() }
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    val currentChanged by rememberUpdatedState(onChanged)
    val initialEntry = LocalSettingsEntry.current
    var pendingEntry by rememberSaveable { mutableStateOf(initialEntry) }
    var editorTarget by remember { mutableStateOf<AccountEditorTarget?>(null) }
    var entryPicker by remember { mutableStateOf<String?>(null) }

    fun openEntryFor(account: JSONObject, entry: String) {
        if (entry == ACCOUNTS_ENTRY_ALIAS) {
            editorTarget = null
            aliases = account
            return
        }
        val target = AccountEditorTarget.fromEntry(entry) ?: return
        editorTarget = target
        editing = account
    }

    var sidebarConsumed by rememberSaveable(sidebarTarget) { mutableStateOf(false) }
    LaunchedEffect(sidebarTarget, accounts, caps) {
        val (id, reauthenticate) = sidebarTarget ?: return@LaunchedEffect
        if (sidebarConsumed) return@LaunchedEffect
        val account = accounts.firstOrNull { it.id == id } ?: return@LaunchedEffect
        if (reauthenticate && !api.demo && caps == null) return@LaunchedEffect
        sidebarConsumed = true
        if (reauthenticate) repair = account else editing = account
    }

    LaunchedEffect(pendingEntry) {
        val entry = pendingEntry
        if (entry.isEmpty()) return@LaunchedEffect
        pendingEntry = ""
        when {
            entry == ACCOUNTS_ENTRY_ADD -> if (!api.demo) chooser = true
            entry == ACCOUNTS_ENTRY_ALIAS || AccountEditorTarget.fromEntry(entry) != null -> when {
                accounts.size == 1 -> openEntryFor(accounts.single(), entry)
                accounts.size > 1 -> entryPicker = entry
                else -> messages.showSnackbar(tr("메일 계정을 추가하세요"))
            }
        }
    }

    LaunchedEffect(api) {
        if (!api.demo) {
            try { caps = IntegrationCaps.parse(api.request("GET", "/integrations/status") as JSONObject) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { caps = IntegrationCaps() }
            try {
                isAdmin = (api.request("GET", "/auth/me") as? JSONObject)?.optJSONObject("user")?.optBoolean("isAdmin") == true
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            try {
                globalCategorization = (api.request("GET", "/auth/preferences") as? JSONObject)
                    ?.optBoolean("categorizationEnabled") == true
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        } else caps = IntegrationCaps()
        capsLoaded = true
    }

    // The Accounts screen keeps its own short-lived socket for backfill progress events.
    // Mailbox owns the main live socket; this one is closed when the screen leaves composition.
    LaunchedEffect(api) {
        val remote = api as? HttpMailApi ?: return@LaunchedEffect
        if (api.demo) return@LaunchedEffect
        while (isActive) {
            try {
                remote.rawEvents().collect { event ->
                    val accountId = event.str("accountId")
                    if (accountId.isBlank()) return@collect
                    when (event.str("type")) {
                        "backfill_all_start" -> progress[accountId] = json("synced" to 0, "total" to null)
                        "backfill_progress" -> progress[accountId] = json(
                            "synced" to event.optInt("synced"),
                            "total" to if (event.isNull("total")) null else event.optInt("total")
                        )
                        "backfill_all_complete" -> {
                            progress.remove(accountId)
                            currentChanged()
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {}
            delay(5000)
        }
    }

    repair?.let { account ->
        AccountSignInAgainScreen(api, account, caps ?: IntegrationCaps(), onClose = { repair = null },
            onChanged = onChanged)
        return
    }
    signIn?.let { flow ->
        val mode = flow.mode ?: "personal"
        OAuthFlowScaffold(tr("계정 추가"), back = { signIn = null }) {
            if (flow.provider == "microsoft") {
                MicrosoftSignInPanel(api, caps ?: IntegrationCaps(), mode, onChanged = onChanged,
                    onDone = { signIn = null; chooser = false; onChanged() },
                    onCancel = { signIn = null })
            } else {
                GoogleSignInPanel(api, caps ?: IntegrationCaps(), onChanged = onChanged,
                    onDone = { signIn = null; chooser = false; onChanged() },
                    onCancel = { signIn = null })
            }
        }
        return
    }
    if (chooser) {
        AddAccountChooser(
            caps = caps, loading = !capsLoaded, isAdmin = isAdmin,
            onOpenSettings = onOpenIntegrations, onCancel = { chooser = false }
        ) { choice, email ->
            when (choice) {
                "microsoftPersonal" -> signIn = AddSignIn("microsoft", "personal")
                "microsoftWork" -> signIn = AddSignIn("microsoft", "work")
                "gmail" -> if ((caps ?: IntegrationCaps()).googleSignIn) signIn = AddSignIn("google", null)
                    else { chooser = false; addForm = prefilledAccount(email, MailProvider.GMAIL) }
                "yahoo" -> { chooser = false; addForm = prefilledAccount(email, MailProvider.YAHOO) }
                "icloud" -> { chooser = false; addForm = prefilledAccount(email, MailProvider.ICLOUD) }
                else -> { chooser = false; addForm = prefilledAccount(email, MailProvider.OTHER) }
            }
        }
        return
    }
    addForm?.let { draft ->
        AccountEditor(
            api, draft, null, caps ?: IntegrationCaps(),
            onMicrosoftSignIn = { kind -> addForm = null; chooser = true; signIn = AddSignIn("microsoft", kind) },
            onGoogleSignIn = { addForm = null; chooser = true; signIn = AddSignIn("google", null) },
            onSignInAgain = null,
            close = { addForm = null; chooser = true },
            onChanged = { addForm = null; chooser = false; onChanged() },
            globalCategorization = false
        )
        return
    }
    editing?.let { account ->
        val oauth = account.str("oauth_provider")
        AccountEditor(
            api, account, onOAuth, caps ?: IntegrationCaps(),
            onMicrosoftSignIn = null, onGoogleSignIn = null,
            onSignInAgain = if (oauth in setOf("google", "microsoft")) ({ repair = account }) else null,
            close = { editing = null; editorTarget = null },
            onChanged = { editing = null; editorTarget = null; onChanged() },
            globalCategorization = globalCategorization,
            initialTarget = editorTarget
        )
        return
    }
    aliases?.let { account ->
        AliasList(api, account, { aliases = null }, onChanged)
        return
    }
    mapping?.let { account ->
        FolderMappingEditor(api, account, { mapping = null }) {
            mapping = null
            onChanged()
        }
        return
    }
    removing?.let { account ->
        AccountRemoval(api, account, { removing = null }) {
            removing = null
            onChanged()
        }
    }

    fun perform(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            val message = try {
                action().also { onChanged() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.userMessage()
            } finally {
                busy = false
            }
            messages.currentSnackbarData?.dismiss()
            messages.showSnackbar(message)
        }
    }

    Scaffold(
        topBar = {
            DirectoryBar(tr("이메일 계정"), onBack) {
                BarIcon(Icons.Outlined.Refresh, tr("계정 새로고침"), !busy, onChanged)
            }
        },
        snackbarHost = { SnackbarHost(messages) },
        floatingActionButton = {
            if (!api.demo) ExtendedFloatingActionButton(
                onClick = { if (!busy) chooser = true },
                modifier = Modifier.semantics { contentDescription = tr("계정 추가") },
                icon = { Icon(Icons.Outlined.Add, null) },
                text = { Text(tr("계정 추가"), Modifier.clearAndSetSemantics {}) }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.fillMaxHeight().widthIn(max = 840.dp).fillMaxWidth(), contentPadding = PaddingValues(bottom = 100.dp)) {
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (api.demo || accounts.isEmpty()) item {
                Text(if (api.demo) tr("체험 모드에서는 발신 정보와 별칭을 변경해 볼 수 있습니다. 앱을 종료하면 변경 사항이 사라집니다.")
                    else tr("IMAP과 SMTP를 지원하는 이메일 계정을 추가하세요."),
                    Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(accounts, key = { _, account -> account.id }) { index, account ->
                val id = account.id
                val enabled = account.optBoolean("enabled", true)
                val name = account.str("name")
                val lastSync = messageDate(account.str("last_sync"), true)
                val errorInfo = describeAccountError(account, isAdmin)
                val activeProgress = progress[id]
                var expanded by remember { mutableStateOf(false) }
                fun reconnect() = perform {
                    val result = api.request("POST", "/accounts/${encode(id)}/reconnect?wait=1") as JSONObject
                    when (result.str("connection")) {
                        "connected" -> tr("메일 서버에 연결했습니다.")
                        "failed" -> result.str("error").ifBlank { tr("메일 서버에 연결하지 못했습니다.") }
                        else -> tr("서버에 연결하는 중입니다.")
                    }
                }
                Column {
                    ListItem(
                        content = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(account.str("email_address"))
                                if (!enabled) Text(tr("사용 중지"))
                                else {
                                    if (errorInfo != null) Text("⚠ ${errorInfo.label}", color = MaterialTheme.colorScheme.error)
                                    else Text("● ${tr("연결됨")}", color = MaterialTheme.colorScheme.primary)
                                    val imap = account.str("imap_host")
                                    val smtp = account.str("smtp_host")
                                    if (imap.isNotBlank() || smtp.isNotBlank()) {
                                        Text(
                                            listOfNotNull(
                                                imap.takeIf { it.isNotBlank() }?.let { "IMAP $it:${account.str("imap_port").ifBlank { "993" }}" },
                                                smtp.takeIf { it.isNotBlank() }?.let { "SMTP $it:${account.str("smtp_port").ifBlank { "587" }}" }
                                            ).joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    Text(tr("마지막 동기화  {1}", lastSync.ifBlank { tr("없음") }),
                                        style = MaterialTheme.typography.bodySmall)
                                    if (account.str("sync_error").isNotEmpty() && errorInfo == null) {
                                        Text(listOf(account.str("sync_error_code"), account.str("sync_error"))
                                            .filter { it.isNotBlank() }.joinToString(" · "), color = MaterialTheme.colorScheme.error)
                                    }
                                    if (activeProgress != null) {
                                        val total = if (activeProgress.isNull("total")) 0 else activeProgress.optInt("total")
                                        if (total > 0) {
                                            val synced = activeProgress.optInt("synced").coerceIn(0, total)
                                            Text(tr("{1} / {2} 메시지가 색인화됨", synced, total),
                                                style = MaterialTheme.typography.bodySmall)
                                            val fraction = (synced.toFloat() / total).coerceIn(0f, 1f)
                                            Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
                                                .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.extraSmall)) {
                                                Box(Modifier.fillMaxWidth(fraction).height(3.dp)
                                                    .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.extraSmall))
                                            }
                                        } else {
                                            Text(tr("메시지 색인을 생성하는 중..."), style = MaterialTheme.typography.bodySmall)
                                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                                        }
                                    }
                                }
                            }
                        },
                        leadingContent = { AccountMark(account) },
                        trailingContent = {
                            Box {
                                BarIcon(Icons.Outlined.MoreVert, tr("{1} 더보기", name), !busy) { expanded = true }
                                DropdownMenu(expanded, { expanded = false }) {
                                    @Composable fun menuItem(label: String, available: Boolean = true, action: () -> Unit) {
                                        DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; action() }, enabled = available)
                                    }
                                    menuItem(tr("계정 수정")) { editorTarget = null; editing = account }
                                    if (onOAuth != null && account.str("oauth_provider").isNotBlank()) {
                                        menuItem(tr("로그인 다시 연결")) { onOAuth?.invoke() }
                                    }
                                    menuItem(tr("발신 별칭")) { aliases = account }
                                    if (!api.demo) menuItem(tr("기본 폴더 지정")) { mapping = account }
                                    if (enabled && !api.demo) {
                                        menuItem(tr("다시 연결")) { reconnect() }
                                        menuItem(tr("폴더 목록 동기화")) {
                                            perform {
                                                api.request("POST", "/mail/sync-folders", json("accountId" to id))
                                                tr("폴더 목록을 동기화합니다.")
                                            }
                                        }
                                        menuItem(tr("전체 메일 다시 색인"), available = activeProgress == null) {
                                            perform {
                                                val data = api.request("POST", "/accounts/${encode(id)}/reindex") as JSONObject
                                                if (data.optBoolean("alreadyRunning")) tr("이미 색인을 만들고 있습니다.")
                                                else tr("메일 색인 작업을 시작했습니다.")
                                            }
                                        }
                                    }
                                    fun move(to: Int) = perform {
                                        api.request("PATCH", "/accounts/order", reorderAccounts(accounts, index, to))
                                        tr("계정 순서를 변경했습니다.")
                                    }
                                    if (index > 0) menuItem(tr("위로 이동")) { move(index - 1) }
                                    if (index < accounts.lastIndex) menuItem(tr("아래로 이동")) { move(index + 1) }
                                    if (!api.demo) {
                                        HorizontalDivider()
                                        DropdownMenuItem(text = { Text(tr("계정 삭제"), color = MaterialTheme.colorScheme.error) },
                                            onClick = { expanded = false; removing = account })
                                    }
                                }
                            }
                        },
                        enabled = !busy, onClick = { editorTarget = null; editing = account }
                    )
                    if (errorInfo != null) AccountErrorCallout(
                        account, isAdmin,
                        onRetry = { reconnect() },
                        onSignIn = { repair = account },
                        onEdit = { editorTarget = null; editing = account },
                        onOpenIntegrations = if (isAdmin) onOpenIntegrations else null
                    )
                }
                HorizontalDivider()
            }
            if (!api.demo) item {
                if (onOAuth != null) DirectoryAction(tr("Google 또는 Microsoft 연결"), Icons.Outlined.AccountCircle, !busy, onClick = onOAuth)
                else Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    WebAccessButton(api, tr("Google 또는 Microsoft 로그인으로 연결"))
                }
            }
        }
        }
    }
    entryPicker?.let { entry ->
        AlertDialog(
            onDismissRequest = { entryPicker = null },
            title = { Text(tr("계정 선택")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    accounts.forEach { account ->
                        ListItem(
                            content = { Text(account.str("name")) },
                            supportingContent = { Text(account.str("email_address")) },
                            modifier = Modifier.clickable {
                                entryPicker = null
                                openEntryFor(account, entry)
                            }
                        )
                    }
                }
            },
            confirmButton = { TextButton({ entryPicker = null }) { Text(tr("취소")) } }
        )
    }
}

@Composable
private fun OAuthFlowScaffold(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { DirectoryBar(title, back) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun AddAccountChooser(
    caps: IntegrationCaps?, loading: Boolean, isAdmin: Boolean, onOpenSettings: (() -> Unit)?,
    onCancel: () -> Unit, onChoose: (String, String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    val personalOff = tr("이 서버에서는 사용할 수 없습니다.")
    val tiles = listOf(
        Triple("microsoftPersonal", tr("Outlook.com, Hotmail, Live, MSN"),
            if (!loading && caps?.microsoftPersonal != true) personalOff else tr("Microsoft로 로그인")),
        Triple("microsoftWork", tr("Microsoft 365(회사 또는 학교)"),
            if (!loading && caps?.microsoftWork != true) personalOff else tr("조직의 Microsoft 계정으로 로그인")),
        Triple("gmail", "Gmail", if (caps?.googleSignIn == true) tr("Google로 로그인") else tr("앱 비밀번호 사용")),
        Triple("yahoo", "Yahoo Mail", tr("앱 비밀번호 사용")),
        Triple("icloud", "iCloud Mail", tr("앱 전용 비밀번호 사용")),
        Triple("other", tr("기타(IMAP)"), tr("서버 설정 입력"))
    )
    fun choose(choice: String) = onChoose(choice, email.trim())
    fun submit() {
        val provider = detectProvider(email)
        if (provider == null) {
            notice = tr("you@example.com 같은 이메일 주소를 입력하세요.")
            return
        }
        if (provider == MailProvider.MICROSOFT_PERSONAL && !loading && caps?.microsoftPersonal != true) {
            notice = personalOff
            return
        }
        notice = ""
        val choice = when (provider) {
            MailProvider.MICROSOFT_PERSONAL -> "microsoftPersonal"
            MailProvider.GMAIL -> "gmail"
            MailProvider.YAHOO -> "yahoo"
            MailProvider.ICLOUD -> "icloud"
            MailProvider.OTHER -> "other"
        }
        choose(choice)
    }
    Scaffold(topBar = { DirectoryBar(tr("계정 추가"), onCancel) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("이메일 계정 추가"), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = email, onValueChange = { email = it; notice = "" }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("이메일 주소")) }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Email)
            )
            FilledTonalButton(onClick = ::submit) { Text(tr("계속")) }
            if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.error)
            Text(tr("또는 제공업체 선택"), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            tiles.forEach { (id, title, sub) ->
                val disabled = if (id == "microsoftPersonal") !loading && caps?.microsoftPersonal != true
                    else if (id == "microsoftWork") !loading && caps?.microsoftWork != true else false
                OutlinedCard(
                    onClick = { if (!disabled) choose(id) },
                    modifier = Modifier.fillMaxWidth(), enabled = !disabled
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.Mail, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            Text(sub, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (isAdmin && onOpenSettings != null &&
                (!loading && (caps?.microsoftPersonal != true || caps?.microsoftWork != true))) {
                TextButton({ onOpenSettings?.invoke() }) { Text(tr("이메일 제공자 설정 열기")) }
            }
        }
    }
}

@Composable
private fun AccountErrorCallout(
    account: JSONObject, isAdmin: Boolean, onRetry: () -> Unit, onSignIn: () -> Unit, onEdit: () -> Unit,
    onOpenIntegrations: (() -> Unit)?
) {
    val info = describeAccountError(account, isAdmin) ?: return
    val context = LocalContext.current
    var showDetail by remember(account.id) { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(info.title, style = MaterialTheme.typography.titleSmall)
            if (info.body.isNotBlank()) Text(info.body)
            if (info.steps.isNotEmpty()) Column {
                info.steps.forEachIndexed { i, step -> Text("${i + 1}. $step") }
            }
            info.outro?.let { Text(it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                info.actions.forEachIndexed { index, action ->
                    when (action) {
                        AccountErrorAction.OPEN_OUTLOOK -> {
                            val open: () -> Unit = { runCatching { openMailBrowser(context, OUTLOOK_WEB_URL) }; Unit }
                            if (index == 0) FilledTonalButton(open) { Text(tr("Outlook.com 열기")) }
                            else OutlinedButton(open) { Text(tr("Outlook.com 열기")) }
                        }
                        AccountErrorAction.RETRY -> if (index == 0) FilledTonalButton(onRetry) { Text(tr("다시 시도")) }
                            else OutlinedButton(onRetry) { Text(tr("다시 시도")) }
                        AccountErrorAction.SIGN_IN -> if (index == 0) FilledTonalButton(onSignIn) { Text(tr("다시 로그인")) }
                            else OutlinedButton(onSignIn) { Text(tr("다시 로그인")) }
                        AccountErrorAction.EDIT -> if (index == 0) FilledTonalButton(onEdit) { Text(tr("계정 편집")) }
                            else OutlinedButton(onEdit) { Text(tr("계정 편집")) }
                        AccountErrorAction.ADMIN -> if (isAdmin && onOpenIntegrations != null) {
                            if (index == 0) FilledTonalButton({ onOpenIntegrations?.invoke() }) { Text(tr("이메일 제공자 설정 열기")) }
                            else OutlinedButton({ onOpenIntegrations?.invoke() }) { Text(tr("이메일 제공자 설정 열기")) }
                        }
                    }
                }
            }
            TextButton({ showDetail = !showDetail }) { Text(if (showDetail) tr("세부 정보 숨기기") else tr("세부 정보")) }
            if (showDetail) Text(info.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// Resolve the web green token to a stable sRGB value for the account API.
internal val accountPalette get() = linkedMapOf(
    "#6366F1" to tr("남색"), "#8B5CF6" to tr("보라색"), "#EC4899" to tr("분홍색"),
    "#EF4444" to tr("빨간색"), "#F97316" to tr("주황색"), "#EAB308" to tr("노랑"),
    "#146C2E" to tr("녹색"), "#06B6D4" to tr("하늘색"), "#3B82F6" to tr("파란색"),
    "#14B8A6" to tr("청록색")
)

private val accountIconChoices = listOf("🏠", "💼", "🏢", "🎓", "🛒", "💰", "👨‍👩‍👧", "❤️", "🎮", "✈️", "📦", "🔒")

private fun String.accountTint(): Color? {
    if (length != 7 || !startsWith('#')) return null
    val rgb = substring(1).toIntOrNull(16) ?: return null
    return Color(rgb or 0xff000000.toInt())
}

private fun Color.ink() = if (luminance() > .179f) Color.Black else Color.White

@Composable
internal fun AccountMark(account: JSONObject, size: Dp = 40.dp) {
    val icon = account.str("icon")
    val tint = account.str("color").accountTint()?.takeIf { icon.isBlank() }
    Surface(shape = CircleShape, color = tint ?: MaterialTheme.colorScheme.secondaryContainer,
        contentColor = tint?.ink() ?: MaterialTheme.colorScheme.onSecondaryContainer) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            if (icon.isBlank()) Icon(Icons.Outlined.Mail, null, Modifier.size(size * .55f))
            else Text(icon, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
    }
}

@Composable
private fun AccountColor(value: String, enabled: Boolean, modifier: Modifier = Modifier, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 7) change(it) }, modifier.fillMaxWidth(),
        label = { Text(tr("계정 색상 (#RRGGBB)")) }, singleLine = true, readOnly = !enabled,
        trailingIcon = { value.accountTint()?.let { Surface(Modifier.size(24.dp), CircleShape, color = it) {} } })
    FlowRow(Modifier.fillMaxWidth().selectableGroup()) {
        for ((hex, name) in accountPalette) {
            val selected = hex.equals(value, true)
            val color = checkNotNull(hex.accountTint())
            IconToggleButton(selected, { change(hex) }, enabled = enabled,
                modifier = Modifier.size(48.dp).semantics { contentDescription = name }) {
                Surface(Modifier.size(32.dp), CircleShape, color = color, contentColor = color.ink()) {
                    if (selected) Icon(Icons.Outlined.Check, null, Modifier.padding(4.dp))
                }
            }
        }
    }
}

private val hostPresets get() = mapOf(
    "Gmail" to "gmail.com", "iCloud" to "mail.me.com", "Yahoo" to "mail.yahoo.com",
    "Yahoo! JAPAN" to "mail.yahoo.co.jp", tr("네이버") to "naver.com"
)

@Composable
private fun AccountEditor(
    api: MailApi, account: JSONObject, onOAuth: (() -> Unit)?, caps: IntegrationCaps,
    onMicrosoftSignIn: ((String) -> Unit)?, onGoogleSignIn: (() -> Unit)?, onSignInAgain: (() -> Unit)?,
    close: () -> Unit, onChanged: () -> Unit,
    globalCategorization: Boolean = false,
    initialTarget: AccountEditorTarget? = null
) {
    val adding = account.id.isEmpty()
    val original = remember(account) { AccountFields(account) }
    val originalCategorization = account.optBoolean("categorization_enabled")
    var form by retain(account) { mutableStateOf(original) }
    var categorization by retain(account) { mutableStateOf(originalCategorization) }
    // Never put credentials in an instance-state bundle.
    var password by retain(account) { mutableStateOf("") }
    var smtpPassword by retain(account) { mutableStateOf("") }
    var warnTls by remember { mutableStateOf(false) }
    var allowInsecureTls by remember { mutableStateOf(false) }
    var detectedAuthserv by remember { mutableStateOf<JSONObject?>(null) }
    var authEdited by remember(account) { mutableStateOf(original.user.isNotBlank() && original.user != original.email) }
    val context = LocalContext.current
    val oauthProvider = account.str("oauth_provider")
    val microsoftHost = isMicrosoftImapHost(form.imapHost)
    val blockedMicrosoftHost = adding && microsoftHost
    val msKind = caps.microsoftKind(form.email)
    val msOffered = caps.microsoftOffered(msKind)
    val targetRequester = remember(initialTarget) { BringIntoViewRequester() }
    LaunchedEffect(initialTarget) {
        if (initialTarget == null) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        try { targetRequester.bringIntoView() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {}
    }

    LaunchedEffect(api, account.str("id")) {
        detectedAuthserv = null
        if (api.demo) return@LaunchedEffect
        try {
            val settings = (api.request("GET", "/admin/settings") as? JSONObject)?.optJSONObject("settings")
            allowInsecureTls = settings?.str("allow_insecure_tls") == "true"
        } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }
    LaunchedEffect(api, adding, form.antispam, account.str("id")) {
        detectedAuthserv = null
        if (!adding && form.antispam && !api.demo) {
            try {
                detectedAuthserv = api.request("GET", "/spam/authserv-ids?accountId=${encode(account.id)}") as? JSONObject
            } catch (e: CancellationException) { throw e } catch (_: Exception) { detectedAuthserv = null }
        }
    }

    DirectoryEditor(
        title = if (adding) tr("계정 추가") else tr("계정 수정"),
        dirty = form != original || password.isNotEmpty() || smtpPassword.isNotEmpty() ||
            (!adding && !api.demo && categorization != originalCategorization),
        close = close, onChanged = onChanged,
        saveEnabled = !blockedMicrosoftHost,
        save = {
            require(!(adding && isMicrosoftImapHost(form.imapHost))) {
                tr("Outlook.com/Hotmail에는 OAuth2(최신 인증)가 필요합니다.")
            }
            val data = m3AccountPayload(
                account, form, password, smtpPassword,
                if (!adding && !api.demo) categorization else null
            )
            if (adding) api.request("POST", "/accounts", data)
            else api.request("PUT", "/accounts/${encode(account.id)}", data)
        }
    ) { enabled ->
        if (!adding) Text(account.str("email_address"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        DirectorySection(tr("계정 정보"))
        DirectoryField(tr("표시 이름"), form.name, enabled) { form = form.copy(name = it) }
        DirectoryField(tr("이메일 주소"), form.email, enabled && adding, keyboard = KeyboardType.Email) {
            var next = form.copy(email = it)
            if (adding && !authEdited) next = next.copy(user = it)
            form = next
        }
        DirectoryField(tr("보낸 사람 이름 (선택)"), form.sender, enabled) { form = form.copy(sender = it) }
        val activeIcon = form.icon.ifBlank { null }
        Text(tr("계정 아이콘 (이모지 1개)"), style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (choice in listOf<String?>(null) + accountIconChoices) {
                FilterChip(
                    selected = activeIcon == choice,
                    onClick = { if (enabled) form = form.copy(icon = choice ?: "") },
                    label = { Text(choice ?: tr("없음 (색상 점)")) },
                    enabled = enabled
                )
            }
        }
        DirectoryField(
            tr("또는 이모지 입력"),
            if (activeIcon != null && activeIcon !in accountIconChoices) form.icon else "",
            enabled
        ) { if (it.length <= 32) form = form.copy(icon = it.trim()) }
        AccountColor(
            form.color, enabled,
            if (initialTarget == AccountEditorTarget.COLOR) Modifier.bringIntoViewRequester(targetRequester) else Modifier
        ) { form = form.copy(color = it) }
        if (!adding && !api.demo) {
            DirectorySwitch(tr("계정 사용"), form.enabled, enabled) { form = form.copy(enabled = it) }
            DirectorySwitch(tr("통합 받은편지함에 포함"), form.unified, enabled) { form = form.copy(unified = it) }
            DirectorySwitch(tr("새 메일 알림"), form.notifications, enabled) { form = form.copy(notifications = it) }
            HorizontalDivider()
            M3AccountCategorization(globalCategorization, categorization, enabled) { categorization = it }
        }
        HorizontalDivider()
        if (api.demo) {
            Text(tr("체험 모드에서는 실제 메일 서버에 연결하지 않습니다."), style = MaterialTheme.typography.bodyMedium)
        } else if (oauthProvider.isNotEmpty()) {
            DirectorySection(tr("외부 로그인"))
            Text(
                if (oauthProvider == "google") tr("Google로 {1} 계정에 로그인됨", account.str("email_address"))
                else tr("Microsoft로 {1} 계정에 로그인됨", account.str("email_address")),
                style = MaterialTheme.typography.bodyMedium
            )
            if (oauthProvider == "microsoft") {
                DirectoryField(tr("열 사서함"), form.user, enabled, keyboard = KeyboardType.Email) {
                    form = form.copy(user = it)
                }
                Text(tr("공유 또는 위임된 사서함이면 해당 주소를 입력하세요. 본인 사서함이면 그대로 두세요."),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (onSignInAgain != null) OutlinedButton({ onSignInAgain?.invoke() }, enabled = enabled) { Text(tr("다시 로그인")) }
            else if (onOAuth != null) FilledTonalButton({ onOAuth?.invoke() }, enabled = enabled) { Text(tr("기존 계정 다시 인증")) }
            else WebAccessButton(api, tr("기존 계정 다시 인증"))
            Text(tr("서버 정보는 이 로그인에서 가져옵니다. 계정이 연결되지 않으면 다시 로그인하세요."),
                style = MaterialTheme.typography.bodySmall)
        } else {
            if (adding) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((name, domain) in hostPresets) {
                        AssistChip(onClick = {
                            val japan = domain == "mail.yahoo.co.jp"
                            form = form.copy(imapHost = "imap.$domain", smtpHost = "smtp.$domain",
                                imapPort = "993", smtpPort = if (japan) "465" else "587",
                                smtpTls = if (japan) "SSL" else "STARTTLS", skipVerify = false)
                        }, label = { Text(name) }, enabled = enabled)
                    }
                }
            }
            DirectorySection(
                tr("받는 메일 · IMAP"),
                if (initialTarget == AccountEditorTarget.IMAP) Modifier.bringIntoViewRequester(targetRequester) else Modifier
            )
            ServerFields(form.imapHost, form.imapPort, enabled,
                { form = form.copy(imapHost = it) }, { form = form.copy(imapPort = it) })
            DirectoryField(tr("사용자 이름"), form.user, enabled, keyboard = KeyboardType.Email) {
                authEdited = true
                form = form.copy(user = it)
            }
            DirectoryField(tr("비밀번호 또는 앱 비밀번호"), password, enabled, keyboard = KeyboardType.Password) { password = it }
            Text(when {
                !adding -> tr("비밀번호를 비워 두면 기존 비밀번호가 유지됩니다.")
                form.imapHost.trim().equals("imap.mail.yahoo.co.jp", true) -> tr("사용자 이름이 비어 있으면 이메일 주소에서 @ 앞의 아이디만 사용합니다.")
                else -> tr("사용자 이름이 비어 있으면 이메일 주소를 사용합니다.")
            },
                style = MaterialTheme.typography.bodySmall)
            if (allowInsecureTls) {
                DirectorySwitch(tr("서버 인증서 검증"), !form.skipVerify, enabled) {
                    if (it) form = form.copy(skipVerify = false) else warnTls = true
                }
                if (form.skipVerify) Text(tr("인증서 검증이 꺼져 있습니다."), color = MaterialTheme.colorScheme.error)
            }
            if (microsoftHost) {
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tr("Outlook.com/Hotmail에는 OAuth2(최신 인증)가 필요합니다."),
                            style = MaterialTheme.typography.titleSmall)
                        Text(when {
                            adding && msOffered && onMicrosoftSignIn != null ->
                                tr("Microsoft는 더 이상 Outlook.com, Hotmail, Live, MSN 사서함의 비밀번호를 받지 않습니다. 대신 Microsoft로 로그인하세요. 앱 비밀번호가 필요 없습니다.")
                            caps.microsoftPersonal ->
                                tr("Microsoft는 더 이상 Outlook.com, Hotmail, Live, MSN 사서함의 비밀번호를 받지 않습니다. 대신 계정 추가에서 'Microsoft로 로그인'으로 이 사서함을 추가하세요.")
                            else ->
                                tr("Microsoft는 더 이상 Outlook.com, Hotmail, Live, MSN 사서함의 비밀번호를 받지 않으며, 이 서버에는 Microsoft 로그인이 설정되어 있지 않습니다. 관리자에게 이메일 제공업체에서 켜 달라고 요청하세요.")
                        })
                        if (adding && msOffered && onMicrosoftSignIn != null) {
                            FilledTonalButton({ onMicrosoftSignIn?.invoke(msKind) }, enabled = enabled) { Text(tr("Microsoft로 로그인")) }
                        }
                    }
                }
            }
            if (adding && form.imapHost.trim().equals("imap.gmail.com", true)) {
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (caps.googleSignIn && onGoogleSignIn != null) {
                            Text(tr("Gmail 및 Google Workspace 사서함은 앱 비밀번호 대신 Google로 로그인할 수 있습니다."))
                            FilledTonalButton({ onGoogleSignIn?.invoke() }, enabled = enabled) { Text(tr("Google로 로그인")) }
                        } else {
                            Text(tr("Gmail에는 일반 비밀번호가 아닌 앱 비밀번호가 필요합니다. Google 계정에서 2단계 인증을 켠 다음 앱 비밀번호를 만들어 비밀번호 칸에 입력하세요."))
                            TextButton({
                                runCatching { openMailBrowser(context, "https://myaccount.google.com/apppasswords") }
                            }) { Text(tr("앱 비밀번호 만들기")) }
                        }
                    }
                }
            }
            DirectorySection(
                tr("보내는 메일 · SMTP"),
                if (initialTarget == AccountEditorTarget.SMTP) Modifier.bringIntoViewRequester(targetRequester) else Modifier
            )
            ServerFields(form.smtpHost, form.smtpPort, enabled, { form = form.copy(smtpHost = it) }, {
                form = form.copy(smtpPort = it, smtpTls = if (it == "465") "SSL" else "STARTTLS")
            })
            DirectoryChoice(tr("연결 보안"), form.smtpTls,
                mapOf("STARTTLS" to "STARTTLS", "SSL" to "SSL/TLS"),
                enabled && form.smtpPort != "465") { form = form.copy(smtpTls = it) }
            DirectoryField(tr("SMTP 사용자 이름 (선택)"), form.smtpUser, enabled, keyboard = KeyboardType.Email) { form = form.copy(smtpUser = it) }
            DirectoryField(tr("SMTP 비밀번호 (선택)"), smtpPassword, enabled, keyboard = KeyboardType.Password) { smtpPassword = it }
            Text(tr("SMTP 사용자 이름을 비워 두면 IMAP 로그인 정보를 사용합니다."), style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        DirectorySection(tr("발신 설정"))
        if (!adding) {
            DirectoryField(
                tr("자동 참조"), form.cc, enabled,
                if (initialTarget == AccountEditorTarget.AUTO_CC) Modifier.bringIntoViewRequester(targetRequester) else Modifier,
                keyboard = KeyboardType.Email
            ) { form = form.copy(cc = it) }
            DirectoryField(
                tr("자동 숨은참조"), form.bcc, enabled,
                if (initialTarget == AccountEditorTarget.AUTO_BCC) Modifier.bringIntoViewRequester(targetRequester) else Modifier,
                keyboard = KeyboardType.Email
            ) { form = form.copy(bcc = it) }
            Text(tr("이 주소에서 작성하는 메일에 자동으로 추가합니다. 쉼표, 세미콜론 또는 공백으로 구분해 각각 최대 10개까지 입력하세요."),
                style = MaterialTheme.typography.bodySmall)
        }
        Column(
            if (initialTarget == AccountEditorTarget.SIGNATURE) Modifier.bringIntoViewRequester(targetRequester) else Modifier
        ) {
            DirectorySwitch(tr("서명 자동 추가"), form.signatureEnabled, enabled) { form = form.copy(signatureEnabled = it) }
            AccountSignature(form.signature, enabled) { form = form.copy(signature = it) }
        }
        if (!adding) {
            HorizontalDivider()
            DirectorySection(tr("스팸방지"))
            DirectorySwitch(tr("이 계정에 스팸 방지 활성화"), form.antispam, enabled) { form = form.copy(antispam = it) }
            if (form.antispam) {
                DirectoryField(tr("신뢰할 수 있는 인증-결과 ID"), form.trustedAuthserv, enabled) {
                    form = form.copy(trustedAuthserv = it)
                }
                Text(tr("이 ID로 작성된 인증-결과 헤더만 신뢰할 수 있습니다. 모두 무시하려면 비워 두십시오. 신뢰할 수 없는 헤더는 패스를 포함한 모든 결과를 요구할 수 있습니다."),
                    style = MaterialTheme.typography.bodySmall)
                val found = detectedAuthserv
                if (found != null) {
                    val values = found.optJSONArray("detected")?.objects().orEmpty()
                    if (found.optInt("analyzed") > 0 && values.isNotEmpty()) {
                        Text(tr("최근 메일에 표시됨(사용하려면 클릭):"), style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            values.forEach { entry ->
                                OutlinedButton({
                                    form = form.copy(trustedAuthserv = entry.str("id"))
                                }, enabled = enabled) {
                                    Text("${entry.str("id")} · ${entry.optInt("count")}/${found.optInt("analyzed")}")
                                }
                            }
                        }
                        Text(tr("메일 제공업체의 수신 서버로 인식되는 ID만 신뢰하세요."),
                            style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(tr("아직 데이터가 없습니다. 이 계정에 스팸 방지가 활성화되면 메시지가 검사됩니다."),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    if (warnTls) AlertDialog(
        onDismissRequest = { warnTls = false },
        title = { Text(tr("인증서 검증을 끌까요?")) },
        text = { Text(tr("연결한 서버의 신원을 확인할 수 없어 로그인 정보와 메일 내용이 노출될 수 있습니다. 서버 관리자가 허용한 경우에만 적용됩니다.")) },
        confirmButton = {
            TextButton({ form = form.copy(skipVerify = true); warnTls = false }) {
                Text(tr("검증 끄기"), color = MaterialTheme.colorScheme.error)
            }
        }, dismissButton = { TextButton({ warnTls = false }) { Text(tr("취소")) } }
    )
}

@Composable
private fun ServerFields(host: String, port: String, enabled: Boolean, onHost: (String) -> Unit, onPort: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DirectoryField(tr("서버 주소"), host, enabled, Modifier.weight(1f), KeyboardType.Uri, onHost)
        DirectoryField(tr("포트"), port, enabled, Modifier.width(100.dp), KeyboardType.Number, onPort)
    }
}
