package dev.mailflow.m3

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.IntOffset
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun SidebarContextPopup(
    anchor: IntOffset?, onDismiss: () -> Unit, content: @Composable () -> Unit
) {
    if (anchor == null) return
    // Sidebar.jsx anchors to the press point at every width.
    RowMenuPanel(anchor, mobile = false, onBack = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            content()
        }
    }
}

// Sidebar folder context menu (web Sidebar.jsx buildFolderMenuItems): every action keeps the
// accountId and folder path it was opened for, even if the current view or account changes.
// Destructive or bulk server changes require an explicit confirmation dialog.
@Composable
internal fun InboxFolderContextMenu(
    mail: Mailbox,
    account: JSONObject,
    folder: JSONObject,
    path: String,
    title: String,
    anchor: IntOffset?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onFavoriteRename: (() -> Unit)? = null
) {
    val id = account.id
    val scope = rememberCoroutineScope()
    val delimiter = folder.str("delimiter").ifBlank { "/" }
    val rawFavorites = mail.prefs.optJSONArray("favoriteFolders")?.objects().orEmpty()
    val favorite = rawFavorites.firstOrNull { it.str("accountId") == id && it.str("path") == path }
    val hiddenPaths = inboxPrefPaths(mail.prefs, "hiddenFolders", id)
    val hidden = path in hiddenPaths
    val isProtected = protectedFolder(folder, account)
    var dialog by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var original by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    fun saveHidden(next: List<String>) {
        val all = mail.prefs.optJSONObject("hiddenFolders") ?: JSONObject()
        mail.savePrefs(json("hiddenFolders" to all.with(id, JSONArray(next))))
    }

    fun openDialog(kind: String, initial: String) {
        error = ""
        input = initial
        original = initial
        dialog = kind
    }

    fun execute(block: suspend () -> Pair<String, () -> Unit>) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val (message, apply) = block()
                dialog = ""
                apply()
                mail.getFolders(id)
                mail.refresh()
                if (message.isNotBlank()) mail.show(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
    }

    Box(modifier) {
        SidebarContextPopup(anchor, onDismiss = onDismiss) {
            Text(title, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.titleSmall)
            Text(account.str("email_address"), Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            @Composable fun option(label: String, icon: ImageVector, enabled: Boolean = true, danger: Boolean = false, action: () -> Unit) {
                DropdownMenuItem(
                    text = {
                        Text(label, color = if (danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
                    },
                    leadingIcon = {
                        Icon(icon, null, tint = if (danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
                    },
                    enabled = enabled && !busy,
                    onClick = {
                        onDismiss()
                        action()
                    }
                )
            }
            option(tr("모두 읽음으로 표시"), Icons.Outlined.TaskAlt) { openDialog("read", "") }
            if (!mail.api.demo) option(tr("동기화"), Icons.Outlined.Sync) {
                busy = true
                scope.launch {
                    try {
                        mail.api.request("POST", "/mail/sync-folder", json("accountId" to id, "folder" to path))
                        mail.show(tr("폴더 동기화를 요청했습니다."))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        mail.show(e.userMessage())
                    } finally {
                        busy = false
                    }
                }
            }
            HorizontalDivider()
            if (favorite == null) option(tr("즐겨찾기 추가"), Icons.Outlined.StarOutline, enabled = !mail.updatingPrefs) {
                mail.editSidebarFavorites { sidebarToggleFavorite(it, id, path, true) }
            } else {
                option(tr("즐겨찾기 해제"), Icons.Outlined.Star, enabled = !mail.updatingPrefs) {
                    mail.editSidebarFavorites { sidebarToggleFavorite(it, id, path, false) }
                }
                option(tr("즐겨찾기 이름 변경"), Icons.Outlined.Edit, enabled = !mail.updatingPrefs) {
                    if (onFavoriteRename != null) onFavoriteRename()
                    else openDialog("label", favorite.str("label").ifBlank { title })
                }
            }
            HorizontalDivider()
            option(tr("폴더 이름 변경"), Icons.Outlined.Edit, enabled = !isProtected) {
                val initial = folder.str("name").ifBlank {
                    path.substringAfterLast(delimiter).ifBlank { path }
                }
                openDialog("rename", initial)
            }
            option(tr("하위 폴더 만들기"), Icons.Outlined.Folder) { openDialog("child", "") }
            HorizontalDivider()
            option(if (hidden) tr("폴더 표시") else tr("폴더 숨기기"),
                if (hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff) {
                val latest = inboxPrefPaths(mail.prefs, "hiddenFolders", id)
                saveHidden(if (hidden) latest - path else (latest + path).distinct())
            }
            HorizontalDivider()
            option(tr("폴더 비우기"), Icons.Outlined.Delete, danger = true) { openDialog("empty", "") }
            option(tr("폴더 삭제"), Icons.Outlined.Delete, enabled = !isProtected, danger = true) { openDialog("delete", "") }
        }

        if (dialog.isNotEmpty()) {
            val dialogTitle = when (dialog) {
                "read" -> tr("모두 읽음으로 표시")
                "label" -> tr("즐겨찾기 이름 변경")
                "rename" -> tr("폴더 이름 변경")
                "child" -> tr("하위 폴더 만들기")
                "empty" -> tr("폴더 비우기")
                else -> tr("폴더 삭제")
            }
            val danger = dialog == "empty" || dialog == "delete"
            val confirmEnabled = !busy && when (dialog) {
                "read", "empty", "delete" -> true
                "label" -> input.trim() != original
                else -> input.isNotBlank() && input.trim() != original
            }
            fun submit() {
                if (busy || !confirmEnabled) return
                when (dialog) {
                    "read" -> execute {
                        mail.api.request("POST", "/mail/mark-all-read", json("accountId" to id, "folder" to path))
                        tr("{1} 완료", tr("모두 읽음으로 표시")) to {}
                    }
                    "label" -> {
                        val key = inboxFavoriteKey(json("accountId" to id, "path" to path))
                        mail.editSidebarFavorites { all ->
                            all.map { if (inboxFavoriteKey(it) == key) inboxFavoriteWithLabel(it, input) else it }
                        }
                        dialog = ""
                        error = ""
                    }
                    "rename" -> {
                        val oldPath = path
                        val newName = input.trim()
                        execute {
                            val result = mail.api.request(
                                "POST", "/mail/folders/rename",
                                json("accountId" to id, "oldPath" to oldPath, "newName" to newName)
                            ) as JSONObject
                            val target = result.str("newPath")
                            val patch = renamedFolderPrefs(mail.prefs, id, oldPath, target, delimiter)
                            if (patch.length() > 0) mail.savePrefs(patch)
                            val current = mail.query.folder
                            if (mail.query.account == id &&
                                (current == oldPath || current.startsWith(oldPath + delimiter))) {
                                mail.navigate(MailQuery(id, target + current.removePrefix(oldPath)))
                            }
                            tr("{1} 완료", tr("폴더 이름 변경")) to {}
                        }
                    }
                    "child" -> {
                        val name = input.trim()
                        execute {
                            mail.api.request(
                                "POST", "/mail/folders",
                                json("accountId" to id, "name" to name, "parentPath" to path)
                            )
                            tr("{1} 완료", tr("하위 폴더 만들기")) to {}
                        }
                    }
                    "empty" -> execute {
                        mail.api.request("POST", "/mail/folders/empty", json("accountId" to id, "path" to path))
                        tr("폴더 비우기를 요청했습니다.") to {}
                    }
                    "delete" -> execute {
                        mail.api.request("POST", "/mail/folders/delete", json("accountId" to id, "path" to path))
                        val patch = renamedFolderPrefs(mail.prefs, id, path, null, delimiter)
                        if (patch.length() > 0) mail.savePrefs(patch)
                        val current = mail.query.folder
                        if (mail.query.account == id &&
                            (current == path || current.startsWith(path + delimiter))) {
                            mail.navigate(MailQuery(id, "INBOX"))
                        }
                        tr("{1} 완료", tr("폴더 삭제")) to {}
                    }
                }
            }
            if (dialog == "rename" || dialog == "child" || dialog == "label") {
                SidebarFolderField(
                    mail, dialogTitle, input, { input = it }, busy, error,
                    confirmEnabled && !mail.updatingPrefs,
                    onCancel = { dialog = ""; error = "" }, onConfirm = ::submit
                )
            } else AlertDialog(
                onDismissRequest = { if (!busy) { dialog = ""; error = "" } },
                title = { Text(dialogTitle) },
                text = {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(account.str("email_address"))
                        if (path.isNotBlank()) Text(path, style = MaterialTheme.typography.titleMedium)
                        when (dialog) {
                            "read" -> Text(tr("이 폴더의 모든 메일을 읽음으로 표시할까요?"))
                            "empty", "delete" -> Text(
                                tr(
                                    "메일 서버에서도 {1} 영구 삭제됩니다. 되돌릴 수 없습니다.",
                                    if (dialog == "empty") tr("이 폴더의 모든 메일이") else tr("폴더와 그 안의 메일이")
                                ),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    }
                },
                confirmButton = {
                    TextButton(onClick = ::submit, enabled = confirmEnabled) {
                        Text(
                            if (danger) tr("영구 삭제") else tr("확인"),
                            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }
                },
                dismissButton = {
                    TextButton({ if (!busy) { dialog = ""; error = "" } }, enabled = !busy) { Text(tr("취소")) }
                }
            )
        }
    }
}
