package dev.mailflow.m3

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.paths(key: String, account: String): List<String> {
    val array = optJSONObject(key)?.optJSONArray(account) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.distinct()
}

internal fun orderedFolders(rows: List<JSONObject>, prefs: JSONObject, id: String, includeHidden: Boolean): List<JSONObject> {
    val hidden = if (includeHidden) emptySet() else prefs.paths("hiddenFolders", id).toSet()
    val order = prefs.paths("folderOrder", id).withIndex().associate { it.value to it.index }
    return rows.filterNot { it.optBoolean("no_select") || it.str("path") in hidden }
        .sortedBy { order[it.str("path")] ?: Int.MAX_VALUE }
}

fun visibleFolders(mail: Mailbox, accountId: String): List<JSONObject> =
    orderedFolders(mail.folders[accountId].orEmpty(), mail.prefs, accountId, false)

fun favoriteFolders(mail: Mailbox): List<JSONObject> {
    val accounts = mail.accounts.filter { it.optBoolean("enabled", true) }.map { it.id }.toSet()
    return mail.prefs.optJSONArray("favoriteFolders")?.objects().orEmpty().filter {
        it.str("accountId") in accounts && it.str("path").isNotEmpty()
    }
}

internal fun protectedFolder(folder: JSONObject, account: JSONObject): Boolean {
    val path = folder.str("path")
    val lower = path.lowercase()
    val special = folder.str("special_use").lowercase()
    val mapping = account.optJSONObject("folder_mappings")
    if (mapping != null && mapping.keys().asSequence().any { mapping.str(it) == path }) return true
    return lower in setOf("inbox", "sent", "sent items", "drafts", "spam", "junk", "archive", "snoozed") ||
        lower.startsWith("[gmail]/") || lower.contains("trash") || lower.contains("deleted") ||
        listOf("sent", "draft", "trash", "junk", "spam", "archive", "flagged", "all").any { special.contains(it) }
}

// Never remove another account's entries when changing a path. An IMAP rename also moves descendants.
internal fun renamedFolderPrefs(prefs: JSONObject, id: String, from: String, to: String?, delimiter: String): JSONObject {
    fun replacement(path: String): String? = when {
        path == from -> to
        to != null && path.startsWith(from + delimiter) -> to + path.removePrefix(from)
        else -> path
    }
    val patch = JSONObject()
    for (key in listOf("folderOrder", "hiddenFolders")) {
        val original = prefs.paths(key, id)
        val result = original.mapNotNull(::replacement).distinct()
        if (result != original) patch.put(key, prefs.getJSONObject(key).with(id, JSONArray(result)))
    }
    val favorites = prefs.optJSONArray("favoriteFolders")?.objects().orEmpty()
    if (favorites.any { it.str("accountId") == id && replacement(it.str("path")) != it.str("path") }) {
        patch.put("favoriteFolders", JSONArray(favorites.mapNotNull {
            if (it.str("accountId") != id) it else replacement(it.str("path"))?.let { path -> it.with("path", path) }
        }))
    }
    return patch
}

private enum class FolderAction(private val titleKey: String) {
    CREATE("폴더 만들기"), ADD_CHILD("하위 폴더 만들기"), RENAME("폴더 이름 변경"),
    EMPTY("폴더 비우기"), DELETE("폴더 삭제"), READ("모두 읽음으로 표시"), LABEL("즐겨찾기 이름 변경");
    val title get() = tr(titleKey)
}

