package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun relatedMail(account: String, field: String, value: String): MailQuery {
    require(field == "subject" || field == "from")
    val escaped = value.trim().replace("\\", "\\\\").replace("\"", "\\\"")
    return MailQuery(account = account, search = "in:all $field:\"$escaped\"")
}

@Composable
internal fun BlockSenderDialog(mail: Mailbox, address: String, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(tr("발신자를 차단할까요?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(address, style = MaterialTheme.typography.titleMedium)
                Text(tr("모든 계정에서 이 주소의 새 메일을 휴지통으로 이동합니다. 휴지통이 없으면 영구 삭제될 수 있습니다."))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                busy = true
                scope.launch {
                    try {
                        mail.api.request("POST", "/block-list", json("emailAddress" to address.lowercase()))
                        mail.show(tr("발신자를 차단했습니다."))
                        close()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.userMessage() }
                    finally { busy = false }
                }
            }, enabled = !busy && address.matches(directoryAddress)) { Text(tr("차단"), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(close, enabled = !busy) { Text(tr("취소")) } }
    )
}

internal fun recentFolderPatch(prefs: JSONObject, accountId: String, path: String): JSONObject {
    val previous = prefs.optJSONArray("recentFolders")?.objects().orEmpty()
    val next = listOf(json("accountId" to accountId, "path" to path)) + previous.filterNot {
        it.str("accountId") == accountId && it.str("path") == path
    }
    return json("recentFolders" to JSONArray(next.take(5)))
}

internal fun Mailbox.rememberFolder(accountId: String, path: String) {
    if (accountId.isNotBlank() && path.isNotBlank()) savePrefs(recentFolderPatch(prefs, accountId, path))
}

internal data class FolderOption(
    val path: String, val label: String, val section: String,
    val parent: String = "", val kind: String = "folder"
)

internal fun moveOptions(folders: List<JSONObject>, prefs: JSONObject, accountId: String,
                         excluded: Set<String>, query: String,
                         account: JSONObject? = null,
                         allow: (JSONObject) -> Boolean = { true }): List<FolderOption> {
    val ordered = orderedFolders(folders, prefs, accountId, includeHidden = true)
        .filter { it.str("path").isNotBlank() && it.str("path") !in excluded && allow(it) }
    val byPath = ordered.associateBy { it.str("path") }
    val paths = ordered.map { it.str("path") }.toMutableSet()
    val options = mutableListOf<FolderOption>()
    val labels = prefs.optJSONArray("favoriteFolders")?.objects().orEmpty()
        .filter { it.str("accountId") == accountId }.associate { it.str("path") to it.str("label") }
    val mapping = account?.optJSONObject("folder_mappings")
    fun addOption(path: String, section: String) {
        if (!paths.remove(path)) return
        val folder = byPath[path]
        val favorite = labels[path].orEmpty().takeIf { it.isNotBlank() }
        val localized = folderName(path)
        val rawName = folder?.str("name").orEmpty().trim()
        val label = favorite ?: when {
            localized != path -> localized
            rawName.isNotBlank() -> rawName
            else -> path.substringAfterLast(folder?.str("delimiter").orEmpty().ifBlank { "/" }).ifBlank { path }
        }
        val parent = if (favorite == null) folder?.let(::folderParentLabel).orEmpty() else ""
        val kind = folderKind(path, folder?.str("special_use").orEmpty(), mapping)
        val delimiter = folder?.str("delimiter")?.takeIf { it.isNotBlank() } ?: "/"
        val normalizedPath = path.split(delimiter).filter { it.isNotEmpty() }.joinToString("/")
        val haystack = listOfNotNull(path, normalizedPath, label, parent, folder?.str("name"), folderName(path))
        if (query.isBlank() || haystack.any { it.contains(query.trim(), ignoreCase = true) }) {
            options.add(FolderOption(path, label, section, parent, kind))
        }
    }
    prefs.optJSONArray("recentFolders")?.objects()?.filter { it.str("accountId") == accountId }
        ?.forEach { addOption(it.str("path"), tr("최근 폴더")) }
    labels.keys.forEach { addOption(it, tr("즐겨찾기")) }
    paths.toList().forEach { addOption(it, tr("폴더")) }
    return options
}

internal fun gtdPickerTargets(rows: List<JSONObject>, accountId: String): List<JSONObject> =
    rows.filter { it.id.isNotBlank() && (accountId.isBlank() || it.str("account_id") == accountId) }

internal fun gtdMovePickerChoices(
    folderMap: Map<String, String>, targetFolders: Collection<String>, query: String
): List<String> {
    val folders = targetFolders.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val base = if (folders.size == 1) gtdMovePickerStates(folderMap, folders.single())
        else gtdMovePickerStates(folderMap, folders.firstOrNull().orEmpty())
    val q = query.trim()
    return base.filter { state ->
        val path = folderMap[state]?.trim().orEmpty()
        val name = gtdNames[state] ?: state
        folders.none { it.equals(path, ignoreCase = true) } &&
            (q.isBlank() || name.contains(q, ignoreCase = true) || path.contains(q, ignoreCase = true))
    }
}

internal fun gtdBulkUndoable(result: GtdBulkResult): Boolean =
    result.undoTokens.isNotEmpty() && !result.irreversible

internal fun gtdBulkNotice(result: GtdBulkResult, stateLabel: String): String? = when {
    result.total == 0 || result.tagged == 0 -> null
    result.tagged == result.total -> tr("{1}개를 {2}(으)로 지정함", result.tagged, stateLabel)
    else -> tr("{1}개 중 {2}개를 {3}(으)로 지정함", result.total, result.tagged, stateLabel)
}

