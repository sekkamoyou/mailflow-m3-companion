package dev.mailflow.m3

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Settings search opens this page with one of SettingsParity.kt's notification entry ids.
// Only the requested section is brought into view; no permission prompt or switch is triggered.
internal fun notificationSettingsAnchor(entry: String): String? = when (entry) {
    "notifications-realtime" -> "realtime"
    "notifications-preview" -> "preview"
    "notifications-avatars" -> "avatars"
    "notifications-recovery" -> "recovery"
    "notifications-android" -> "android"
    "notifications-accounts" -> "accounts"
    "notifications-priorities" -> "priorities"
    "notifications-sound" -> "sound"
    else -> null
}

@Composable
fun NotificationSettings(mail: Mailbox, back: () -> Unit) {
    val context = LocalContext.current
    val owner = MailNotifications.owner(mail)
    val prefs = context.alerts
    val scope = rememberCoroutineScope()
    val entry = LocalSettingsEntry.current
    var pendingEntry by rememberSaveable { mutableStateOf(entry) }
    val requesters = remember { mutableMapOf<String, BringIntoViewRequester>() }
    fun requesterFor(key: String) = requesters.getOrPut(key) { BringIntoViewRequester() }
    LaunchedEffect(pendingEntry) {
        val key = notificationSettingsAnchor(pendingEntry) ?: return@LaunchedEffect
        var tries = 0
        while (requesters[key] == null && tries < 40) {
            delay(16)
            tries++
        }
        // Let the first layout settle before scrolling to the requested section.
        delay(32)
        requesters[key]?.bringIntoView()
        pendingEntry = ""
    }
    var permitted by remember { mutableStateOf(context.notifications.areNotificationsEnabled()) }
    var preview by remember { mutableStateOf(prefs.getBoolean("preview", false)) }
    var images by remember { mutableStateOf(prefs.getBoolean("images", true)) }
    var recover by remember { mutableStateOf(prefs.getBoolean("recover", true)) }
    var enabled by remember { mutableStateOf(false) }
    var savingAccount by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var soundMenu by remember { mutableStateOf(false) }
    var soundId by remember { mutableStateOf(notificationSoundId(mail.prefs.str("notificationSound"))) }
    var customSoundName by remember { mutableStateOf(NotificationSoundStore.name(context)) }
    var soundError by remember { mutableStateOf("") }
    val priorityController = remember(mail, mail.api, scope) {
        M3NoticePriorityController(
            api = mail.api,
            scope = scope,
            serverPrefs = mail.prefs,
            onSaved = { mail.reloadPrefs() },
            onError = { mail.show(it.userMessage()) },
            onLoaded = { loaded ->
                val loadedPriorities = normalizedPushPriorities(loaded.optJSONObject("pushPriorities"))
                val currentPriorities = normalizedPushPriorities(mail.prefs.optJSONObject("pushPriorities"))
                val loadedCategory = loaded.opt("categorizationEnabled") as? Boolean
                if (loadedPriorities != currentPriorities ||
                    (loadedCategory != null && loadedCategory != mail.prefs.optBoolean("categorizationEnabled", false))
                ) mail.reloadPrefs()
            }
        )
    }
    DisposableEffect(priorityController) {
        onDispose { priorityController.close() }
    }

    fun reload() {
        permitted = context.notifications.areNotificationsEnabled()
        enabled = m3NoticeLiveEnabled(permitted, owner, prefs.getString("owner", null))
        preview = prefs.getBoolean("preview", false)
        images = prefs.getBoolean("images", true)
        recover = prefs.getBoolean("recover", true)
        customSoundName = NotificationSoundStore.name(context)
    }
    DisposableEffect(prefs, owner) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> reload() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleResumeEffect(mail) {
        reload()
        if (permitted) ensureNotificationChannels(context, showAppBadge(mail.prefs))
        onPauseOrDispose { }
    }
    val serverSound = notificationSoundId(mail.prefs.str("notificationSound"))
    LaunchedEffect(serverSound) { soundId = serverSound }
    LaunchedEffect(mail.prefs, priorityController) {
        if (mail.prefs.length() > 0) priorityController.onServerPrefs(mail.prefs)
    }

    fun enable() {
        MailNotifications.start(context, mail, enable = true)
        reload()
    }
    fun openSystemSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        runCatching { context.startActivity(intent) }.onFailure {
            error = tr("기기 설정에서 MailFlow 알림을 확인하세요.")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enable() else {
            reload()
            error = tr("새 메일을 받으려면 시스템 설정에서 알림을 허용하세요.")
        }
    }
    val soundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { NotificationSoundStore.import(context, uri) }
            outcome.onSuccess { custom ->
                customSoundName = custom.name
                soundId = "custom"
                soundError = ""
                mail.savePrefs(json("notificationSound" to "custom"))
                NotificationSoundPlayer.play(context, "custom")
            }.onFailure { failure ->
                soundError = failure.message?.take(160)?.takeIf { it.isNotBlank() }
                    ?: tr("오디오 파일을 불러오지 못했습니다.")
            }
        }
    }
    Scaffold(topBar = { DirectoryBar(tr("알림"), back) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                if (mail.updatingPrefs || savingAccount) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                }
                Surface(Modifier.padding(horizontal = 16.dp)
                    .bringIntoViewRequester(requesterFor("realtime")),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.fillMaxWidth().toggleable(value = enabled, enabled = !mail.api.demo,
                        role = Role.Switch, onValueChange = { checked ->
                            error = ""
                            if (!checked) {
                                MailNotifications.disable(context)
                                reload()
                            } else if (!permitted && Build.VERSION.SDK_INT >= 33) {
                                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else if (permitted) enable()
                            else error = tr("시스템 설정에서 알림을 허용하세요.")
                        }).padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (enabled) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff, null)
                        Text(tr("실시간 메일 알림"), Modifier.weight(1f).padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.titleMedium)
                        Switch(enabled, null, enabled = !mail.api.demo)
                    }
                }
                val connection = MailNotifications.connection
                val startError = MailNotifications.startError
                val pushState = PushTransport.state
                val pushError = PushTransport.error
                val directStatusVisible = m3PushShowsDirectConnection(pushState)
                val statusText = m3NotificationStatusText(
                    mail.api.demo, permitted, enabled, connection, pushState, pushError
                )
                val statusError = when {
                    enabled && !mail.api.demo && !directStatusVisible -> pushState == PushState.ERROR
                    else -> m3NoticeLiveError(connection, startError) && statusText == connection
                }
                Text(
                    statusText,
                    Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
                    color = if (statusError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (startError.isNotBlank() && startError != statusText &&
                    (!enabled || mail.api.demo || directStatusVisible)) {
                    Text(startError, Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (!permitted && !mail.api.demo) TextButton({ openSystemSettings() },
                    Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp)) {
                    Text(tr("시스템 설정 열기"))
                }
                if (error.isNotBlank()) Text(error, Modifier.padding(horizontal = 24.dp),
                    color = MaterialTheme.colorScheme.error)
                if (m3NoticeShowPrefsError(mail.hasPendingPrefs, mail.updatingPrefs, mail.api.demo)) {
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                tr("저장하지 못했습니다. 변경 내용은 유지됩니다. 다시 시도하세요."),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(
                                onClick = { mail.retryPrefs() },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(tr("다시 시도"))
                            }
                        }
                    }
                }
                NotificationToggle(tr("보낸 사람 및 제목 표시"), tr("끄면 메일 도착 여부만 표시됩니다. 잠금 화면 내용은 Android 알림 설정에 따라 가려질 수 있습니다."), preview, enabled,
                    Modifier.bringIntoViewRequester(requesterFor("preview"))) {
                    preview = it
                    prefs.edit { putBoolean("preview", it) }
                    if (!it) context.clearMailAlerts()
                }
                val allowed = mail.prefs.optBoolean("showMobileAvatars", true)
                NotificationToggle(tr("보낸 사람 사진 표시"),
                    if (allowed) tr("연락처 사진과 서버에 저장된 아이콘만 사용합니다.")
                    else tr("설정에서 보낸 사람 아바타를 켜세요."),
                    preview && images && allowed, enabled && preview && allowed,
                    Modifier.bringIntoViewRequester(requesterFor("avatars"))) {
                    images = it
                    prefs.edit { putBoolean("images", it) }
                    if (!it) context.clearMailAlerts()
                }
                NotificationToggle(tr("놓친 메일 알림 복구"),
                    tr("서버에 알림 대상 메일 정보가 최대 24시간 동안 100건까지 남습니다. 다시 연결할 때 아직 읽지 않은 최근 5건을 알려 줍니다."),
                    recover, !mail.api.demo,
                    Modifier.bringIntoViewRequester(requesterFor("recovery"))) { checked ->
                    recover = checked
                    prefs.edit { putBoolean("recover", checked) }
                    if (enabled) MailNotifications.start(context, mail)
                }
                if (enabled && recover && MailNotifications.recoveryStatus.isNotBlank()) {
                    Text(MailNotifications.recoveryStatus, Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (!mail.api.demo) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    PushSettingsSection(mail)
                }
                if (!mail.api.demo) ListItem(
                    modifier = Modifier.bringIntoViewRequester(requesterFor("android")),
                    content = { Text(tr("Android 알림 설정")) },
                    supportingContent = { Text(tr("알림 권한, 소리, 진동 및 잠금 화면 표시")) },
                    trailingContent = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null) },
                    onClick = { openSystemSettings() }
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Box(Modifier.fillMaxWidth().bringIntoViewRequester(requesterFor("accounts"))) {
                    NotificationHeading(tr("계정별 알림"))
                }
                Text(tr("이 설정은 모든 기기에 적용됩니다. ‘알림’ 규칙으로 지정한 메일은 예외로 수신됩니다."),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val accounts = mail.accounts.filter { it.optBoolean("enabled", true) }
                if (accounts.isEmpty()) Text(tr("연결된 계정이 없습니다."), Modifier.padding(20.dp))
                accounts.forEach { account ->
                    NotificationToggle(account.str("name"), account.str("email_address"),
                        account.optBoolean("notifications_enabled", true), !savingAccount && !mail.api.demo) { checked ->
                        savingAccount = true
                        scope.launch {
                            try {
                                mail.api.request("PUT", "/accounts/${encode(account.id)}", json("notifications_enabled" to checked))
                                mail.load()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { mail.show(e.userMessage()) }
                            finally { savingAccount = false }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Box(Modifier.fillMaxWidth().bringIntoViewRequester(requesterFor("sound"))) {
                    NotificationHeading(tr("알림음"))
                }
                Text(tr("새 메일이 화면에 표시될 때 재생할 소리입니다. 백그라운드 알림음은 Android 알림 채널 설정을 따릅니다."),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                ListItem(
                    content = { Text(tr("알림음")) },
                    supportingContent = {
                        Text(
                            when (soundId) {
                                "custom" -> customSoundName.ifBlank { tr("오디오 파일 업로드") }
                                else -> notificationSoundDescription(soundId)
                            }
                        )
                    },
                    trailingContent = {
                        Box {
                            TextButton(
                                { soundMenu = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                                enabled = !mail.updatingPrefs && !mail.api.demo
                            ) {
                                Text(
                                    if (soundId == "custom") customSoundName.ifBlank { tr("사용자 지정") }
                                    else notificationSoundLabel(soundId)
                                )
                                Icon(Icons.Outlined.ArrowDropDown, null)
                            }
                            DropdownMenu(soundMenu, { soundMenu = false }) {
                                val options = listOf("none") + builtInSoundOptions.map { it.id } + "custom"
                                options.forEach { id ->
                                    val available = id != "custom" || customSoundName.isNotBlank()
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                when (id) {
                                                    "custom" -> if (customSoundName.isNotBlank()) customSoundName else tr("사용자 지정 (파일 없음)")
                                                    else -> notificationSoundLabel(id)
                                                }
                                            )
                                        },
                                        trailingIcon = { if (soundId == id) Icon(Icons.Outlined.Check, null) },
                                        enabled = available,
                                        onClick = {
                                            soundMenu = false
                                            soundId = id
                                            soundError = ""
                                            mail.savePrefs(json("notificationSound" to id))
                                            NotificationSoundPlayer.play(context, id)
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { NotificationSoundPlayer.play(context, soundId) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = soundId != "none" && (soundId != "custom" || customSoundName.isNotBlank())
                    ) {
                        Icon(Icons.Outlined.VolumeUp, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("미리 듣기"))
                    }
                    OutlinedButton(
                        onClick = { soundPicker.launch(arrayOf("audio/*")) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = !mail.api.demo
                    ) {
                        Icon(Icons.Outlined.Upload, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (customSoundName.isBlank()) tr("오디오 파일 업로드") else tr("파일 변경"))
                    }
                }
                Text(tr("최대 2MB의 오디오 파일을 이 기기에만 저장합니다. 내장 소리는 앱에서 합성하며 음원 파일을 포함하지 않습니다."),
                    Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (soundError.isNotBlank()) Text(soundError, Modifier.padding(horizontal = 20.dp),
                    color = MaterialTheme.colorScheme.error)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                NotificationHeading(tr("읽지 않은 배지"))
                Text(tr("앱 아이콘과 지원되는 런처의 알림 배지에 안 읽은 수를 반영합니다. 채널 배지 표시는 Android 알림 설정을 따릅니다."),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                NotificationToggle(tr("앱 아이콘 배지"), tr("선택한 계정과 관계없이 전체 안 읽은 수를 표시합니다."),
                    showAppBadge(mail.prefs), !mail.updatingPrefs && !mail.api.demo) { checked ->
                    val total = if (mail.counts.has("total")) mail.counts.optInt("total", -1).takeIf { it >= 0 } else null
                    NotificationBadge.sync(context, total, checked)
                    mail.savePrefs(json("showAppBadge" to checked))
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                M3NoticePrioritySection(
                    controller = priorityController,
                    actionsEnabled = !mail.updatingPrefs,
                    onEnableCategorization = { mail.savePrefs(json("categorizationEnabled" to true)) },
                    titleRequester = requesterFor("priorities")
                )
                if (enabled) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    NotificationHeading(tr("중요도별 소리와 진동"))
                    notificationPriorities.forEach { (key, label) ->
                        ListItem(content = { Text(label) }, trailingContent = {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, tr("Android 알림 채널 설정"))
                        }, onClick = {
                            ensureNotificationChannels(context, showAppBadge(mail.prefs))
                            val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .putExtra(Settings.EXTRA_CHANNEL_ID, "$ALERT_PREFIX$key")
                            runCatching { context.startActivity(intent) }.onFailure {
                                mail.show(tr("기기 설정에서 MailFlow 알림을 확인하세요."))
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationHeading(title: String) {
    Text(title, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun NotificationToggle(title: String, detail: String, value: Boolean, enabled: Boolean, modifier: Modifier = Modifier, change: (Boolean) -> Unit) {
    ListItem(modifier = modifier.toggleable(value, enabled, role = Role.Switch, onValueChange = change),
        content = { Text(title) }, supportingContent = { Text(detail) },
        trailingContent = { Switch(value, onCheckedChange = null, enabled = enabled) })
}