@Composable
fun FolderScreen(mail: Mailbox, back: () -> Unit) {
    val accounts = mail.accounts.filter { it.optBoolean("enabled", true) }
    val initialEntry = LocalSettingsEntry.current
    var selection by rememberSaveable { mutableStateOf(mail.query.account) }
    val account = accounts.find { it.id == selection } ?: accounts.firstOrNull()
    var usage by rememberSaveable { mutableStateOf(initialEntry == "folders-usage") }
    if (account == null) {
        Scaffold(topBar = { DirectoryBar(tr("폴더 관리"), back) }) { padding ->
            Text(tr("먼저 이메일 계정을 연결하세요."), Modifier.padding(padding).padding(20.dp))
        }
        return
    }
    if (usage) {
        FolderUsage(mail, account, onAccountChange = { selection = it }) { usage = false }
        return
    }
    val id = account.id
    var selected by remember(id) { mutableStateOf<JSONObject?>(null) }
    var action by remember(id) { mutableStateOf<FolderAction?>(null) }
    var choosing by remember(id) { mutableStateOf<FolderAction?>(null) }
    var loading by remember(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    var retry by remember(id) { mutableIntStateOf(0) }
    var error by remember(id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val rows = mail.folders[id].orEmpty()
    val ordered = remember(rows, mail.prefs, id) { orderedFolders(rows, mail.prefs, id, true) }
    val hidden = mail.prefs.paths("hiddenFolders", id)
    val favorites = mail.prefs.optJSONArray("favoriteFolders")?.objects().orEmpty()
    var managingFavorites by rememberSaveable { mutableStateOf(false) }
    var managingHidden by rememberSaveable { mutableStateOf(false) }
    var managingOrder by rememberSaveable { mutableStateOf(false) }
    var pendingEntry by rememberSaveable {
        mutableStateOf(initialEntry.takeUnless { it == "folders-usage" }.orEmpty())
    }
    LaunchedEffect(pendingEntry) {
        val entry = pendingEntry
        if (entry.isBlank()) return@LaunchedEffect
        pendingEntry = ""
        when (entry) {
            "folders-create" -> { selected = null; action = FolderAction.CREATE }
            "folders-rename" -> choosing = FolderAction.RENAME
            "folders-empty" -> choosing = FolderAction.EMPTY
            "folders-delete" -> choosing = FolderAction.DELETE
            "folders-favorites" -> managingFavorites = true
            "folders-hidden" -> managingHidden = true
            "folders-order" -> managingOrder = true
        }
    }
    fun display(folder: JSONObject): String =
        inboxFolderDisplayName(folder, account, folder.str("path"))
    val enabled = !busy && !loading && !mail.updatingPrefs
    val drag = remember(id) { InboxFolderDragState() }
    val delimiter = inboxFolderDelimiter(rows)
    SideEffect {
        drag.visibleRows = ordered.map {
            MailFolderRow(it.str("path"), display(it), 0, false, true, 0)
        }
    }
    fun changePaths(key: String, paths: List<String>) {
        val all = mail.prefs.optJSONObject(key) ?: JSONObject()
        mail.savePrefs(json(key to all.with(id, JSONArray(paths))))
    }
    fun changeFavorites(next: List<JSONObject>) = mail.savePrefs(json("favoriteFolders" to JSONArray(next)))
    fun finishFolderDrag() {
        val dragged = drag.dragPath
        val target = drag.dropTarget
        drag.clear()
        if (dragged != null && target != null) {
            val saved = inboxPrefPaths(mail.prefs, "folderOrder", id)
            val next = inboxReorderFolderPaths(rows, saved, dragged, target.first, target.second)
            if (next != null) changePaths("folderOrder", next)
        }
    }
    fun commit(block: suspend () -> String) {
        if (!enabled) return
        busy = true
        scope.launch {
            try {
                val result = block()
                retry++
                mail.refresh()
                mail.show(result)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mail.show(e.userMessage()) }
            finally { busy = false }
        }
    }
    LaunchedEffect(id, retry) {
        error = ""
        loading = true
        try {
            mail.fetchFolders(id)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
        finally { loading = false }
    }
    Scaffold(topBar = {
        DirectoryBar(tr("폴더 관리"), back) {
            if (favorites.isNotEmpty()) BarIcon(Icons.Outlined.Bookmarks, tr("즐겨찾기 관리"), enabled) { managingFavorites = true }
            BarIcon(Icons.Outlined.Refresh, tr("폴더 새로고침"), enabled) { retry++ }
            BarIcon(Icons.Outlined.CreateNewFolder, tr("새 폴더"), enabled) {
                selected = null
                action = FolderAction.CREATE
            }
        }
    }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Box(Modifier.padding(16.dp)) {
                    DirectoryChoice(tr("계정"), id, accounts.associate { it.id to it.str("email_address") }, !busy) { selection = it }
                }
                DirectoryAction(tr("받은편지함 정리"), Icons.Outlined.AutoDelete, !busy, tr("대량 메일을 보낸 사람별로 검토하고 정리합니다.")) { usage = true }
                if (!mail.api.demo) {
                    DirectoryAction(tr("서버 폴더 동기화"), Icons.Outlined.Sync, enabled) {
                        commit {
                            mail.api.request("POST", "/mail/sync-folders", json("accountId" to id))
                            tr("폴더 동기화를 요청했습니다.")
                        }
                    }
                }
                if (busy || loading || mail.updatingPrefs) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) {
                    Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                    TextButton({ retry++ }) { Text(tr("다시 시도")) }
                } else if (ordered.isEmpty() && !loading) Text(tr("폴더가 없습니다."), Modifier.padding(20.dp))
                HorizontalDivider()
            }
            itemsIndexed(ordered, key = { _, it -> it.str("path") }) { _, folder ->
                val path = folder.str("path")
                val favorite = favorites.find { it.str("accountId") == id && it.str("path") == path }
                val protected = protectedFolder(folder, account)
                var menu by remember(id) { mutableStateOf(false) }
                val total = folder.str("total_count").ifBlank { folder.str("cached_total_count") }
                val unread = folder.str("unread_count").ifBlank { folder.str("cached_unread_count") }
                val title = display(folder)
                val detail = listOfNotNull(
                    path.takeIf { title != path },
                    if (path in hidden) tr("숨김") else null,
                    if (total.isNotEmpty()) tr("전체 {1}", total) else null,
                    if (unread.isNotEmpty()) tr("안 읽음 {1}", unread) else null,
                    if (folder.optBoolean("counts_stale")) tr("이전 집계") else null
                ).joinToString(" · ")
                val dropHere = drag.dropTarget?.takeIf { it.first == path }
                val latestDelimiter by rememberUpdatedState(delimiter)
                Column(Modifier.fillMaxWidth().onGloballyPositioned { drag.bounds[path] = it.boundsInRoot() }) {
                    if (dropHere?.second == false) {
                        HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.primary, thickness = 2.dp)
                    }
                    ListItem(
                        content = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        leadingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(32.dp)
                                        .pointerInput(path) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    drag.start(path, drag.bounds[path]?.center?.y ?: 0f)
                                                },
                                                onDrag = { change, amount ->
                                                    change.consume()
                                                    drag.move(amount.y, latestDelimiter)
                                                },
                                                onDragEnd = { finishFolderDrag() },
                                                onDragCancel = { finishFolderDrag() }
                                            )
                                        }
                                        .semantics { contentDescription = tr("끌어서 폴더 순서 변경") },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Outlined.DragIndicator, null, Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f))
                                }
                                Icon(if (favorite == null) Icons.Outlined.Folder else Icons.Outlined.Star,
                                    if (favorite == null) null else tr("즐겨찾기"), tint = MaterialTheme.colorScheme.primary)
                            }
                        },
                        supportingContent = if (detail.isEmpty()) null else { { Text(detail) } },
                        enabled = !busy, onClick = { mail.navigate(MailQuery(id, path)) },
                        trailingContent = {
                            Box {
                                BarIcon(Icons.Outlined.MoreVert, tr("{1} 폴더 옵션", path), enabled) { menu = true }
                                DropdownMenu(menu, { menu = false }, Modifier.heightIn(max = 440.dp)) {
                                    @Composable fun option(label: String, run: () -> Unit) {
                                        DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; run() })
                                    }
                                    @Composable fun ask(kind: FolderAction) = option(kind.title) { selected = folder; action = kind }
                                    ask(FolderAction.READ)
                                    if (!mail.api.demo) {
                                        option(tr("동기화")) {
                                            commit {
                                                mail.api.request("POST", "/mail/sync-folder", json("accountId" to id, "folder" to path))
                                                tr("폴더 동기화를 요청했습니다.")
                                            }
                                        }
                                    }
                                    if (favorite == null) option(tr("즐겨찾기 추가")) {
                                        changeFavorites(favorites + json("accountId" to id, "path" to path))
                                    } else {
                                        option(tr("즐겨찾기 해제")) { changeFavorites(favorites - favorite) }
                                        ask(FolderAction.LABEL)
                                    }
                                    option(if (path in hidden) tr("폴더 표시") else tr("폴더 숨기기")) {
                                        changePaths("hiddenFolders", if (path in hidden) hidden - path else hidden + path)
                                    }
                                    val savedOrder = inboxPrefPaths(mail.prefs, "folderOrder", id)
                                    val upOrder = inboxMoveFolderBy(rows, savedOrder, path, -1)
                                    val downOrder = inboxMoveFolderBy(rows, savedOrder, path, 1)
                                    if (upOrder != null) option(tr("위로 이동")) { changePaths("folderOrder", upOrder) }
                                    if (downOrder != null) option(tr("아래로 이동")) { changePaths("folderOrder", downOrder) }
                                    HorizontalDivider()
                                    ask(FolderAction.ADD_CHILD)
                                    if (!protected) ask(FolderAction.RENAME)
                                    ask(FolderAction.EMPTY)
                                    if (!protected) ask(FolderAction.DELETE)
                                }
                            }
                        }
                    )
                    if (dropHere?.second == true) {
                        HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.primary, thickness = 2.dp)
                    }
                }
            }
        }
    }

    if (managingFavorites) {
        AlertDialog(onDismissRequest = { managingFavorites = false },
            title = { Text(tr("즐겨찾기 관리")) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    if (favorites.isEmpty()) item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(tr("즐겨찾기가 없습니다."))
                            Text(tr("폴더 옵션에서 즐겨찾기에 추가할 수 있습니다."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    itemsIndexed(favorites) { index, favorite ->
                        val owner = accounts.find { it.id == favorite.str("accountId") }
                        val path = favorite.str("path")
                        val folderRow = mail.folders[favorite.str("accountId")].orEmpty()
                            .firstOrNull { it.str("path") == path }
                        val title = favorite.str("label").ifBlank {
                            inboxFolderDisplayName(folderRow, owner ?: account, path)
                        }
                        fun move(to: Int) = changeFavorites(favorites.toMutableList().also { it.add(to, it.removeAt(index)) })
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium)
                            Text(tr("{1} · {2}", owner?.str("email_address") ?: tr("사용할 수 없는 계정"), path),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                BarIcon(Icons.Outlined.ArrowUpward, tr("{1} 위로 이동", title), enabled && index > 0) { move(index - 1) }
                                BarIcon(Icons.Outlined.ArrowDownward, tr("{1} 아래로 이동", title), enabled && index < favorites.lastIndex) {
                                    move(index + 1)
                                }
                                BarIcon(Icons.Outlined.BookmarkRemove, tr("{1} 즐겨찾기 해제", title), enabled) {
                                    changeFavorites(favorites - favorite)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = { TextButton({ managingFavorites = false }) { Text(tr("완료")) } })
    }

    if (managingHidden) {
        val hiddenPaths = inboxPrefPaths(mail.prefs, "hiddenFolders", id)
            .filter { path -> rows.any { it.str("path") == path } }
        AlertDialog(
            onDismissRequest = { managingHidden = false },
            title = { Text(tr("숨긴 폴더")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hiddenPaths.isEmpty()) Text(tr("숨긴 폴더가 없습니다."))
                    hiddenPaths.forEach { path ->
                        val row = rows.firstOrNull { it.str("path") == path }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (row != null) display(row) else path, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(path, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton({
                                changePaths("hiddenFolders", hidden - path)
                            }, enabled = enabled) { Text(tr("폴더 표시")) }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ managingHidden = false }) { Text(tr("닫기")) } }
        )
    }

    if (managingOrder) {
        val savedOrder = inboxPrefPaths(mail.prefs, "folderOrder", id)
        AlertDialog(
            onDismissRequest = { managingOrder = false },
            title = { Text(tr("폴더 순서")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ordered.forEach { folder ->
                        val path = folder.str("path")
                        val up = inboxMoveFolderBy(rows, savedOrder, path, -1)
                        val down = inboxMoveFolderBy(rows, savedOrder, path, 1)
                        val title = display(folder)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (title != path) Text(path, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            BarIcon(Icons.Outlined.ArrowUpward, tr("{1} 위로 이동", title), enabled && up != null) {
                                up?.let { changePaths("folderOrder", it) }
                            }
                            BarIcon(Icons.Outlined.ArrowDownward, tr("{1} 아래로 이동", title), enabled && down != null) {
                                down?.let { changePaths("folderOrder", it) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ managingOrder = false }) { Text(tr("닫기")) } }
        )
    }

    choosing?.let { kind ->
        val choices = ordered.filter { folder ->
            when (kind) {
                FolderAction.RENAME, FolderAction.DELETE -> !protectedFolder(folder, account)
                else -> true
            }
        }
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text(tr("폴더를 선택하세요…")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(kind.title, style = MaterialTheme.typography.titleSmall)
                    if (choices.isEmpty()) Text(tr("선택할 폴더가 없습니다."))
                    choices.forEach { folder ->
                        val title = display(folder)
                        TextButton({
                            selected = folder
                            choosing = null
                            action = kind
                        }, Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
                                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val path = folder.str("path")
                                if (title != path) Text(path, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ choosing = null }) { Text(tr("닫기")) } }
        )
    }

    action?.let { kind ->
        val folder = selected
        val path = folder?.str("path").orEmpty()
        val delimiter = folder?.str("delimiter").orEmpty().ifBlank { "/" }
        val favorite = favorites.find { it.str("accountId") == id && it.str("path") == path }
        val original = when (kind) {
            FolderAction.RENAME -> path.substringAfterLast(delimiter)
            FolderAction.LABEL -> favorite?.str("label").orEmpty()
            else -> ""
        }
        var value by remember(kind, path) { mutableStateOf(original) }
        val danger = kind == FolderAction.DELETE || kind == FolderAction.EMPTY
        val noInput = danger || kind == FolderAction.READ
        AlertDialog(onDismissRequest = { action = null },
            title = { Text(kind.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(account.str("email_address"))
                    if (path.isNotEmpty()) Text(path, style = MaterialTheme.typography.titleMedium)
                    if (danger) Text(tr("메일 서버에서도 {1} 영구 삭제됩니다. 되돌릴 수 없습니다.",
                        if (kind == FolderAction.EMPTY) tr("이 폴더의 모든 메일이") else tr("폴더와 그 안의 메일이")),
                        color = MaterialTheme.colorScheme.error)
                    else if (kind == FolderAction.READ) Text(tr("이 폴더의 모든 메일을 읽음으로 표시할까요?"))
                    else DirectoryField(if (kind == FolderAction.LABEL) tr("즐겨찾기 이름") else tr("폴더 이름"), value, true) { value = it }
                }
            },
            confirmButton = {
                TextButton({
                    action = null
                    if (kind == FolderAction.LABEL) {
                        changeFavorites(favorites.map { if (it == favorite) it.with("label", value.trim().ifBlank { null }) else it })
                    } else commit {
                        val data = json("accountId" to id)
                        val route = when (kind) {
                            FolderAction.ADD_CHILD, FolderAction.CREATE -> {
                                data.put("name", value.trim())
                                if (path.isNotBlank()) data.put("parentPath", path)
                                "/mail/folders"
                            }
                            FolderAction.READ -> { data.put("folder", path); "/mail/mark-all-read" }
                            FolderAction.RENAME -> { data.put("oldPath", path).put("newName", value.trim()); "/mail/folders/rename" }
                            FolderAction.EMPTY -> { data.put("path", path); "/mail/folders/empty" }
                            FolderAction.DELETE -> { data.put("path", path); "/mail/folders/delete" }
                            FolderAction.LABEL -> error(tr("잘못된 요청입니다."))
                        }
                        val result = mail.api.request("POST", route, data) as JSONObject
                        if (kind == FolderAction.RENAME || kind == FolderAction.DELETE) {
                            val target = if (kind == FolderAction.RENAME) result.getString("newPath") else null
                            val patch = renamedFolderPrefs(mail.prefs, id, path, target, delimiter)
                            if (patch.length() > 0) mail.savePrefs(patch)
                            val current = mail.query.folder
                            if (mail.query.account == id && (current == path || current.startsWith(path + delimiter))) {
                                mail.navigate(MailQuery(id, target?.plus(current.removePrefix(path)) ?: "INBOX"))
                            }
                        }
                        if (kind == FolderAction.EMPTY) tr("폴더 비우기를 요청했습니다.") else tr("{1} 완료", kind.title)
                    }
                }, enabled = enabled && (noInput || (value.trim() != original && (kind == FolderAction.LABEL || value.isNotBlank())))) {
                    Text(if (danger) tr("영구 삭제") else tr("확인"), color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }, dismissButton = { TextButton({ action = null }) { Text(tr("취소")) } })
    }
}
