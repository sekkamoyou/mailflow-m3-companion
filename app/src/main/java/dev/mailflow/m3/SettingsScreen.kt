package dev.mailflow.m3

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    mail: Mailbox,
    back: () -> Unit,
    logout: () -> Unit,
    childPage: Page? = null,
    childContent: (@Composable () -> Unit)? = null
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        SettingsPanel(mail, back, logout, childPage, childContent, maxWidth >= SETTINGS_WIDE_BREAKPOINT_DP.dp)
    }
}

@Composable
private fun SettingsPanel(
    mail: Mailbox,
    back: () -> Unit,
    logout: () -> Unit,
    childPage: Page?,
    childContent: (@Composable () -> Unit)?,
    wide: Boolean
) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    BackHandler(onBack = back)
    val appContext = LocalContext.current.applicationContext
    val appearanceController = remember(mail, appContext) { mail.appearanceForSession(appContext) }
    val appearance = appearanceController.appearance
    val prefs = mail.prefs
    DisposableEffect(mail) { onDispose { mail.flushPrefs() } }
    val enabled = !mail.updatingPrefs
    val wallpaper = LocalWallpaper.current
    var customize by remember { mutableStateOf(false) }
    var senderMenu by remember { mutableStateOf(false) }
    var pinEditor by remember { mutableStateOf(false) }
    var removePin by remember { mutableStateOf(false) }
    val senders = remember(mail.accounts) { senders(mail.accounts) }
    val panelFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val searchFocus = remember { FocusRequester() }
    var query by rememberSaveable { mutableStateOf("") }
    val isAdmin = mail.user.optBoolean("isAdmin")
    val dynamicColor = Build.VERSION.SDK_INT >= 31
    val index = remember(wide, isAdmin, mail.user.optBoolean("hasPassword", true), mail.api.demo, AppLanguage.code, dynamicColor) {
        settingsIndex(isAdmin = isAdmin, isDemo = mail.api.demo, dynamicColorSupported = dynamicColor)
            .filter { it.availableTo(mail.user, mail.api.demo) && (wide || it.id != "shortcuts") }
    }
    val results = remember(index, query, isAdmin) { matchingSettings(index, query, isAdmin) }
    val groups = remember(wide, isAdmin, mail.api.demo, AppLanguage.code) {
        settingsTabGroups(isAdmin, mail.api.demo).map { (group, tabs) ->
            group to tabs.filter { wide || it.tab != SettingsTabId.SHORTCUTS }
        }
    }
    val sections = remember(groups) { groups.flatMap { it.second } }
    val appearanceEnabled = enabled
    val requesters = remember { mutableMapOf<String, BringIntoViewRequester>() }
    var highlight by remember { mutableStateOf<String?>(null) }
    val entryId = childPage?.let(mail::initialSettingsEntry).orEmpty()
    var chosenTab by rememberSaveable { mutableStateOf(mail.lastSettingsTab) }
    val current = childPage?.let { settingsChildTab(it, entryId) } ?: chosenTab
    val activeTab = sections.firstOrNull { it.tab == current }?.tab ?: sections.first().tab
    LaunchedEffect(activeTab) {
        chosenTab = activeTab
        mail.lastSettingsTab = activeTab
    }
    var subTab by rememberSaveable { mutableStateOf<SettingsSubTab?>(null) }
    val settingsScroll = key(activeTab, subTab) { rememberScrollState() }
    val resultsScroll = rememberScrollState()
    LaunchedEffect(query) { resultsScroll.scrollTo(0) }
    LaunchedEffect(appearanceController) { appearanceController.resume() }
    LaunchedEffect(mail.prefs, appearanceController) {
        if (mail.prefs.length() > 0) appearanceController.onServerPrefs(mail.prefs)
    }
    // Only the active editor knows whether leaving requires confirmation.
    // A nested Back or an unsaved-change prompt keeps the current child mounted.
    // Never enqueue navigation behind a prompt the user can cancel.
    var afterBack by remember(childPage, entryId) { mutableStateOf<(() -> Unit)?>(null) }
    fun navigate(action: () -> Unit) {
        if (afterBack != null) return
        query = ""
        focusManager.clearFocus()
        panelFocus.requestFocus()
        if (childPage == null) action() else afterBack = action
    }
    fun dismiss() = navigate(back)
    fun closeSearch() {
        query = ""
        focusManager.clearFocus()
        panelFocus.requestFocus()
    }
    fun jump(entry: SettingsEntry) {
        navigate {
            if (entry.availableTo(mail.user, mail.api.demo)) {
                chosenTab = entry.tab
                highlight = (entry.destination as? SettingsDestination.Anchor)?.key
                subTab = highlight?.let(::settingsSubTabForAnchor)
                if (entry.destination is SettingsDestination.Page) mail.openSettingsResult(entry)
            }
        }
    }
    fun openTab(tab: SettingsTabId) {
        val id = settingsTabEntry(tab)
        val direct = index.firstOrNull { it.id == id }
        if (direct != null) jump(direct) else navigate {
            chosenTab = tab
            subTab = null
            highlight = null
        }
    }
    LaunchedEffect(highlight, activeTab, subTab) {
        val target = highlight ?: return@LaunchedEffect
        withFrameNanos { }
        val requester = requesters[target] ?: if (target == "auto-lock") requesters["lock-pin"] else null
        requester?.bringIntoView()
        delay(2000)
        highlight = null
    }
    if (pinEditor || removePin) PinEditor(mail, removePin) { pinEditor = false; removePin = false }

    val body: @Composable () -> Unit = {
        if (!enabled) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (query.isNotBlank()) {
            if (results.isEmpty()) {
                Text(
                    tr("‘{1}’과(와) 일치하는 설정이 없습니다.", query.trim()),
                    Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    results.forEach { entry ->
                        Surface(
                            onClick = { jump(entry) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text(entry.label, style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text(settingsEntryBreadcrumb(entry), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        } else {
            val section = sections.firstOrNull { it.tab == activeTab } ?: sections.first()
            key(section.tab) {
                Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
                    if (section.tab != SettingsTabId.ABOUT) {
                        SettingsTabHeading(section)
                    }
                    val options = remember(section.tab) { SettingsSubTab.entries.filter { it.parent == section.tab } }
                    val selectedOption = subTab?.takeIf { it in options } ?: options.firstOrNull()
                    if (selectedOption != null) {
                        SettingsSubTabs(options, selectedOption) {
                            subTab = it
                            highlight = null
                        }
                    }
                    when (section.tab) {
                        SettingsTabId.ACCOUNTS -> {
                            PreferenceGroup {
                                ListItem(
                                    modifier = Modifier.clickable(enabled = !mail.api.demo) { mail.settingsPage(Page.PROFILE) },
                                    supportingContent = {
                                        Text((mail.api as? HttpMailApi)?.origin
                                            ?: tr("체험 모드 · 메일이 실제로 발송되지 않습니다."))
                                    },
                                    leadingContent = { Icon(Icons.Outlined.AccountCircle, null, Modifier.size(36.dp)) }
                                ) { Text(mail.user.str("username")) }
                                GoTo(mail, Page.ACCOUNTS, tr("이메일 계정"), Icons.Outlined.ManageAccounts)
                                if (!mail.api.demo) {
                                    GoTo(mail, Page.PROFILE, tr("프로필과 보안"), Icons.Outlined.Shield)
                                    GoTo(mail, Page.OAUTH, tr("Google 및 Microsoft 계정 연결"), Icons.Outlined.AddLink)
                                }
                            }
                        }
                        SettingsTabId.RULES -> PreferenceGroup {
                            GoTo(mail, Page.RULES, tr("메일 규칙과 서버 필터"), Icons.Outlined.FilterAlt)
                        }
                        SettingsTabId.CATEGORIES -> PreferenceGroup {
                            GoTo(mail, Page.CATEGORIES, tr("메일 분류 기준"), Icons.Outlined.Category)
                            Anchored("categorization", requesters, highlight == "categorization") {
                                SettingSwitch(tr("받은편지함 자동 분류"), prefs.optBoolean("categorizationEnabled", false), enabled) {
                                    mail.savePrefs(json("categorizationEnabled" to it))
                                }
                            }
                            Anchored("settings-tags", requesters, highlight == "settings-tags") {
                                SettingsTags(mail)
                            }
                            Anchored("gtd-settings", requesters, highlight == "gtd-settings") {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                    GtdSettingsBlock(mail)
                                }
                            }
                        }
                        SettingsTabId.ANTISPAM -> PreferenceGroup {
                            GoTo(mail, Page.SPAM, tr("스팸 및 차단 목록"), Icons.Outlined.Report)
                        }
                        SettingsTabId.CLEANUP -> PreferenceGroup {
                            GoTo(mail, Page.FOLDERS, tr("폴더 관리 및 정리"), Icons.Outlined.Folder)
                        }
                        SettingsTabId.APPEARANCE -> {
                            if (selectedOption == SettingsSubTab.THEME) PreferenceGroup {
                                Anchored("appearance-sync", requesters, highlight == "appearance-sync") {
                                    Column {
                                        SettingSwitch(tr("모바일 화면 설정 분리"), appearance.separate, appearanceEnabled,
                                            if (appearance.separate) tr("모바일에서만 이 테마와 색상을 사용합니다.")
                                            else tr("웹과 같은 테마와 색상을 사용합니다.")) {
                                            appearanceController.setSeparate(it)
                                        }
                                        AppearanceSaveStatus(appearanceController)
                                    }
                                }
                                Anchored("dark-bodies", requesters, highlight == "dark-bodies") {
                                    SettingSwitch(tr("어두운 테마에서 메일 본문도 어둡게 표시"),
                                        prefs.optBoolean("darkEmailBodies", true), enabled) {
                                        mail.savePrefs(json("darkEmailBodies" to it))
                                    }
                                }
                                Anchored("theme", requesters, highlight == "theme") {
                                    Column(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf("system" to tr("시스템"), "light" to tr("라이트"), "dark" to tr("다크")).forEach { (key, label) ->
                                            val selected = appearance.theme == key
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                                                else MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.outlineVariant),
                                                modifier = Modifier.fillMaxWidth().clickable(enabled = appearanceEnabled) {
                                                    appearanceController.setTheme(key)
                                                }
                                            ) {
                                                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically) {
                                                    RadioButton(selected, null, enabled = appearanceEnabled)
                                                    Text(label, Modifier.padding(start = 8.dp),
                                                        style = MaterialTheme.typography.bodyLarge)
                                                }
                                            }
                                        }
                                    }
                                }
                                if (Build.VERSION.SDK_INT >= 31) {
                                    Anchored("wallpaper", requesters, highlight == "wallpaper") {
                                        SettingSwitch(
                                            tr("배경화면 색상 사용 (선택)"),
                                            wallpaper.enabled,
                                            enabled,
                                            tr("기본은 저장된 색상 팔레트를 사용합니다. 켜면 Android 12 이상에서 기기 배경화면 색상이 팔레트보다 우선합니다."),
                                            wallpaper.update
                                        )
                                    }
                                }
                                if (isAdmin && !mail.api.demo) AdminNote(
                                    tr("이 설정은 사용자 CSS를 지원하는 웹 클라이언트에만 적용됩니다. MailFlow M3는 적용하지 않습니다."))
                                Anchored("palette", requesters, highlight == "palette") {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                                        FlowRow(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            accents.forEach { (key, accent) ->
                                                val selected = !wallpaper.enabled && appearance.palette == key
                                                PaletteCard(
                                                    label = accent.label,
                                                    color = Color(accent.light),
                                                    selected = selected,
                                                    enabled = appearanceEnabled,
                                                    description = accent.label + if (selected) tr(" 선택됨") else ""
                                                ) {
                                                    wallpaper.update(false)
                                                    appearanceController.setPalette(key)
                                                }
                                            }
                                            val customSelected = !wallpaper.enabled && appearance.palette.startsWith("#")
                                            PaletteCard(
                                                label = tr("사용자 지정"),
                                                color = appearanceColorValue(appearance.customColor),
                                                selected = customSelected,
                                                enabled = appearanceEnabled,
                                                description = tr("사용자 지정") + if (customSelected) tr(" 선택됨") else ""
                                            ) {
                                                wallpaper.update(false)
                                                appearanceController.setPalette(appearance.customColor)
                                            }
                                        }
                                    }
                                }
                                Anchored("custom-color", requesters, highlight == "custom-color") {
                                    TextButton({ customize = true },
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                        enabled = appearanceEnabled) {
                                        Text(tr("맞춤 색상과 앱 이름"))
                                    }
                                }
                                if (customize) AppearanceColorDialog(appearance, { customize = false }) { color, name ->
                                    if (color != null) wallpaper.update(false)
                                    appearanceController.applyCustom(color, name)
                                    customize = false
                                }
                            }
                            if (selectedOption == SettingsSubTab.LAYOUT) PreferenceGroup {
                                Anchored("conversation", requesters, highlight == "conversation") {
                                    PreferenceMenu(tr("대화형 보기"), mail.conversationMode,
                                        mapOf("off" to tr("개별 메일"), "list" to tr("목록에서 펼치기"),
                                            "pane" to tr("본문에서 펼치기")), enabled) {
                                        mail.savePrefs(json("conversationMode" to it, "threadedView" to (it != "off")))
                                    }
                                }
                                Anchored("message-previews", requesters, highlight == "message-previews") {
                                    SettingSwitch(tr("메일 미리보기"), prefs.optBoolean("showMessagePreviews", true), enabled) {
                                        mail.savePrefs(json("showMessagePreviews" to it))
                                    }
                                }
                                Anchored("sender-avatars", requesters, highlight == "sender-avatars") {
                                    SettingSwitch(tr("보낸 사람 아바타"), prefs.optBoolean("showMobileAvatars", true), enabled) {
                                        mail.savePrefs(json("showMobileAvatars" to it))
                                    }
                                }
                                if (!mail.api.demo) {
                                    Anchored("gravatar", requesters, highlight == "gravatar") {
                                        SettingSwitch(tr("Gravatar 아바타"), prefs.optBoolean("gravatarAvatars"), enabled,
                                            tr("서버에서 발신자 주소의 해시를 Gravatar에 보냅니다.")) {
                                            mail.savePrefs(json("gravatarAvatars" to it))
                                        }
                                    }
                                    Anchored("sender-favicons", requesters, highlight == "sender-favicons") {
                                        SettingSwitch(tr("발신자 도메인 아이콘"), prefs.optBoolean("senderFavicons"), enabled,
                                            tr("서버를 통해 발신자의 도메인 아이콘을 조회합니다.")) {
                                            mail.savePrefs(json("senderFavicons" to it))
                                        }
                                    }
                                }
                                Anchored("row-list", requesters, highlight == "row-list") {
                                    RowListSettings(mail)
                                }
                                Anchored("scroll-mode", requesters, highlight == "scroll-mode") {
                                    SettingSwitch(tr("자동으로 다음 메일 불러오기"), prefs.str("scrollMode") != "paginated", enabled) {
                                        mail.savePrefs(json("scrollMode" to if (it) "infinite" else "paginated"))
                                    }
                                }
                                Anchored("layout", requesters, highlight == "layout") {
                                    Column {
                                        PreferenceMenu(tr("편지함 배치"), mailLayout(prefs.str("layout")), layouts, enabled) {
                                            mail.savePrefs(json("layout" to it))
                                        }
                                        Text(tr("화면이 넓으면 목록과 본문을 함께 표시합니다. 두 영역 사이의 손잡이를 끌어 크기를 조절하세요."),
                                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Anchored("page-size", requesters, highlight == "page-size") {
                                    PreferenceMenu(tr("한 번에 불러올 메일"), prefs.str("pageSize").ifBlank { "50" },
                                        pageSizeOptions(), enabled) { mail.savePrefs(json("pageSize" to it)) }
                                }
                            }
                            if (selectedOption == SettingsSubTab.FONTS) PreferenceGroup {
                                Anchored("language", requesters, highlight == "language") {
                                    LanguagePicker(mail, enabled)
                                }
                                Anchored("font-size", requesters, highlight == "font-size") {
                                    ScalePreference(prefs, enabled) { mail.savePrefs(json("fontSize" to it.toString())) }
                                }
                                Anchored("time-format", requesters, highlight == "time-format") {
                                    PreferenceMenu(tr("시간 형식"), prefs.str("timeFormat").ifBlank { "auto" },
                                        mapOf("auto" to tr("자동"), "12" to tr("12시간"), "24" to tr("24시간")), enabled) {
                                        mail.savePrefs(json("timeFormat" to it))
                                    }
                                }
                            }
                        }
                        SettingsTabId.BEHAVIOR -> {
                            SettingsSubHeading(tr("메일 읽기 및 동작"))
                            PreferenceGroup {
                                Anchored("mark-read", requesters, highlight == "mark-read") {
                                    Column {
                                        Text(tr("읽음으로 표시"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf("immediate" to tr("즉시"),
                                                "delay" to tr("{1}초 후", prefs.optInt("markReadDelay", 1)),
                                                "manual" to tr("수동")).forEach { (key, label) ->
                                                FilterChip(prefs.str("markReadBehavior").ifBlank { "immediate" } == key,
                                                    { mail.savePrefs(json("markReadBehavior" to key)) },
                                                    { Text(label) }, enabled = enabled)
                                            }
                                        }
                                        if (prefs.str("markReadBehavior") == "delay") {
                                            PreferenceMenu(tr("읽음 처리 대기"), prefs.str("markReadDelay").ifBlank { "1" },
                                                (1..10).associate { it.toString() to tr("{1}초", it) }, enabled) {
                                                mail.savePrefs(json("markReadDelay" to it))
                                            }
                                        }
                                    }
                                }
                                Anchored("after-remove", requesters, highlight == "after-remove") {
                                    PreferenceMenu(tr("이동 또는 삭제 후"), prefs.str("afterRemove").ifBlank { "list" },
                                        mapOf("list" to tr("목록 보기"), "next" to tr("다음 메일"),
                                            "previous" to tr("이전 메일")), enabled) {
                                        mail.savePrefs(json("afterRemove" to it))
                                    }
                                }
                                val swipes = prefs.optJSONObject("swipeActions")
                                    ?: json("left" to "archive", "right" to "markRead")
                                for ((direction, label) in listOf("left" to tr("왼쪽으로 밀기"),
                                    "right" to tr("오른쪽으로 밀기"))) {
                                    Anchored("swipe-$direction", requesters, highlight == "swipe-$direction") {
                                        PreferenceMenu(label, swipes.str(direction), swipeLabels, enabled) {
                                            mail.savePrefs(json("swipeActions" to swipes.with(direction, it)))
                                        }
                                    }
                                }
                            }
                            SettingsSubHeading(tr("메일 작성"))
                            PreferenceGroup {
                                Anchored("reply-default", requesters, highlight == "reply-default") {
                                    PreferenceMenu(tr("기본 답장 방식"), prefs.str("replyDefault").ifBlank { "reply" },
                                        mapOf("reply" to tr("답장"), "replyAll" to tr("전체 답장")), enabled) {
                                        mail.savePrefs(json("replyDefault" to it))
                                    }
                                }
                                Anchored("plaintext", requesters, highlight == "plaintext") {
                                    SettingSwitch(tr("일반 텍스트로 보내기"), prefs.optBoolean("plaintextEmail"), enabled) {
                                        mail.savePrefs(json("plaintextEmail" to it))
                                    }
                                }
                                if (!mail.api.demo) {
                                    Anchored("undo-send", requesters, highlight == "undo-send") {
                                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            listOf(0, 5, 10, 20, 30).forEach { seconds ->
                                                FilterChip(prefs.optInt("undoSendSeconds", 10) == seconds,
                                                    { mail.savePrefs(json("undoSendSeconds" to seconds)) },
                                                    { Text(if (seconds == 0) tr("즉시 전송") else tr("{1}초", seconds)) },
                                                    enabled = enabled)
                                            }
                                        }
                                    }
                                }
                                if (senders.isNotEmpty()) Box {
                                    Anchored("default-sender", requesters, highlight == "default-sender") {
                                        ListItem(
                                            supportingContent = {
                                                Text(senders.find { it.selector == prefs.str("defaultSender") }?.address
                                                    ?: tr("자동 선택"))
                                            },
                                            modifier = Modifier.clickable(enabled = enabled) { senderMenu = true },
                                            leadingContent = { Icon(Icons.Outlined.AlternateEmail, null) }
                                        ) { Text(tr("기본 발신 주소")) }
                                    }
                                    DropdownMenu(senderMenu, { senderMenu = false }) {
                                        (listOf("" to tr("자동 선택")) + senders.map { it.selector to it.address })
                                            .forEach { (key, address) ->
                                                DropdownMenuItem(text = { Text(address) }, onClick = {
                                                    mail.savePrefs(json("defaultSender" to key))
                                                    senderMenu = false
                                                })
                                            }
                                    }
                                }
                                if (!mail.api.demo) {
                                    Anchored("autosave", requesters, highlight == "autosave") {
                                        SettingSwitch(tr("임시 메일 자동 저장"), prefs.optBoolean("autosaveDrafts", true), enabled) {
                                            mail.savePrefs(json("autosaveDrafts" to it))
                                        }
                                    }
                                    Anchored("auto-open-reply", requesters, highlight == "auto-open-reply") {
                                        SettingSwitch(tr("작성하던 답장 자동 열기"), prefs.optBoolean("autoOpenReplyDrafts"), enabled) {
                                            mail.savePrefs(json("autoOpenReplyDrafts" to it))
                                        }
                                    }
                                }
                            }
                            if (!mail.api.demo) {
                                SettingsSubHeading(tr("동기화"))
                                PreferenceGroup {
                                    Anchored("sync-interval", requesters, highlight == "sync-interval") {
                                        PreferenceMenu(tr("메일 확인 주기"), prefs.str("syncInterval").ifBlank { "60" },
                                            syncIntervalOptions(), enabled) {
                                            mail.savePrefs(json("syncInterval" to it))
                                        }
                                    }
                                    Anchored("folder-sync-interval", requesters, highlight == "folder-sync-interval") {
                                        PreferenceMenu(tr("폴더 목록 동기화"), folderSyncIntervalValue(prefs),
                                            folderSyncIntervalOptions(), enabled) {
                                            mail.savePrefs(json("folderSyncInterval" to it))
                                        }
                                    }
                                }
                            }
                        }
                        SettingsTabId.NOTIFICATIONS -> PreferenceGroup {
                            if (!mail.api.demo) {
                                GoTo(mail, Page.NOTIFICATIONS, tr("알림"), Icons.Outlined.Notifications)
                            }
                            GoTo(mail, Page.WEBHOOKS, tr("알림 웹훅"), Icons.Outlined.Webhook)
                        }
                        SettingsTabId.SECURITY -> {
                            if (selectedOption == SettingsSubTab.SECURITY) PreferenceGroup {
                                if (!mail.api.demo) {
                                    GoTo(mail, Page.PROFILE, tr("프로필과 보안"), Icons.Outlined.Shield)
                                    Anchored("session-days", requesters, highlight == "session-days") {
                                        SessionLengthChoice(mail, tr("미사용 시 로그인 유지"))
                                    }
                                }
                                Anchored("lock-pin", requesters, highlight == "lock-pin") {
                                    ListItem(
                                        supportingContent = { Text(tr("같은 MailFlow 계정으로 로그인한 모든 기기에 적용됩니다.")) },
                                        leadingContent = { Icon(Icons.Outlined.Lock, null) },
                                        modifier = Modifier.clickable { pinEditor = true }
                                    ) {
                                        Text(if (mail.hasPin) tr("화면 잠금 PIN 변경") else tr("화면 잠금 PIN 설정"))
                                    }
                                }
                                if (mail.hasPin) {
                                    TextButton({ removePin = true }, Modifier.padding(horizontal = 8.dp)) {
                                        Text(tr("화면 잠금 PIN 삭제"))
                                    }
                                    Anchored("auto-lock", requesters, highlight == "auto-lock") {
                                        Column {
                                            Text(tr("자동 잠금"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf(0, 1, 5, 15, 30).forEach { minutes ->
                                                    FilterChip(prefs.optInt("autoLockMinutes") == minutes,
                                                        { mail.savePrefs(json("autoLockMinutes" to minutes.toString())) },
                                                        { Text(if (minutes == 0) tr("사용 안 함") else tr("{1}분", minutes)) },
                                                        enabled = enabled)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (selectedOption == SettingsSubTab.PRIVACY) PreferenceGroup {
                                Anchored("message-privacy", requesters, highlight == "message-privacy") {
                                    MessageContentPrivacy(mail)
                                }
                            }
                        }
                        SettingsTabId.AI_ACTIONS -> PreferenceGroup {
                            index.firstOrNull { it.id == "ai-actions" }?.let { actions ->
                                ListItem(modifier = Modifier.clickable { jump(actions) }) { Text(actions.label) }
                            }
                            GoTo(mail, Page.AI, tr("AI 도우미"), Icons.Outlined.AutoAwesome)
                        }
                        SettingsTabId.INTEGRATIONS -> PreferenceGroup {
                            if (!mail.api.demo) {
                                index.firstOrNull { it.id == "plugins-todoist" }?.let { todoist ->
                                    ListItem(modifier = Modifier.clickable { jump(todoist) }) { Text(todoist.label) }
                                }
                                Anchored("open-browser", requesters, highlight == "open-browser") {
                                    WebAccessButton(mail.api, tr("브라우저에서 MailFlow 열기"))
                                }
                                Anchored("device-mail-link", requesters, highlight == "device-mail-link") {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                        DeviceLinkOpenSection(mail) { }
                                    }
                                }
                            }
                        }
                        SettingsTabId.PLUGINS -> PreferenceGroup {
                            GoTo(mail, Page.PLUGINS, tr("플러그인 및 연동"), Icons.Outlined.Extension)
                            GoTo(mail, Page.TEMPLATES, tr("메일 템플릿"), Icons.Outlined.Description)
                        }
                        SettingsTabId.ADMIN -> PreferenceGroup {
                            for (id in listOf("admin-users", "admin-invites", "admin-events", "admin-policy", "admin-smtp")) {
                                val item = index.firstOrNull { it.id == id } ?: continue
                                val route = settingsAdminRoute(id) ?: continue
                                AdminRow(item.label, route.summary, route.icon) { jump(item) }
                            }
                            GoTo(mail, Page.ADMIN, tr("관리자 설정"), Icons.Outlined.AdminPanelSettings)
                        }
                        SettingsTabId.SHORTCUTS -> ShortcutSettingsContent(mail)
                        SettingsTabId.PROVIDERS, SettingsTabId.WEBHOOKS, SettingsTabId.MAIL_SIGN_IN,
                        SettingsTabId.SSO, SettingsTabId.BACKUP -> {
                            val item = index.firstOrNull { it.id == settingsTabEntry(section.tab) }
                            val route = item?.let { settingsAdminRoute(it.id) }
                            if (item != null && route != null) {
                                AdminRow(item.label, route.summary, route.icon) { jump(item) }
                            }
                        }
                        SettingsTabId.ABOUT -> {
                            PreferenceGroup {
                                Anchored("app-info", requesters, highlight == "app-info") {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                                        AppVersionInfo(mail)
                                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                        AppInfoLinks((mail.api as? HttpMailApi)?.origin.orEmpty())
                                    }
                                }
                                if (!mail.api.demo) {
                                    GoTo(mail, Page.DIAGNOSTICS, tr("진단 보고서"), Icons.Outlined.Troubleshoot)
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            PreferenceGroup {
                                ListItem(
                                    leadingContent = { Icon(Icons.AutoMirrored.Outlined.Logout, null) },
                                    modifier = Modifier.clickable(onClick = logout)
                                ) { Text(if (mail.api.demo) tr("체험 모드 종료") else tr("로그아웃")) }
                            }
                            Text("MailFlow M3 · Android ${BuildConfig.VERSION_NAME}",
                                Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        // A sibling backdrop catches taps outside the panel, never taps inside it.
        if (wide) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.6f))
                .clickable(interactionSource = null, indication = null, onClick = ::dismiss)
                .clearAndSetSemantics { })
        }
        val backdrop = if (wide) Modifier.systemBarsPadding().imePadding().padding(24.dp)
            else Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)
        BoxWithConstraints(
            Modifier.fillMaxSize().then(backdrop),
            contentAlignment = Alignment.Center
        ) {
            val bounds = if (wide) Modifier.widthIn(max = SETTINGS_PANEL_MAX_WIDTH_DP.dp)
                .fillMaxWidth().height(minOf(maxHeight * 0.82f, SETTINGS_PANEL_MAX_HEIGHT_DP.dp))
                else Modifier.fillMaxSize()
            Surface(
                modifier = bounds
                    .semantics { dialog(); paneTitle = tr("설정") }
                    .onPreviewKeyEvent { event ->
                        if (event.key != Key.Escape) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) {
                            if (query.isNotEmpty()) closeSearch() else dismiss()
                        }
                        true
                    }
                    .focusRequester(panelFocus).focusable(),
                shape = RoundedCornerShape(if (wide) 28.dp else 0.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = if (wide) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
                shadowElevation = if (wide) 6.dp else 0.dp
            ) {
                LaunchedEffect(Unit) { panelFocus.requestFocus() }
                // Keep the editor at one stable composition site across fold/resize.
                val insets = if (wide) Modifier else Modifier.systemBarsPadding()
                Column(Modifier.fillMaxSize().then(insets).imePadding()) {
                    if (!wide) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("설정"), Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                            IconButton(::dismiss) {
                                Icon(Icons.Outlined.Close, if (childPage == null) tr("뒤로") else tr("닫기"))
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            SettingsSearchField(query, { query = it }, searchFocus, compact = false)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            Modifier.fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            sections.forEach { section ->
                                val selected = activeTab == section.tab && query.isBlank()
                                MobileTabChip(section, selected) { openTab(section.tab) }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        if (wide) {
                            Column(
                                Modifier.width(SETTINGS_SIDEBAR_WIDTH_DP.dp).fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.surface)
                                    .padding(horizontal = 10.dp, vertical = 20.dp)
                            ) {
                                Box(Modifier.padding(horizontal = 2.dp).padding(bottom = 10.dp)) {
                                    SettingsSearchField(query, { query = it }, searchFocus, compact = true)
                                }
                                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                    groups.forEachIndexed { gi, (group, tabs) ->
                                        if (group.shownAsHeading) {
                                            if (gi > 0) HorizontalDivider(
                                                Modifier.padding(top = 4.dp, bottom = 4.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant
                                            )
                                            Text(
                                                group.label.uppercase(),
                                                Modifier.padding(
                                                    start = 10.dp, end = 10.dp,
                                                    top = if (gi == 0) 2.dp else 10.dp, bottom = 3.dp
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                letterSpacing = 0.7.sp
                                            )
                                        }
                                        tabs.forEach { section ->
                                            val selected = activeTab == section.tab && query.isBlank()
                                            SidebarTabRow(section, selected) { openTab(section.tab) }
                                        }
                                    }
                                }
                                HorizontalDivider(Modifier.padding(vertical = 6.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = ::dismiss)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.Close, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(9.dp))
                                    Text(tr("닫기"), style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            // Searching covers the editor instead of disposing it. Its BackHandler
                            // and unsaved draft are still present when choosing a result.
                            if (childPage != null && childContent != null) {
                                key(childPage, entryId) {
                                    val cover = if (query.isBlank()) Modifier else Modifier.clearAndSetSemantics { }
                                    Box(Modifier.fillMaxSize().then(cover)) { childContent() }
                                }
                            }
                            BackHandler(query.isNotEmpty(), onBack = ::closeSearch)
                            if (childPage == null || childContent == null || query.isNotBlank()) {
                                val padding = if (wide) PaddingValues(SETTINGS_CONTENT_PADDING_DP.dp)
                                    else PaddingValues(horizontal = SETTINGS_MOBILE_PADDING_DP.dp, vertical = 20.dp)
                                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Column(
                                        Modifier.fillMaxSize()
                                            .verticalScroll(if (query.isNotBlank()) resultsScroll else settingsScroll)
                                            .padding(padding)
                                    ) { body() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(afterBack, childPage, entryId) {
        val action = afterBack ?: return@LaunchedEffect
        // Wait until the search BackHandler is disabled. Only a completed child
        // Back (no dirty prompt, no nested editor) permits switching panels.
        withFrameNanos { }
        afterBack = null
        if (childPage != null && mail.page == childPage && mail.initialSettingsEntry(childPage) == entryId) {
            dispatcher?.onBackPressed()
            if (mail.page == Page.SETTINGS) action()
        }
    }
}

@Composable
private fun Modifier.settingsTabSelection(isSelected: Boolean): Modifier {
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(isSelected) {
        if (isSelected) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
    }
    return bringIntoViewRequester(reveal).semantics { selected = isSelected }
}

@Composable
private fun SettingsSearchField(
    query: String, onChange: (String) -> Unit, focus: FocusRequester, compact: Boolean
) {
    val textStyle = (if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
        .copy(color = MaterialTheme.colorScheme.onSurface)
    val minHeight = if (compact) 36.dp else 40.dp
    BasicTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().heightIn(min = minHeight)
            .focusRequester(focus)
            .semantics { contentDescription = tr("설정 검색") },
        singleLine = true,
        textStyle = textStyle,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { inner ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = minHeight)
                        .padding(start = 9.dp, end = if (query.isNotEmpty()) 2.dp else 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(tr("설정 검색…"), style = textStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        inner()
                    }
                    if (query.isNotEmpty()) {
                        IconButton({ onChange("") }, Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Close, tr("지우기"), Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    )
}

@Composable
private fun SettingsTabHeading(section: SettingsTabSection) {
    Row(Modifier.padding(start = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(section.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface)
        if (section.beta) {
            Spacer(Modifier.width(6.dp))
            Text("BETA", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.background(MaterialTheme.colorScheme.secondaryContainer,
                    RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
        }
    }
}

@Composable
private fun SettingsSubTabs(options: List<SettingsSubTab>, active: SettingsSubTab, choose: (SettingsSubTab) -> Unit) {
    val focus = remember(options) { options.map { FocusRequester() } }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()) {
        options.forEachIndexed { i, item ->
            val label = when (item) {
                SettingsSubTab.THEME -> tr("테마")
                SettingsSubTab.LAYOUT -> tr("레이아웃")
                SettingsSubTab.FONTS -> tr("언어 및 글꼴")
                SettingsSubTab.SECURITY -> tr("보안")
                SettingsSubTab.PRIVACY -> tr("개인정보 보호")
            }
            val selected = active == item
            val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier.settingsTabSelection(selected).focusRequester(focus[i])
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val next = when (event.key) {
                            Key.DirectionLeft -> (i + options.lastIndex) % options.size
                            Key.DirectionRight -> (i + 1) % options.size
                            Key.MoveHome -> 0
                            Key.MoveEnd -> options.lastIndex
                            else -> return@onPreviewKeyEvent false
                        }
                        choose(options[next])
                        focus[next].requestFocus()
                        true
                    }
                    .selectable(selected, role = Role.Tab, onClick = { choose(item) })
                    .width(IntrinsicSize.Max)
            ) {
                Box(Modifier.heightIn(min = 46.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = color, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
                HorizontalDivider(thickness = 2.dp,
                    color = if (selected) color else MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun SettingsSubHeading(label: String) {
    Text(
        label,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun MobileTabChip(section: SettingsTabSection, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.settingsTabSelection(selected),
        shape = RoundedCornerShape(28.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(settingsTabIcon(section.tab), null, Modifier.size(18.dp),
                tint = if (selected) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
            Text(section.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                maxLines = 1)
            if (section.beta) {
                Text("BETA", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.background(
                        if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.2f)
                        else MaterialTheme.colorScheme.secondaryContainer,
                        RoundedCornerShape(4.dp)
                    ).padding(horizontal = 4.dp, vertical = 1.dp))
            }
        }
    }
}

@Composable
private fun SidebarTabRow(section: SettingsTabSection, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.settingsTabSelection(selected).fillMaxWidth().heightIn(min = 56.dp),
        shape = RoundedCornerShape(28.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Icon(settingsTabIcon(section.tab), null, Modifier.size(20.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal, maxLines = 2)
            if (section.beta) {
                Text("BETA", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), RoundedCornerShape(4.dp)
                    ).padding(horizontal = 4.dp, vertical = 1.dp))
            }
        }
    }
}

@Composable
private fun PaletteCard(
    label: String, color: Color, selected: Boolean, enabled: Boolean, description: String, onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description }
    ) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RadioButton(selected, null, enabled = enabled)
            Box(Modifier.size(20.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun settingsTabIcon(tab: SettingsTabId): ImageVector = when (tab) {
    SettingsTabId.ACCOUNTS -> Icons.Outlined.Email
    SettingsTabId.RULES -> Icons.Outlined.FilterAlt
    SettingsTabId.CATEGORIES -> Icons.Outlined.Category
    SettingsTabId.ANTISPAM -> Icons.Outlined.Report
    SettingsTabId.CLEANUP -> Icons.Outlined.AutoDelete
    SettingsTabId.APPEARANCE -> Icons.Outlined.Settings
    SettingsTabId.BEHAVIOR -> Icons.Outlined.Tune
    SettingsTabId.NOTIFICATIONS -> Icons.Outlined.Notifications
    SettingsTabId.SECURITY -> Icons.Outlined.Shield
    SettingsTabId.AI_ACTIONS -> Icons.Outlined.AutoAwesome
    SettingsTabId.INTEGRATIONS -> Icons.Outlined.Link
    SettingsTabId.PLUGINS -> Icons.Outlined.Extension
    SettingsTabId.PROVIDERS -> Icons.Outlined.AutoAwesome
    SettingsTabId.SSO -> Icons.Outlined.Key
    SettingsTabId.MAIL_SIGN_IN -> Icons.Outlined.AccountCircle
    SettingsTabId.WEBHOOKS -> Icons.Outlined.Notifications
    SettingsTabId.BACKUP -> Icons.Outlined.Backup
    SettingsTabId.SHORTCUTS -> Icons.Outlined.Keyboard
    SettingsTabId.ADMIN -> Icons.Outlined.AdminPanelSettings
    SettingsTabId.ABOUT -> Icons.Outlined.Info
}

@Composable
private fun Anchored(
    id: String,
    requesters: MutableMap<String, BringIntoViewRequester>,
    highlighted: Boolean,
    content: @Composable () -> Unit
) {
    val requester = remember(id) { BringIntoViewRequester() }
    DisposableEffect(id, requester) {
        requesters[id] = requester
        onDispose { if (requesters[id] === requester) requesters.remove(id) }
    }
    Box(
        Modifier.fillMaxWidth().bringIntoViewRequester(requester).background(
            if (highlighted) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            RoundedCornerShape(12.dp)
        )
    ) { content() }
}

@Composable
private fun AppearanceSaveStatus(controller: M3AppearanceController) {
    when (controller.status) {
        M3AppearanceSaveStatus.SAVING, M3AppearanceSaveStatus.PENDING -> Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(tr("외관 설정 동기화 중…"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        M3AppearanceSaveStatus.SAVED -> Text(tr("계정에 외관 설정 저장됨"),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        M3AppearanceSaveStatus.ERROR -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(tr("외관 설정을 동기화하지 못했습니다. 변경 내용은 이 기기에 보관됩니다. 연결 후 다시 시도하세요."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (controller.error.isNotBlank()) Text(controller.error, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            TextButton({ controller.retry() }) { Text(tr("동기화 재시도")) }
        }
    }
}

@Composable
private fun ScalePreference(prefs: JSONObject, enabled: Boolean, save: (Int) -> Unit) {
    val current = uiScalePercentFromPrefs(prefs)
    var value by remember(current) { mutableFloatStateOf(current.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("화면 배율"), style = MaterialTheme.typography.bodyLarge)
                Text(tr("화면 전체를 80~130% 사이에서 5% 간격으로 조절합니다. 100%가 기본값입니다."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("${value.roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("80%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = value,
                onValueChange = { value = (it / 5f).roundToInt() * 5f },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).heightIn(min = 48.dp)
                    .semantics { contentDescription = tr("화면 배율") },
                enabled = enabled,
                valueRange = 80f..130f,
                steps = (uiScaleValues.size - 2),
                onValueChangeFinished = {
                    val next = value.roundToInt()
                    if (next != current) save(next)
                }
            )
            Text("130%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (current != 100) {
            TextButton({ value = 100f; save(100) }, Modifier.padding(horizontal = 8.dp), enabled = enabled) {
                Text(tr("100%로 재설정"))
            }
        }
    }
}

@Composable
private fun GoTo(mail: Mailbox, page: Page, title: String, icon: ImageVector) {
    ListItem(leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
        modifier = Modifier.clickable { mail.settingsPage(page) }) { Text(title) }
}

@Composable
private fun PreferenceGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(vertical = 6.dp), content = content)
    }
}

@Composable
private fun PreferenceMenu(title: String, value: String, options: Map<String, String>, enabled: Boolean, save: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListItem(modifier = Modifier.clickable(enabled = enabled) { open = true },
        supportingContent = { Text(options[value] ?: value, color = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(Icons.Outlined.ArrowDropDown, null) }) { Text(title) }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((key, label) in options) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                        open = false
                        if (key != value) save(key)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(key == value, null)
                        Text(label, Modifier.padding(start = 16.dp))
                    }
                }
            }
        }, confirmButton = { TextButton({ open = false }) { Text(tr("닫기")) } })
}

@Composable
private fun PinEditor(mail: Mailbox, remove: Boolean, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    @Composable fun field(label: String, value: String, change: (String) -> Unit) {
        DirectoryField(label, value, !saving, keyboard = KeyboardType.NumberPassword, onChange = change)
    }
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(if (remove) tr("화면 잠금 PIN을 삭제할까요?") else tr("화면 잠금 PIN")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mail.hasPin) field(tr("현재 PIN"), current) { current = authPinInput(it) }
                if (remove) Text(tr("이 계정에서 자동 잠금도 해제됩니다.")) else {
                    field(tr("새 PIN (숫자 4~6자리)"), pin) { pin = authPinInput(it) }
                    field(tr("새 PIN 확인"), repeat) { repeat = authPinInput(it) }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                saving = true
                scope.launch {
                    try {
                        if (remove) {
                            mail.api.request("DELETE", "/auth/lock-pin", json("currentPin" to current))
                            mail.savePrefs(json("autoLockMinutes" to "0"))
                        } else mail.api.request("POST", "/auth/lock-pin", json("pin" to pin, "currentPin" to current))
                        mail.hasPin = !remove
                        close()
                        mail.show(if (remove) tr("화면 잠금 PIN을 삭제했습니다.") else tr("화면 잠금 PIN을 저장했습니다."))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.userMessage() }
                    finally { saving = false }
                }
            }, enabled = !saving && (!mail.hasPin || authPinValid(current)) &&
                (remove || authPinValid(pin) && pin == repeat)) {
                Text(if (remove) tr("삭제") else tr("저장"))
            }
        },
        dismissButton = { TextButton(close, enabled = !saving) { Text(tr("취소")) } })
}

@Composable
private fun SettingSwitch(title: String, checked: Boolean, enabled: Boolean, detail: String = "", onChange: (Boolean) -> Unit) {
    ListItem(supportingContent = if (detail.isEmpty()) null else { { Text(detail) } },
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
        trailingContent = { Switch(checked, onCheckedChange = null, enabled = enabled) }) { Text(title) }
}
