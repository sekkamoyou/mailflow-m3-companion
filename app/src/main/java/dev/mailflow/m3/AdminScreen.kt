@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

@Composable
fun AdminScreen(
    mail: Mailbox,
    openOAuth: Boolean = false,
    onOAuthConsumed: () -> Unit = {},
    back: () -> Unit
) {
    if (!mail.user.optBoolean("isAdmin") || mail.api.demo) {
        AdminFrame(tr("서버 관리"), back) { AdminNote(tr("관리자 계정으로 로그인하세요.")) }
        return
    }
    val entry = LocalSettingsEntry.current
    var route by rememberSaveable {
        mutableStateOf(if (openOAuth) AdminRoute.OAUTH else settingsAdminRoute(entry))
    }
    LaunchedEffect(openOAuth) {
        if (openOAuth) {
            route = AdminRoute.OAUTH
            onOAuthConsumed()
        }
    }
    val home = {
        if (settingsAdminRoute(entry) == route && route != null) back() else route = null
    }
    val api = mail.api
    AnimatedContent(route, label = tr("관리 메뉴")) { page ->
        when (page) {
            AdminRoute.USERS -> AdminUsers(mail, home)
            AdminRoute.INVITES -> AdminInvites(api, home)
            AdminRoute.EVENTS -> AdminEvents(api, home)
            AdminRoute.POLICY -> AdminPolicy(mail, home)
            AdminRoute.OIDC -> AdminProviders(api, home)
            AdminRoute.OAUTH -> AdminOAuth(api, home)
            AdminRoute.SMTP -> AdminSmtp(api, home)
            AdminRoute.AI -> AdminAi(api, home)
            AdminRoute.WEBHOOKS -> WebhookPolicy(mail, home)
            AdminRoute.BACKUP -> BackupScreen(mail, home)
            AdminRoute.DIAGNOSTICS -> DiagnosticsScreen(mail, home)
            AdminRoute.ABOUT -> AdminAbout(mail, home) { route = AdminRoute.DIAGNOSTICS }
            null -> AdminFrame(tr("서버 관리"), back) {
                var query by rememberSaveable { mutableStateOf("") }
                AdminHomeSearchField(query) { query = it }
                if (query.isBlank()) {
                    AdminNote((api as? HttpMailApi)?.origin.orEmpty())
                    var shownGroup: AdminHomeGroup? = null
                    for (item in AdminRoute.entries) {
                        if (item.group != shownGroup) {
                            AdminHomeGroupHeading(item.group.label)
                            shownGroup = item.group
                        }
                        AdminRow(item.title, item.summary, item.icon) { route = item }
                    }
                    BusinessNotice(api)
                } else {
                    val results = matchingAdminRoutes(query)
                    if (results.isEmpty()) {
                        Text(
                            tr("‘{1}’과(와) 일치하는 설정이 없습니다.", query.trim()),
                            Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    } else {
                        results.forEach { item ->
                            AdminRow(item.title, item.breadcrumb, item.icon, showIcon = false) {
                                query = ""
                                route = item
                            }
                        }
                    }
                }
            }
        }
    }
}

// One GET per signed-in MailApi shared by the inbox overlay and admin home, including
// during page transitions. A new MailApi (login/logout) naturally starts a new cache entry.
internal object BusinessNoticeRequests {
    private val mutex = Mutex()
    private val stateLock = Any()
    private var cachedApi: MailApi? = null
    private var cachedShow: Boolean? = null

    fun cached(api: MailApi): Boolean? = synchronized(stateLock) {
        if (cachedApi === api) cachedShow else null
    }

    suspend fun load(api: MailApi): Boolean = mutex.withLock {
        val hit = synchronized(stateLock) { if (cachedApi === api) cachedShow else null }
        if (hit != null) {
            hit
        } else {
            try {
                val show = api.getAdmin("/admin/business-notice").optBoolean("show")
                synchronized(stateLock) {
                    cachedApi = api
                    cachedShow = show
                }
                show
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false } // Optional notice never blocks navigation or admin.
        }
    }

    suspend fun choose(api: MailApi, choice: String) {
        api.request("POST", "/admin/business-notice", json("choice" to choice))
        mutex.withLock {
            synchronized(stateLock) {
                if (cachedApi === api) cachedShow = false
            }
        }
    }
}

@Composable
internal fun BusinessNotice(api: MailApi, floating: Boolean = false) {
    if (api.demo) return
    var show by remember(api) { mutableStateOf(BusinessNoticeRequests.cached(api) == true) }
    LaunchedEffect(api) {
        show = BusinessNoticeRequests.load(api)
    }
    if (!show) return
    val uri = LocalUriHandler.current
    val actions = rememberAdminActions()
    val content: @Composable ColumnScope.() -> Unit = {
        Text(
            tr("비즈니스 라이선스"),
            modifier = Modifier.padding(top = if (floating) 0.dp else 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        AdminNote(tr("회사에서 MailFlow를 사용한다면 비즈니스 라이선스를 검토해 보세요."))
        TextButton({ actions.run { uri.openUri("https://mailflow.sh/#pricing") } }) { Text(tr("라이선스 안내")) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((key, label) in listOf("licensed" to tr("이미 보유"), "not_business" to tr("개인용"), "later" to tr("나중에"))) {
                OutlinedButton({
                    actions.run {
                        BusinessNoticeRequests.choose(api, key)
                        show = false
                    }
                }, enabled = !actions.busy) { Text(label) }
            }
        }
        if (actions.error.isNotEmpty()) AdminNote(actions.error, danger = true)
    }
    if (floating) {
        Surface(
            Modifier.padding(12.dp).widthIn(max = 340.dp).heightIn(max = 280.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState())
            ) { content() }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

internal suspend fun MailApi.getAdmin(path: String) = request("GET", path) as JSONObject

internal class AdminActions(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    var notice by mutableStateOf("")
    var revision by mutableIntStateOf(0)
        private set
    var hasEdits = false
        private set
    var confirmation by mutableStateOf<Confirmation?>(null)

    class Confirmation(val label: String, val message: String, val destructive: Boolean, val action: suspend () -> Unit)

    fun reload() { revision++ }

    // Forms rendered inside AdminLoad are discarded when their server data is replaced.
    @Composable fun WatchEdits(dirty: Boolean) {
        DisposableEffect(dirty) {
            hasEdits = dirty
            onDispose { hasEdits = false }
        }
    }

    fun confirm(label: String, message: String, destructive: Boolean = false, action: suspend () -> Unit) {
        if (!busy) confirmation = Confirmation(label, message, destructive, action)
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        error = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }
}

@Composable
internal fun rememberAdminActions(): AdminActions {
    val scope = rememberCoroutineScope()
    return remember(scope) { AdminActions(scope) }
}

@Composable
internal fun AdminFrame(
    title: String, back: () -> Unit,
    actions: AdminActions = rememberAdminActions(),
    blockExit: Boolean = false,
    dirty: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val canExit = !actions.busy && !blockExit
    var discard by remember { mutableStateOf(false) }
    fun leave() {
        if (!canExit) return
        if (dirty || actions.hasEdits) discard = true else back()
    }
    BackHandler { leave() }
    Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, topBar = {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(::leave, enabled = canExit) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("뒤로")) }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        )
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (actions.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (actions.error.isNotEmpty() || actions.notice.isNotEmpty()) {
                val failed = actions.error.isNotEmpty()
                Surface(
                    color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).widthIn(max = 640.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (failed) actions.error else actions.notice,
                            Modifier.weight(1f).heightIn(max = 144.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium)
                        IconButton({ actions.notice = ""; actions.error = "" }) { Icon(Icons.Outlined.Close, tr("닫기")) }
                    }
                }
            }
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content)
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text(tr("변경 사항을 버릴까요?")) },
        text = { Text(tr("저장하지 않은 내용이 사라집니다.")) },
        confirmButton = { TextButton(back) { Text(tr("버리기"), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ discard = false }) { Text(tr("계속 편집")) } }
    )
    actions.confirmation?.let { confirm ->
        AlertDialog(
            onDismissRequest = { actions.confirmation = null },
            title = { Text(confirm.label) },
            text = { Text(confirm.message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton({ actions.confirmation = null; actions.run(confirm.action) }) {
                    Text(confirm.label, color = if (confirm.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = { TextButton({ actions.confirmation = null }) { Text(tr("취소")) } }
        )
    }
}

@Composable
internal fun AdminLoad(
    actions: AdminActions, loader: suspend () -> JSONObject,
    content: @Composable (JSONObject) -> Unit
) {
    var loaded by remember(actions.revision) { mutableStateOf<JSONObject?>(null) }
    var error by remember(actions.revision) { mutableStateOf("") }
    LaunchedEffect(actions.revision) {
        try { loaded = loader() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    val item = loaded
    when {
        item != null -> key(actions.revision) { content(item) }
        error.isNotEmpty() -> {
            AdminNote(error, danger = true)
            OutlinedButton(actions::reload) { Text(tr("다시 시도")) }
        }
        else -> LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun AdminHomeGroupHeading(title: String) {
    Text(
        title.uppercase(),
        Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 0.7.sp
    )
}

@Composable
internal fun AdminHeading(title: String) {
    Text(title, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun AdminNote(value: String, danger: Boolean = false) {
    Text(value, style = MaterialTheme.typography.bodyMedium,
        color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AdminRow(
    title: String, subtitle: String, icon: ImageVector, showIcon: Boolean = true, onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (showIcon) Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (subtitle.isNotEmpty()) AdminNote(subtitle)
            }
            if (showIcon) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
    }
}

@Composable
internal fun AdminField(
    title: String, value: String, enabled: Boolean = true,
    type: KeyboardType = KeyboardType.Text, minLines: Int = 1,
    change: (String) -> Unit
) {
    if (type == KeyboardType.Password) return DirectoryField(title, value, enabled, keyboard = type, onChange = change)
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled, label = { Text(title) },
        singleLine = minLines == 1, minLines = minLines, maxLines = if (minLines == 1) 1 else 10,
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false))
}

@Composable
internal fun AdminSwitch(title: String, checked: Boolean, enabled: Boolean, description: String = "", change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description.isNotBlank()) AdminNote(description)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun AdminChoice(title: String, value: String, choices: Map<String, String>, enabled: Boolean, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled) { expanded = true },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                AdminNote(choices[value] ?: value)
            }
            Icon(Icons.Outlined.ArrowDropDown, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { (id, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; change(id) },
                    trailingIcon = { if (id == value) Icon(Icons.Outlined.Check, null) })
            }
        }
    }
}

@Composable
internal fun AdminDelete(label: String, enabled: Boolean, delete: () -> Unit) {
    TextButton(delete, enabled = enabled) { Text(label, color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun AdminPasswordField(title: String, value: String, enabled: Boolean = true, change: (String) -> Unit) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = change, modifier = Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(title) }, singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton({ visible = !visible }, enabled = enabled) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (visible) tr("비밀번호 숨기기") else tr("비밀번호 표시"))
            }
        }
    )
}

@Composable
internal fun AdminCopyButton(text: String, label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var state by remember(text) { mutableIntStateOf(0) }
    LaunchedEffect(state) { if (state != 0) { delay(2000); state = 0 } }
    TextButton(onClick = {
        scope.launch {
            state = try {
                clipboard.setClipEntry(ClipData.newPlainText(label, text).toClipEntry())
                1
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { 2 }
        }
    }, enabled = enabled && text.isNotBlank(), modifier = modifier) {
        Text(when (state) { 1 -> tr("복사됨"); 2 -> tr("복사 실패"); else -> label })
    }
}

// Positional third-argument callers from earlier code pass enabled; keep that source
// contract without putting the Boolean before the Modifier parameter.
@Composable
internal fun AdminCopyButton(text: String, label: String, enabledFlag: Boolean) =
    AdminCopyButton(text = text, label = label, modifier = Modifier, enabled = enabledFlag)
