package dev.mailflow.m3

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.os.Process
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import org.json.JSONObject
import java.util.Locale

internal val languageNames = linkedMapOf(
    "ko" to "한국어", "en" to "English", "fr" to "Français", "de" to "Deutsch",
    "es" to "Español", "it" to "Italiano", "ru" to "Русский", "zhCN" to "简体中文",
    "pl" to "Polski", "cs" to "Čeština", "ptBR" to "Português (Brasil)"
)

internal fun languageTag(code: String) = when (code) {
    "zhCN" -> "zh-CN"
    "ptBR" -> "pt-BR"
    else -> code
}

internal fun supportedLanguage(locale: Locale): String? = when (locale.language) {
    "pt" -> "ptBR"
    "zh" -> "zhCN".takeUnless { locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO") }
    else -> locale.language.takeIf { it in languageNames }
}

private fun LocaleList.supported(): String? = (0 until size()).firstNotNullOfOrNull { supportedLanguage(get(it)) }

internal fun languageProcessEligible(
    sdkInt: Int, processName: String?, packageName: String, processUid: Int, appUid: Int
): Boolean {
    // Isolated services run under a separate UID on every API level. On API 26–27 their
    // credential-encrypted storage is unavailable before unlock, so UID has to be checked
    // before any SharedPreferences access. API 28+ additionally exposes the process name.
    if (processUid != appUid) return false
    return sdkInt < 28 || processName == packageName
}

internal fun shouldReloadLanguage(
    initialized: Boolean, sdkInt: Int, processName: String?, packageName: String, processUid: Int, appUid: Int
): Boolean = initialized && languageProcessEligible(sdkInt, processName, packageName, processUid, appUid)

class MailFlowApplication : Application() {
    private fun eligibleProcess(): Boolean = languageProcessEligible(
        Build.VERSION.SDK_INT,
        if (Build.VERSION.SDK_INT >= 28) getProcessName() else null,
        packageName,
        Process.myUid(),
        applicationInfo.uid
    )

    override fun onCreate() {
        super.onCreate()
        if (!eligibleProcess()) return
        AppLanguage.initialize(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!shouldReloadLanguage(
                AppLanguage.initialized,
                Build.VERSION.SDK_INT,
                if (Build.VERSION.SDK_INT >= 28) getProcessName() else null,
                packageName,
                Process.myUid(),
                applicationInfo.uid
            )
        ) return
        AppLanguage.loadSelection()
    }
}

// Each bundle uses the original Korean message as its key. Arguments are substituted once,
// after lookup. Email addresses, subjects and arbitrary server text never become dictionary keys.
internal object AppLanguage {
    private lateinit var app: Application
    val initialized get() = ::app.isInitialized
    private data class Pack(val code: String, val words: Map<String, String>)
    private var active by mutableStateOf(Pack("ko", emptyMap()))
    val code get() = active.code
    val locale: Locale get() = Locale.forLanguageTag(languageTag(code))
    private val local get() = app.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun initialize(application: Application) {
        app = application
        loadSelection()
    }

    fun loadSelection() {
        val override = if (Build.VERSION.SDK_INT >= 33) app.getSystemService(LocaleManager::class.java)
            .applicationLocales.supported() else null
        val saved = local.getString("language", null)?.takeIf { it in languageNames }
        load(override ?: saved ?: app.resources.configuration.locales.supported() ?: "en")
    }

    private fun load(value: String) {
        if (value == code || value !in languageNames) return
        val words = if (value == "ko") emptyMap() else {
            val json = app.assets.open("i18n/$value.json").bufferedReader().use { JSONObject(it.readText()) }
            json.keys().asSequence().associateWith { json.getString(it) }
        }
        active = Pack(value, words)
    }

    fun choose(value: String) {
        if (!initialized || value !in languageNames) return
        load(value)
        local.edit { putString("language", value) }
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = app.getSystemService(LocaleManager::class.java)
            val selected = LocaleList.forLanguageTags(languageTag(value))
            if (manager.applicationLocales != selected) manager.applicationLocales = selected
        }
    }

    fun text(key: String) = active.words[key] ?: key
}

private val slot = Regex("""\{([1-9][0-9]*)\}""")
internal fun formatMessage(template: String, args: Array<out Any?>): String =
    slot.replace(template) { match -> args[match.groupValues[1].toInt() - 1].toString() }
internal fun tr(key: String) = AppLanguage.text(key)
internal fun tr(key: String, vararg args: Any?) = formatMessage(AppLanguage.text(key), args)

@Composable
internal fun LanguagePicker(mail: Mailbox? = null, enabled: Boolean = true) {
    var visible by remember { mutableStateOf(false) }
    val title = tr("언어")
    val current = languageNames.getValue(AppLanguage.code)
    if (mail == null) {
        TextButton({ visible = true }, enabled = enabled) {
            Icon(Icons.Outlined.Language, title, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(current)
        }
    } else ListItem(modifier = Modifier.clickable(enabled = enabled) { visible = true },
        leadingContent = { Icon(Icons.Outlined.Language, null) },
        supportingContent = { Text(current) }) { Text(title) }
    if (visible) AlertDialog(onDismissRequest = { visible = false }, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((key, label) in languageNames) Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                        visible = false
                        if (mail == null || mail.api.demo) AppLanguage.choose(key)
                        else mail.savePrefs(json("language" to key))
                    }, verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(key == AppLanguage.code, null)
                    Text(label, Modifier.padding(start = 12.dp))
                }
            }
        },
        confirmButton = { TextButton({ visible = false }) { Text(tr("닫기")) } })
}
