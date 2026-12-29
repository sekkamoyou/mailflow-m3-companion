package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
internal fun GtdSettingsBlock(mail: Mailbox, initialReveal: Boolean? = null) {
    // The web registers this block on the categories slot for the GTD plugin, so it only
    // exists while the user has the plugin activated.
    if (!mail.pluginActive("gtd")) return
    val context = LocalContext.current
    val store = remember { context.getSharedPreferences("gtd-settings", Context.MODE_PRIVATE) }
    val stored = remember { store.getString("reveal", null) }
    val accounts = mail.accounts.filter { it.optBoolean("enabled", true) }
    var touched by remember { mutableStateOf(initialReveal != null || stored != null) }
    var reveal by remember {
        mutableStateOf(
            initialReveal ?: when (stored) {
                "1" -> true
                "0" -> false
                else -> accounts.any { it.optBoolean("gtd_enabled") }
            }
        )
    }
    LaunchedEffect(initialReveal) {
        if (initialReveal != null) {
            touched = true
            reveal = initialReveal
        }
    }
    LaunchedEffect(accounts.map { it.id to it.optBoolean("gtd_enabled") }) {
        if (!touched && store.getString("reveal", null) == null && accounts.isNotEmpty()) {
            reveal = accounts.any { it.optBoolean("gtd_enabled") }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Row(
        Modifier.fillMaxWidth().clickable {
            val next = !reveal
            touched = true
            reveal = next
            store.edit { putString("reveal", if (next) "1" else "0") }
        }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Switch(reveal, null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(tr("GTD"), style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            ToolInfo(tr("아래에서 계정별 GTD 설정을 확인하세요. 각 계정은 자체적인 켜기/끄기 토글을 유지합니다."))
        }
    }
    if (reveal) {
        Spacer(Modifier.height(8.dp))
        GtdSettingsContent(mail, includePet = !mail.api.demo)
    }
}

@Composable
internal fun GtdSettings(mail: Mailbox, back: () -> Unit) {
    Scaffold(topBar = { DirectoryBar(tr("업무 정리 설정"), back) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GtdSettingsContent(mail, includePet = !mail.api.demo)
            }
        }
    }
}

@Composable
private fun GtdSettingsContent(mail: Mailbox, includePet: Boolean) {
    val accounts = mail.accounts.filter { it.optBoolean("enabled", true) }
    var selected by remember(mail) { mutableStateOf(accounts.firstOrNull()?.id) }
    val account = accounts.find { it.id == selected } ?: accounts.firstOrNull()
    ToolInfo(tr("MailFlow를 GTD 시스템으로 전환하세요. 계정별로 활성화한 다음 각 상태를 해당 라벨이 있는 IMAP 폴더에 매핑합니다."))
    if (account == null) ToolInfo(tr("먼저 이메일 계정을 연결하세요."))
    else {
        ToolChoice(tr("이메일 계정"), account.id, accounts.associate { it.id to it.str("email_address") }) {
            selected = it
        }
        key(account.id) { FolderSettings(mail, account) }
    }
    if (includePet) {
        HorizontalDivider()
        GtdPetSettings(mail)
    }
}

@Composable
private fun FolderSettings(mail: Mailbox, account: JSONObject) {
    val task = rememberToolTask()
    var enabled by remember(account.id) { mutableStateOf(account.optBoolean("gtd_enabled")) }
    var folders by remember(account.id) { mutableStateOf(gtdFolderMap(account)) }
    val reserved = buildSet {
        val mapped = account.optJSONObject("folder_mappings")
        mapped?.keys()?.forEach { add(mapped.str(it)) }
        mail.folders[account.id]?.filter { it.str("special_use").isNotBlank() }?.forEach { add(it.str("path")) }
    }
    var status by remember(account.id) { mutableStateOf("") }
    LaunchedEffect(account.id) { mail.getFolders(account.id) }
    ToolProgress(task)
    ListItem(
        content = { Text(tr("이 계정의 GTD 분류")) },
        supportingContent = {
            Text(
                if (enabled) tr("GTD가 켜져 있습니다. 라벨이 폴더와 동기화되고 상태가 자동으로 전환됩니다.")
                else tr("이 계정에 대해 GTD 라벨과 자동 상태 전환을 사용 설정하세요.")
            )
        },
        trailingContent = { Switch(enabled, null, enabled = !task.busy) },
        modifier = Modifier.toggleable(enabled, !task.busy, Role.Switch) { checked ->
            task.run {
                mail.api.request("PUT", "/accounts/${encode(account.id)}", json("gtd_enabled" to checked))
                enabled = checked
                status = ""
                mail.load()
            }
        }
    )
    if (enabled) {
        Text(tr("분류별 폴더"), style = MaterialTheme.typography.titleMedium)
        ToolInfo(tr("완료 처리 시 GTD 폴더에서 사본이 삭제됩니다. 업무 정리 전용 폴더만 지정하세요."))
        gtdNames.forEach { (state, name) ->
            OutlinedTextField(
                folders[state].orEmpty(),
                { folders = folders + (state to it) },
                Modifier.fillMaxWidth(),
                label = { Text(name) },
                singleLine = true,
                readOnly = task.busy,
                placeholder = { Text(gtdDefaults.getValue(state)) }
            )
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button({
                task.run {
                    status = ""
                    val response = mail.api.request("PUT", "/accounts/${encode(account.id)}",
                        json("gtd_folders" to gtdSaveFolderOverrides(folders, reserved))) as JSONObject
                    folders = gtdFolderMap(response)
                    val rejected = gtdRejectedFoldersFromResponse(response)
                    mail.load()
                    status = if (rejected.isNotEmpty()) gtdRejectedFoldersMessage(rejected)
                    else tr("폴더 매핑이 저장되었습니다.")
                }
            }, enabled = !task.busy) { Text(tr("폴더 저장")) }
            OutlinedButton({
                task.run {
                    status = ""
                    val response = mail.api.request("POST", "/gtd/folders/ensure",
                        json("accountId" to account.id, "folders" to folderOverrides(folders, reserved))) as JSONObject
                    val rows = response.optJSONArray("results")?.objects().orEmpty()
                    status = gtdCreateFoldersMessage(rows)
                    response.optJSONObject("folders")?.let { persisted ->
                        var merged = folders
                        persisted.keys().forEach { key -> merged = merged + (key to persisted.str(key)) }
                        folders = merged
                        mail.load()
                    }
                    mail.getFolders(account.id)
                }
            }, enabled = !task.busy && !mail.api.demo) { Text(tr("없는 폴더 생성")) }
        }
    }
}
