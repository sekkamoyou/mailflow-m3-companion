package dev.mailflow.m3

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.materialkolor.dynamicColorScheme

class MainActivity : ComponentActivity() {
    private val model by viewModels<MailViewModel>()
    private var showingError = false
    private var interactionEpoch = 0

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (showingError) return super.onKeyDown(keyCode, event)
        val mail = model.mailbox
        if (mail != null && model.stage != SignIn.LOCKED && mail.page == Page.MAIL &&
            mail.composing == null && !mail.findingText && hasWindowFocus() &&
            mail.keyHandler?.invoke(event) == true) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!showingError) accept(intent)
    }

    private fun accept(intent: Intent) {
        MailNotifications.accept(this, intent)
        DeviceLinkQueue.offer(intent)
        model.handle(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installDeviceErrorHandler(applicationContext)
        showingError = storedDeviceError(applicationContext) != null
        if (savedInstanceState == null && !showingError) accept(intent)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent {
            val crashReport = remember { storedDeviceError(applicationContext) }
            if (crashReport != null) {
                DeviceErrorScreen(crashReport) {
                    clearDeviceError(applicationContext)
                    recreate()
                }
                return@setContent
            }
            val mail = model.mailbox
            val appContext = applicationContext
            var lastMailbox by remember { mutableStateOf<Mailbox?>(null) }
            var unlockedFromLock by remember { mutableStateOf(false) }
            var unlockEpoch by remember { mutableIntStateOf(-1) }
            LaunchedEffect(model.stage, mail) {
                when {
                    model.stage == SignIn.LOCKED -> {
                        unlockedFromLock = true
                        unlockEpoch = -1
                        if (mail != null && !mail.api.demo) {
                            val id = mail.current?.id.orEmpty()
                            if (id.isBlank()) ReaderSelectionStore.clear(appContext)
                            else ReaderSelectionStore.armLock(appContext, mail, id)
                        }
                    }
                    model.stage == SignIn.RESTORE -> Unit
                    mail == null -> {
                        unlockedFromLock = false
                        unlockEpoch = -1
                        ReaderSelectionStore.clear(appContext)
                    }
                    unlockedFromLock -> {
                        if (unlockEpoch < 0) unlockEpoch = interactionEpoch
                    }
                    else -> {
                        // Ordinary launch or fresh credentials: never reopen an old selection.
                        ReaderSelectionStore.clear(appContext)
                    }
                }
            }
            LaunchedEffect(mail) {
                if (mail == null && lastMailbox != null) DeviceLinkQueue.clear()
                if (mail != null) lastMailbox = mail
            }
            val appearance = remember(mail, mail?.user?.id) {
                mail?.let { it.appearanceForSession(appContext) }
            }
            LaunchedEffect(appearance, mail?.prefs, model.stage) {
                if (mail != null && model.stage != SignIn.LOCKED) {
                    appearance?.resume()
                }
            }
            val profile = appearance?.appearance ?: Appearance()
            val dark = profile.useDarkTheme(isSystemInDarkTheme())
            val view = LocalView.current
            val local = remember { getSharedPreferences("appearance", MODE_PRIVATE) }
            var wallpaper by remember { mutableStateOf(deviceWallpaperOptIn(local)) }
            val wallpaperActive = deviceWallpaperActive(wallpaper)
            val palette = remember(profile.palette, dark, wallpaper) {
                if (Build.VERSION.SDK_INT >= 31 && wallpaperActive) {
                    if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
                } else {
                    val seed = paletteSeedColor(profile.palette)?.let { Color(it) }
                        ?: Color(accents[profile.palette]?.light ?: 0xff6750a4)
                    if (profile.palette == "purple") mailFlowPurple(dark)
                    else dynamicColorScheme(seedColor = seed, isDark = dark)
                }
            }
            SideEffect {
                val bars = WindowCompat.getInsetsController(window, view)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
            }
            val density = LocalDensity.current
            val (scaledDensity, scaledFontScale) =
                scaledDensityValues(density.density, density.fontScale, uiScalePercentFromPrefs(mail?.prefs))
            CompositionLocalProvider(
                LocalDensity provides Density(scaledDensity, scaledFontScale),
                LocalWallpaper provides Wallpaper(wallpaperActive) { enabled ->
                    wallpaper = enabled
                    saveDeviceWallpaperOptIn(local, enabled)
                }
            ) {
                MaterialExpressiveTheme(colorScheme = palette, motionScheme = MotionScheme.expressive()) {
                    Surface(Modifier.fillMaxSize(), color = palette.surfaceContainer) {
                        // Never animate a locked or signed-out mailbox out behind the PIN screen.
                        if (mail == null || model.stage == SignIn.LOCKED) {
                            SignInScreen(model)
                        } else key(mail) {
                            NotificationBinding(mail)
                            rememberAttachedAiHistory(mail)
                            DeviceLinkEffect(mail, sharePending = model.share != null)
                            LaunchedEffect(
                                mail, model.stage, mail.loading, mail.accounts.size,
                                model.share, DeviceLinkQueue.pending, MailNotifications.tapped,
                                unlockedFromLock, unlockEpoch, mail.current?.id, mail.page, mail.composing
                            ) {
                                if (!unlockedFromLock || unlockEpoch < 0 ||
                                    model.stage == SignIn.LOCKED || model.stage == SignIn.RESTORE) return@LaunchedEffect
                                if (mail.api.demo) {
                                    unlockedFromLock = false
                                    ReaderSelectionStore.clear(appContext)
                                    return@LaunchedEffect
                                }
                                if (interactionEpoch != unlockEpoch || model.share != null ||
                                    DeviceLinkQueue.pending != null || MailNotifications.tapped != null ||
                                    mail.current != null || mail.composing != null || mail.page != Page.MAIL ||
                                    mail.selection.isNotEmpty()) {
                                    unlockedFromLock = false
                                    ReaderSelectionStore.clear(appContext)
                                    return@LaunchedEffect
                                }
                                if (mail.loading || mail.accounts.isEmpty()) {
                                    if (mail.loading) return@LaunchedEffect
                                    unlockedFromLock = false
                                    ReaderSelectionStore.clear(appContext)
                                    return@LaunchedEffect
                                }
                                val pending = ReaderSelectionStore.consumePending(appContext, mail)
                                unlockedFromLock = false
                                if (pending == null) return@LaunchedEffect
                                val startEpoch = unlockEpoch
                                val startPage = mail.page
                                val startQuery = mail.query
                                val startComposing = mail.composing
                                val startSelection = mail.selection
                                val startCurrent = mail.current?.id
                                mail.restoreSelectedMessage(pending) {
                                    interactionEpoch == startEpoch && model.stage != SignIn.LOCKED &&
                                        model.share == null && DeviceLinkQueue.pending == null &&
                                        MailNotifications.tapped == null && mail.page == startPage &&
                                        mail.query == startQuery && mail.composing == startComposing &&
                                        mail.selection == startSelection && mail.current?.id == startCurrent
                                }
                            }
                            LaunchedEffect(mail, mail.hasPin) { model.watchIdle() }
                            val owner = LocalLifecycleOwner.current
                            LaunchedEffect(mail, owner) {
                                owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { mail.liveUpdates() }
                            }
                            LaunchedEffect(model.share, mail.composing, mail.accounts, mail.loading) {
                                val draft = model.share ?: return@LaunchedEffect
                                if (mail.composing != null || mail.loading) return@LaunchedEffect
                                if (mail.accounts.none { it.optBoolean("enabled", true) }) {
                                    mail.page = Page.ACCOUNTS
                                } else {
                                    mail.composing = draft.copy(defaultSender = mail.prefs.str("defaultSender"))
                                    model.share = null
                                }
                            }
                            MailboxHost(mail, onLock = { model.lock() }, onLogout = model::logout)
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val mail = model.mailbox
        MailNotifications.leaveForeground(
            if (mail != null && model.stage != SignIn.LOCKED) MailNotifications.owner(mail) else null
        )
    }

    override fun onUserInteraction() {
        interactionEpoch++
        super.onUserInteraction()
        model.interacted()
    }
}

internal data class Wallpaper(val enabled: Boolean, val update: (Boolean) -> Unit)
internal val LocalWallpaper = staticCompositionLocalOf { Wallpaper(false) {} }
internal data class Accent(val label: String, val light: Long)
internal val accents get() = linkedMapOf(
    "purple" to Accent(tr("보라"), 0xff6750a4), "blue" to Accent(tr("파랑"), 0xff0061a4),
    "teal" to Accent(tr("청록"), 0xff006a6a), "green" to Accent(tr("초록"), 0xff386a20),
    "orange" to Accent(tr("주황"), 0xff9c4300), "rose" to Accent(tr("장미"), 0xff984061)
)

@Composable
internal fun MailboxHost(mail: Mailbox, onLock: () -> Unit, onLogout: () -> Unit) {
    val page = mail.page
    val seed = mail.composing
    val settings = page == Page.SETTINGS || page.isSettingsChild
    val back = mail::previousPage
    var composerModal by remember(seed) { mutableStateOf(true) }
    var adminStartOAuth by rememberSaveable { mutableStateOf(false) }
    var accountChild by rememberSaveable { mutableStateOf<Page?>(null) }
    // Keep the mailbox mounted. In particular, closing a panel must not recreate
    // the LazyListState, search text, expanded conversation or selected rows.
    Box(Modifier.fillMaxSize()) {
        val obscured = page != Page.MAIL || (seed != null && composerModal)
        Box(Modifier.fillMaxSize().then(if (obscured) Modifier.clearAndSetSemantics {} else Modifier)) {
            MailWorkspace(mail, onLock, onLogout)
        }
        if (page != Page.MAIL) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { /* prevent hits on the mailbox */ }
                .then(if (seed != null && composerModal) Modifier.clearAndSetSemantics {} else Modifier)) {
                when (page) {
                    Page.CONTACTS -> ContactsScreen(mail.api, back) { mail.compose(to = it) }
                    Page.SCHEDULED -> ScheduledScreen(mail, back)
                    Page.GTD -> GtdScreen(mail, back)
                    else -> if (settings) {
                        val child = page.takeIf { it.isSettingsChild }
                        val childBack: () -> Unit = {
                            if (accountChild == page) {
                                accountChild = null
                                mail.settingsPage(Page.ACCOUNTS)
                            } else back()
                        }
                        SettingsScreen(mail, childBack, onLogout, childPage = child) {
                            if (child != null) WithSettingsEntry(mail, child) {
                                when (child) {
                                    Page.ACCOUNTS -> {
                                        val target = remember(mail) { mail.sidebarAccountTarget }
                                        SideEffect { mail.sidebarAccountTarget = null }
                                        AccountsScreen(
                                            mail.api, mail.accounts, childBack, mail::load,
                                            onOpenIntegrations = if (mail.user.optBoolean("isAdmin")) ({
                                                adminStartOAuth = true
                                                accountChild = Page.ADMIN
                                                mail.settingsPage(Page.ADMIN)
                                            }) else null,
                                            sidebarTarget = target,
                                            onOAuth = {
                                                accountChild = Page.OAUTH
                                                mail.settingsPage(Page.OAUTH)
                                            }
                                        )
                                    }
                                    Page.OAUTH -> OAuthAccounts(mail, childBack)
                                    Page.PROFILE -> ProfileScreen(mail, childBack)
                                    Page.ADMIN -> AdminScreen(mail, openOAuth = adminStartOAuth,
                                        onOAuthConsumed = { adminStartOAuth = false }, back = childBack)
                                    Page.DIAGNOSTICS -> DiagnosticsScreen(mail, childBack)
                                    Page.FOLDERS -> FolderScreen(mail, childBack)
                                    Page.RULES -> RulesScreen(mail, childBack, mail.ruleSender)
                                    Page.SPAM -> SpamScreen(mail, childBack)
                                    Page.CATEGORIES -> CategoryScreen(mail, childBack)
                                    Page.WEBHOOKS -> WebhooksScreen(mail, childBack)
                                    Page.NOTIFICATIONS -> NotificationSettings(mail, childBack)
                                    Page.AI -> AiScreen(mail, childBack)
                                    Page.PLUGINS -> if (LocalSettingsEntry.current == "plugins-todoist") {
                                        TodoistSettings(mail, childBack)
                                    } else PluginsScreen(mail, childBack)
                                    Page.TEMPLATES -> TemplatesScreen(mail, childBack)
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
        if (seed != null) key(seed) {
            var windowed by rememberSaveable { mutableStateOf(true) }
            ComposeWindowHost(
                windowed = windowed, onWindowedChange = { windowed = it },
                onModalChange = { composerModal = it }
            ) { desktop, canWindow, toggleWindow ->
                ComposerScreen(mail.api, mail.accounts, seed,
                    { if (mail.composing === seed) mail.composing = null },
                    { if (mail.composing === seed) mail.complete(it) },
                    mail.scope, mail.prefs.optInt("undoSendSeconds", 10).coerceIn(0, 30), mail = mail,
                    windowed = desktop, canWindow = canWindow, onToggleWindow = toggleWindow)
            }
        }
        val controls = when {
            mail.composing != null -> 64.dp
            mail.page != Page.MAIL -> 0.dp
            mail.current != null -> 72.dp
            mail.selection.isEmpty() -> 80.dp
            else -> 0.dp
        }
        SnackbarHost(mail.snackbar, Modifier.align(Alignment.BottomCenter).widthIn(max = 600.dp)
            .navigationBarsPadding().imePadding().padding(bottom = controls))
    }
}

@Composable
internal fun WithSettingsEntry(mail: Mailbox, page: Page, content: @Composable () -> Unit) {
    // Do not retarget a screen while its exit animation is running.
    val initial = remember(mail, page) { mail.initialSettingsEntry(page) }
    CompositionLocalProvider(LocalSettingsEntry provides initial, content = content)
}

internal fun Appearance.useDarkTheme(systemDark: Boolean) = theme == "dark" || (theme == "system" && systemDark)
