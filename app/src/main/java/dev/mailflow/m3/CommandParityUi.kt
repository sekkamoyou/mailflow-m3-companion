package dev.mailflow.m3

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
private fun KeyBadgeBox(text: String) {
    Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(text, Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ShortcutKeyBadge(binding: String) {
    if (binding.isBlank()) {
        Text("—", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val tokens = binding.split('+').filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return
    val modifiers = tokens.dropLast(1).map {
        when (it.lowercase()) {
            "ctrl" -> "Ctrl"
            "shift" -> "Shift"
            "alt" -> "Alt"
            else -> it
        }
    }
    val bare = tokens.last()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        modifiers.forEach {
            KeyBadgeBox(it)
            Text("+", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (tokens.size == 1 && bare.length > 1 && bare.all { it.isLetter() }) {
            bare.forEachIndexed { index, char ->
                KeyBadgeBox(char.toString())
                if (index < bare.length - 1) {
                    Text("➔", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else KeyBadgeBox(if (bare.length == 1) bare.uppercase() else bare.replaceFirstChar { it.uppercase() })
    }
}

@Composable
internal fun CommandDialog(mail: Mailbox, run: (String) -> Unit) {
    when (mail.commandMode) {
        "help" -> ShortcutHelpDialog(mail) { mail.commandMode = "" }
        "edit" -> ShortcutSettingsDialog(mail) { mail.commandMode = "" }
        else -> PaletteDialog(mail, run)
    }
}

private data class PaletteEntry(
    val id: String, val label: String, val detail: String = "", val binding: String = "",
    val active: Boolean = false, val kind: String, val payload: String = "", val accountId: String = ""
)

@Composable
private fun PaletteDialog(mail: Mailbox, run: (String) -> Unit) {
    val overrides = mail.prefs.optJSONObject("shortcuts")
    var search by remember { mutableStateOf("") }
    var active by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    fun close() { mail.commandMode = "" }
    LaunchedEffect(Unit) {
        for (account in mail.accounts) {
            if (mail.folders[account.id] == null) {
                launch { runCatching { mail.fetchFolders(account.id) } }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val query = search.trim()
    val themeDefs = listOf("system" to tr("시스템"), "light" to tr("라이트"), "dark" to tr("다크"))
    val entries = buildList {
        commands.forEach { command ->
            add(PaletteEntry(id = "action:${command.name}", label = command.label,
                binding = command.binding(overrides), kind = "action", payload = command.name))
        }
        add(PaletteEntry(id = "themeOpen", label = tr("테마 열기"), kind = "themeOpen"))
        themeDefs.forEach { (key, label) ->
            add(PaletteEntry(id = "theme:$key", label = tr("{1} 테마로 전환", label),
                active = mail.appearance.theme == key, kind = "theme", payload = key))
        }
        mail.accounts.forEach { account ->
            val name = account.str("name").ifBlank { account.str("email_address") }
            add(PaletteEntry(id = "account:${account.id}", label = tr("{1} — 받은 편지함", name),
                kind = "account", payload = account.id))
        }
        if (query.isNotEmpty()) {
            paletteFolders(mail.accounts, mail.folders)
                .filter { it.path.uppercase() != "INBOX" && matchesPaletteQuery(it.search, query) }
                .take(50)
                .forEach { folder ->
                    add(PaletteEntry(
                        id = "folder:${folder.accountId}:${folder.path}",
                        label = tr("{1}(으)로 이동", folder.name),
                        detail = listOf(folder.where, folder.account).filter { it.isNotEmpty() }.joinToString(" · "),
                        kind = "folder", payload = folder.path, accountId = folder.accountId
                    ))
                }
        }
    }.filter { entry ->
        if (query.isEmpty()) true else when (entry.kind) {
            "folder" -> true
            "action" -> entry.label.contains(query, true) || entry.binding.contains(query, true)
            else -> entry.label.contains(query, true)
        }
    }
    val selectedIndex = active.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
    LaunchedEffect(search) { active = 0 }
    LaunchedEffect(selectedIndex, entries.size) {
        if (entries.isNotEmpty()) listState.animateScrollToItem(selectedIndex)
    }
    fun execute(entry: PaletteEntry?) {
        if (entry == null) return
        close()
        when (entry.kind) {
            "action" -> run(entry.payload)
            "themeOpen" -> mail.page = Page.SETTINGS
            "theme" -> {
                val controller = mail.appearanceController
                if (controller != null) controller.setTheme(entry.payload)
                else mail.savePrefs(mail.appearance.operation(mail.user.id, json("theme" to entry.payload)))
            }
            "account" -> {
                mail.getFolders(entry.payload)
                mail.navigate(MailQuery(entry.payload))
            }
            "folder" -> {
                mail.getFolders(entry.accountId)
                mail.navigate(MailQuery(entry.accountId, entry.payload))
            }
        }
    }
    fun key(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        if (native.action != AndroidKeyEvent.ACTION_DOWN) return false
        when (native.keyCode) {
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                if (entries.isNotEmpty()) active = (selectedIndex + 1).coerceAtMost(entries.lastIndex)
                return true
            }
            AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                if (entries.isNotEmpty()) active = (selectedIndex - 1).coerceAtLeast(0)
                return true
            }
            AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                execute(entries.getOrNull(selectedIndex))
                return true
            }
            AndroidKeyEvent.KEYCODE_ESCAPE -> {
                close()
                return true
            }
        }
        return false
    }
    AlertDialog(
        onDismissRequest = ::close,
        icon = { Icon(Icons.Outlined.Search, null) },
        title = { Text(tr("명령 검색")) },
        text = {
            Column {
                OutlinedTextField(
                    search, { search = it }, Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent(::key),
                    singleLine = true, label = { Text(tr("작업 및 폴더 검색…")) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { execute(entries.getOrNull(selectedIndex)) })
                )
                if (entries.isEmpty()) {
                    Text(tr("작업을 찾을 수 없습니다."), Modifier.fillMaxWidth().padding(vertical = 20.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else LazyColumn(Modifier.heightIn(max = 370.dp), state = listState) {
                    itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .background(
                                    if (index == selectedIndex) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                    MaterialTheme.shapes.small
                                )
                                .clickable { execute(entry) }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(entry.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                color = if (entry.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            if (entry.detail.isNotEmpty()) Text(entry.detail, Modifier.padding(start = 8.dp).widthIn(max = 140.dp),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (entry.binding.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                ShortcutKeyBadge(entry.binding)
                            }
                            if (entry.active) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(::close) { Text(tr("닫기")) } },
        dismissButton = {
            TextButton({ close(); mail.commandMode = "edit" }) { Text(tr("단축키 설정")) }
        }
    )
}

@Composable
private fun ShortcutHelpDialog(mail: Mailbox, close: () -> Unit) {
    val overrides = mail.prefs.optJSONObject("shortcuts")
    val visible = commands.filter { it.binding.isNotEmpty() || overrides?.has(it.name) == true }
    val groups = visible.groupBy { it.group.ifBlank { tr("탐색") } }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Outlined.Keyboard, null) },
        title = { Text(tr("키보드 단축키")) },
        text = {
            Column {
                LazyColumn(Modifier.heightIn(max = 440.dp)) {
                    groups.forEach { (group, list) ->
                        item(key = "help:$group") {
                            Text(group, Modifier.padding(top = 10.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        items(list, key = { it.name }) { command ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(command.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    ShortcutKeyBadge(command.binding(overrides))
                                }
                                if (command.description.isNotBlank()) Text(command.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Text(tr("설정 → 단축키에서 단축키를 맞춤 설정할 수 있습니다."),
                    Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
private fun ShortcutSettingsDialog(mail: Mailbox, close: () -> Unit) {
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MailCommand?>(null) }
    val overrides = mail.prefs.optJSONObject("shortcuts")
    val conflicts = shortcutConflicts(overrides)
    val chosen = editing
    if (chosen != null) {
        ShortcutRecorderDialog(mail, chosen, overrides) { editing = null }
        return
    }
    val query = search.trim()
    val visible = commands.filter {
        (it.binding.isNotEmpty() || overrides?.has(it.name) == true) &&
            (query.isEmpty() || it.label.contains(query, true) || it.binding(overrides).contains(query, true))
    }
    val groups = visible.groupBy { it.group.ifBlank { tr("탐색") } }
    fun saveOverride(name: String, value: Any?) {
        val keys = JSONObject(overrides?.toString() ?: "{}")
        if (value == null) keys.remove(name) else keys.put(name, value)
        mail.savePrefs(json("shortcuts" to keys))
    }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Outlined.Keyboard, null) },
        title = { Text(tr("단축키 설정")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("키 바인딩을 클릭하여 단축키를 다시 지정하세요. 입력을 취소하려면 Esc 키를 누르세요."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                conflicts.forEach { conflict ->
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text(
                            tr("{1} 키는 이미 {2}에 할당되어 재할당되었습니다.", conflict.key, shortcutCommandLabel(conflict.winner)),
                            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr("작업 또는 단축키 검색")) })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton({ mail.savePrefs(json("shortcuts" to JSONObject())) },
                        enabled = !mail.updatingPrefs && overrides != null && overrides.length() > 0) {
                        Text(tr("모두 기본값으로 재설정"))
                    }
                }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    groups.forEach { (group, list) ->
                        item(key = "group:$group") {
                            Text(group, Modifier.padding(top = 8.dp, bottom = 2.dp),
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        items(list, key = { it.name }) { command ->
                            val isOverridden = overrides?.has(command.name) == true
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { editing = command }
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(command.label, style = MaterialTheme.typography.bodyMedium)
                                    if (command.description.isNotBlank()) Text(command.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                ShortcutKeyBadge(command.binding(overrides))
                                if (isOverridden) IconButton({
                                    saveOverride(command.name, null)
                                }, enabled = !mail.updatingPrefs) {
                                    Icon(Icons.AutoMirrored.Outlined.Undo, tr("기본값으로 재설정"), Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
private fun ShortcutRecorderDialog(mail: Mailbox, command: MailCommand, overrides: JSONObject?, close: () -> Unit) {
    var error by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val current = command.binding(overrides)
    val overridden = overrides?.has(command.name) == true
    fun persist(value: Any?) {
        val keys = JSONObject(overrides?.toString() ?: "{}")
        if (value == null) keys.remove(command.name) else keys.put(command.name, value)
        mail.savePrefs(json("shortcuts" to keys))
        close()
    }
    fun accept(binding: String) {
        if (binding.equals("ctrl+k", true)) {
            error = tr("명령 검색에 쓰는 단축키입니다.")
            return
        }
        if (!validShortcutBinding(binding)) {
            error = tr("c, gi, ctrl+Enter 형식으로 입력하거나 비워 두면 단축키가 해제됩니다.")
            return
        }
        if (binding.equals(command.binding, true)) persist(null) else persist(binding)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(command.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (command.description.isNotBlank()) Text(command.description,
                    style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("현재 단축키"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ShortcutKeyBadge(current)
                }
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .focusRequester(focus).focusable()
                        .onPreviewKeyEvent { event ->
                            val native = event.nativeKeyEvent
                            if (native.action != AndroidKeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                            if (AndroidKeyEvent.isModifierKey(native.keyCode)) return@onPreviewKeyEvent true
                            if (native.keyCode == AndroidKeyEvent.KEYCODE_ESCAPE) {
                                close()
                                return@onPreviewKeyEvent true
                            }
                            val binding = native.shortcutBindingFromEvent()
                            if (binding != null) accept(binding)
                            true
                        }
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.medium)
                        .clickable { runCatching { focus.requestFocus() } }
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(tr("키를 누르세요…"), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ persist(null) }, enabled = overridden && !mail.updatingPrefs) {
                        Text(tr("기본값으로 재설정"))
                    }
                    TextButton({ persist(JSONObject.NULL) }, enabled = current.isNotEmpty() && !mail.updatingPrefs) {
                        Text(tr("단축키 삭제"))
                    }
                }
                Text(tr("입력을 취소하려면 Esc 키를 누르세요."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
internal fun LabelPickerDialog(mail: Mailbox, message: JSONObject, close: () -> Unit) {
    val account = mail.accounts.find { it.id == message.str("account_id") }
    val folders = account?.id?.let { mail.folders[it] }.orEmpty()
    var loaded by remember(account?.id) { mutableStateOf(account == null || mail.folders[account.id] != null) }
    var loadError by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var active by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    LaunchedEffect(account?.id) {
        if (!loaded && account != null) {
            try {
                mail.fetchFolders(account.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e.userMessage()
            } finally {
                loaded = true
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val options = remember(folders, account, message.str("folder")) {
        labelPickerOptions(folders, account, message.str("folder"))
    }
    val query = search.trim()
    val filtered = if (query.isEmpty()) options else options.filter {
        it.label.contains(query, true) || it.path.contains(query, true)
    }
    val selectedIndex = active.coerceIn(0, (filtered.size - 1).coerceAtLeast(0))
    LaunchedEffect(search) { active = 0 }
    LaunchedEffect(selectedIndex, filtered.size) {
        if (filtered.isNotEmpty()) listState.animateScrollToItem(selectedIndex)
    }
    fun choose(choice: LabelChoice?) {
        if (choice == null || busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                copyLabelChoice(mail.api, message, choice.path)
                mail.rememberFolder(message.str("account_id"), choice.path)
                mail.show(tr("메일을 복사했습니다."))
                close()
                mail.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
    }
    fun key(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        if (native.action != AndroidKeyEvent.ACTION_DOWN) return false
        val ctrl = native.isCtrlPressed && !native.isShiftPressed && !native.isAltPressed
        val direction = when (native.keyCode) {
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> 1
            AndroidKeyEvent.KEYCODE_DPAD_UP -> -1
            AndroidKeyEvent.KEYCODE_N, AndroidKeyEvent.KEYCODE_J -> if (ctrl) 1 else 0
            AndroidKeyEvent.KEYCODE_P, AndroidKeyEvent.KEYCODE_K -> if (ctrl) -1 else 0
            else -> 0
        }
        if (direction != 0) {
            if (filtered.isNotEmpty()) active = (selectedIndex + direction).coerceIn(0, filtered.lastIndex)
            return true
        }
        return when (native.keyCode) {
            AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                choose(filtered.getOrNull(selectedIndex))
                true
            }
            AndroidKeyEvent.KEYCODE_ESCAPE -> {
                if (!busy) close()
                true
            }
            else -> false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        icon = { Icon(Icons.AutoMirrored.Outlined.Label, null) },
        title = { Text(tr("폴더에 복사")) },
        text = {
            Column {
                OutlinedTextField(
                    search, { search = it }, Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent(::key),
                    singleLine = true, label = { Text(tr("폴더 검색")) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { choose(filtered.getOrNull(selectedIndex)) })
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                val messageText = error.ifBlank { loadError }
                if (messageText.isNotBlank()) Text(messageText, Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                when {
                    !loaded -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    filtered.isEmpty() -> Text(tr("선택할 폴더가 없습니다."), Modifier.padding(vertical = 16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp), state = listState) {
                        itemsIndexed(filtered, key = { _, choice -> choice.path }) { index, choice ->
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .background(
                                        if (index == selectedIndex) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                        MaterialTheme.shapes.small
                                    )
                                    .clickable(enabled = !busy) { choose(choice) }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.Folder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Column(Modifier.padding(start = 12.dp)) {
                                    Text(choice.label, style = MaterialTheme.typography.bodyMedium)
                                    if (choice.label != choice.path) Text(choice.path,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close, enabled = !busy) { Text(tr("닫기")) } }
    )
}

@Composable
internal fun WindowActionConfirm(
    mail: Mailbox, window: ReadingWindow, rows: List<JSONObject>, action: String, close: () -> Unit
) {
    val first = rows.first()
    val label = when (action) {
        "delete" -> tr("삭제")
        "ham" -> tr("스팸 해제")
        else -> tr("스팸 신고")
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("메일 {1}개를 {2}할까요?", rows.size, label)) },
        text = {
            Text(if (action == "delete") tr("휴지통에 있거나 휴지통이 없는 계정의 메일은 영구 삭제될 수 있습니다.")
            else first.subject)
        },
        confirmButton = {
            TextButton({
                mail.closeDetachedWindow(window)
                mail.change(rows, action)
                close()
            }) { Text(label) }
        },
        dismissButton = { TextButton(close) { Text(tr("취소")) } }
    )
}