private fun Mailbox.classifyFromPicker(rows: List<JSONObject>, state: String) {
    val targets = rows.filter { it.id.isNotBlank() }
    selection = emptySet()
    if (targets.isEmpty()) return
    scope.launch {
        val result = try {
            gtdClassifyMany(this@classifyFromPicker, targets, state)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            refresh()
            show(tr("라벨을 적용할 수 없습니다."))
            return@launch
        }
        val stateLabel = gtdNames[state] ?: state
        val notice = gtdBulkNotice(result, stateLabel)
        if (notice == null) {
            show(tr("라벨을 적용할 수 없습니다."))
            return@launch
        }
        if (!gtdBulkUndoable(result)) {
            show(notice)
            return@launch
        }
        snackbar.currentSnackbarData?.dismiss()
        val response = snackbar.showSnackbar(notice, tr("실행 취소"), duration = SnackbarDuration.Long)
        if (response == SnackbarResult.ActionPerformed) {
            val ok = try {
                gtdUndoMany(this@classifyFromPicker, result.undoTokens)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
            if (!ok) show(tr("라벨을 실행취소할 수 없습니다."))
        }
    }
}

@Composable
internal fun MailFolderDialog(
    mail: Mailbox, rows: List<JSONObject>, action: String, close: () -> Unit,
    onGtdClassified: (() -> Unit)? = null,
    choose: (String) -> Unit
) {
    val id = rows.first().str("account_id")
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var folders by remember(id) { mutableStateOf<List<JSONObject>?>(null) }
    var state by remember { mutableStateOf("") }
    val account = mail.accounts.find { it.id == id }
    val sourceFolders = rows.map { it.str("folder") }.filter { it.isNotBlank() }.toSet()
    val gtd = (action == "move" || action == "threadMove") && account != null && account.gtdActive && mail.pluginActive("gtd")
    val threadTarget = if (action == "threadMove") gtdThreadClassifyTarget(rows, id) else null
    val folderMap = if (gtd) gtdFolderMap(account!!) else emptyMap()
    val gtdFolders = if (action == "threadMove") listOfNotNull(threadTarget?.str("folder")?.takeIf { it.isNotBlank() }) else sourceFolders
    val states = if (gtd && (action != "threadMove" || threadTarget != null)) {
        gtdMovePickerChoices(folderMap, gtdFolders, query)
    } else emptyList()
    LaunchedEffect(id) {
        try { folders = mail.fetchFolders(id) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    if (state.isNotEmpty()) {
        val selectedState = gtdNames[state] ?: state
        AlertDialog(onDismissRequest = { state = "" }, title = { Text(tr("업무 분류를 적용할까요?")) },
            text = {
                Text(if (action == "threadMove")
                    tr("대화에서 ‘{1}’ 분류를 적용합니다. 기존 GTD 분류는 교체됩니다.", selectedState)
                else tr("선택한 메일의 대화에 ‘{1}’ 분류를 적용합니다. 기존 GTD 분류는 교체됩니다.", selectedState))
            },
            confirmButton = {
                TextButton({
                    if (action == "threadMove") {
                        threadTarget?.let { mail.classifyFromPicker(listOf(it), state) }
                    } else {
                        mail.classifyFromPicker(gtdPickerTargets(rows, id), state)
                    }
                    state = ""
                    (onGtdClassified ?: close)()
                }) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ state = "" }) { Text(tr("취소")) } })
        return
    }
    val excluded = if (action == "copy") {
        sourceFolders.take(1).toSet()
    } else sourceFolders + folderMap.values
    val options = remember(folders, mail.prefs, id, rows, query, folderMap, action, account) {
        if (action == "copy") {
            val source = rows.firstOrNull()?.str("folder").orEmpty()
            moveOptions(folders.orEmpty(), mail.prefs, id, excluded, query, account) {
                canCopyFolder(it, account, source)
            }
        } else {
            moveOptions(folders.orEmpty(), mail.prefs, id, excluded, query, account)
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (action == "copy") tr("폴더에 복사") else tr("폴더로 이동")) },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, label = { Text(tr("폴더 검색")) })
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (states.isNotEmpty()) {
                        DirectorySection(tr("업무 정리 (GTD)"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            states.forEach { key ->
                                AssistChip({ state = key }, { Text(gtdNames[key] ?: key) })
                            }
                        }
                    }
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    else if (folders == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (options.isEmpty() && states.isEmpty()) Text(tr("선택할 폴더가 없습니다."), Modifier.padding(top = 12.dp))
                    options.forEachIndexed { index, option ->
                        if (option.section != options.getOrNull(index - 1)?.section) DirectorySection(option.section)
                        Row(Modifier.fillMaxWidth().clickable { choose(option.path) }.heightIn(min = 48.dp).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            val icon = when (option.kind) {
                                "sent" -> Icons.AutoMirrored.Outlined.Send
                                "trash" -> Icons.Outlined.Delete
                                "draft" -> Icons.Outlined.Edit
                                "spam" -> Icons.Outlined.Shield
                                else -> Icons.Outlined.Folder
                            }
                            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Column(Modifier.padding(start = 12.dp)) {
                                if (option.parent.isNotBlank()) {
                                    Text("${option.parent} / ", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                                Text(option.label, style = MaterialTheme.typography.bodyLarge)
                                if (option.label != folderName(option.path)) Text(option.path, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(tr("취소")) } })
}
