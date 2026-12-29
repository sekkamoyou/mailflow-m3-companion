package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap

internal const val TAG_NAME_MAX = 80
internal const val TAG_DEFAULT_COLOR = "#3B82F6"
internal const val TAG_DEFINITIONS_POLL_MS = 8_000L

internal val tagColorSwatches = listOf(
    "#6750A4" to "보라", "#0B57D0" to "파랑", "#00796B" to "청록", "#188038" to "초록",
    "#B06000" to "주황", "#B3261E" to "빨강", "#C2185B" to "분홍", "#5F6368" to "회색"
)

internal fun validTagName(value: String): Boolean {
    val trimmed = value.trim()
    return trimmed.isNotEmpty() && trimmed.length <= TAG_NAME_MAX && trimmed.none { it.isISOControl() }
}

internal fun validTagColor(value: String): Boolean = Regex("#[0-9a-fA-F]{6}").matches(value)

internal fun normalizeTagColor(value: String): String? {
    val raw = value.trim().let { if (it.startsWith("#")) it else "#$it" }
    return raw.takeIf(::validTagColor)
}

internal fun tagDefinitionPayload(name: String, color: String? = null): JSONObject? {
    if (!validTagName(name)) return null
    val payload = JSONObject().put("name", name.trim())
    if (!color.isNullOrBlank()) {
        val checked = normalizeTagColor(color) ?: return null
        payload.put("color", checked)
    }
    return payload
}

internal class TagRevisionState {
    var revision by mutableIntStateOf(0)
        private set
    fun bump() { revision++ }
}

private val tagStates = WeakHashMap<Mailbox, TagRevisionState>()
private val tagStatesLock = Any()

internal fun tagRevisionState(mail: Mailbox): TagRevisionState = synchronized(tagStatesLock) {
    tagStates.getOrPut(mail) { TagRevisionState() }
}

internal fun tagDefinitionsRevision(mail: Mailbox): Int = tagRevisionState(mail).revision

internal fun Mailbox.bumpTagDefinitions() = tagRevisionState(this).bump()

@Composable
private fun TagSwatch(color: String, size: Int = 12) {
    val parsed = normalizeTagColor(color)?.drop(1)?.toLongOrNull(16)
    val tint = if (parsed != null) Color(0xff000000L or parsed) else MaterialTheme.colorScheme.primary
    Box(Modifier.size(size.dp).background(tint, CircleShape))
}

@Composable
private fun TagSwatchChoices(selected: String, enabled: Boolean, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        tagColorSwatches.forEach { (hex, label) ->
            val color = Color(hex.drop(1).toLong(16) or 0xff000000L)
            IconToggleButton(checked = selected.equals(hex, true), enabled = enabled,
                onCheckedChange = { onSelect(hex) },
                modifier = Modifier.semantics { contentDescription = tr(label) }) {
                Box(Modifier.size(30.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                    if (selected.equals(hex, true)) Icon(Icons.Outlined.Check, null,
                        tint = if (color.luminance() > .5f) Color.Black else Color.White)
                }
            }
        }
    }
}

/**
 * Settings section for managing tag definitions without selecting any message (MA-092/093).
 * Mirrors the web `TagsSettings`: create/edit with name+color, delete with inline confirmation;
 * creating a tag never applies it to a message, and definitions refresh when other devices change
 * them (WS revision via [bumpTagDefinitions] + bounded poll fallback for MA-097).
 */
@Composable
internal fun SettingsTags(mail: Mailbox) {
    val scope = rememberCoroutineScope()
    var definitions by remember { mutableStateOf<List<JSONObject>?>(null) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var creating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf("") }
    val revision = tagDefinitionsRevision(mail)
    val enabled = !busy

    suspend fun load(showBusy: Boolean = false, quiet: Boolean = false) {
        if (showBusy) busy = true
        try {
            val result = (mail.api.request("GET", "/tags/definitions") as JSONArray).objects()
            definitions = result
            if (!quiet) error = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!quiet) error = e.userMessage()
        } finally {
            if (showBusy) busy = false
        }
    }

    LaunchedEffect(revision) { load(showBusy = definitions == null) }
    LaunchedEffect(mail) {
        while (true) {
            delay(TAG_DEFINITIONS_POLL_MS)
            load(quiet = true)
        }
    }

    fun run(action: suspend () -> Unit, fail: (String) -> Unit = { error = it }) {
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.userMessage())
            } finally {
                busy = false
            }
        }
    }

    val draft = editing
    if (creating || draft != null) {
        TagSettingsEditor(mail, draft, busy, formError,
            onBusy = { busy = it },
            onError = { formError = it },
            onCancel = { if (!busy) { creating = false; editing = null; formError = "" } },
            onSaved = { tag, created ->
                definitions = if (created) definitions.orEmpty() + tag
                    else definitions.orEmpty().map { if (it.id == tag.id) tag else it }
                creating = false
                editing = null
                formError = ""
                mail.bumpTagDefinitions()
                mail.refreshTags()
            },
            onDeleted = { id ->
                definitions = definitions.orEmpty().filterNot { it.id == id }
                creating = false
                editing = null
                formError = ""
                mail.bumpTagDefinitions()
                mail.refreshTags()
            })
        return
    }

    Column(Modifier.fillMaxWidth()) {
        ListItem(
            supportingContent = { Text(tr("태그는 MailFlow에만 저장되며 메일 서버에는 아무것도 기록되지 않습니다.")) }
        ) { Text(tr("태그")) }
        if (error.isNotBlank()) {
            Text(error, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        }
        if (definitions == null && error.isBlank()) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        if (error.isBlank() && definitions?.isEmpty() == true) {
            Text(tr("아직 정의된 태그가 없습니다. 설정에서 만들어 보세요."),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        definitions.orEmpty().forEach { tag ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TagSwatch(tag.str("color").ifBlank { TAG_DEFAULT_COLOR })
                Text(tag.str("name"), Modifier.weight(1f).padding(horizontal = 10.dp))
                IconButton(onClick = {
                    formError = ""
                    error = ""
                    editing = tag
                }, enabled = enabled) {
                    Icon(Icons.Outlined.Edit, tr("{1} 태그 수정", tag.str("name")))
                }
            }
        }
        TextButton(onClick = {
            formError = ""
            error = ""
            creating = true
        }, enabled = enabled && definitions != null, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(tr("태그 추가"))
        }
    }
}

@Composable
private fun TagSettingsEditor(
    mail: Mailbox,
    tag: JSONObject?,
    busy: Boolean,
    error: String,
    onBusy: (Boolean) -> Unit,
    onError: (String) -> Unit,
    onCancel: () -> Unit,
    onSaved: (JSONObject, Boolean) -> Unit,
    onDeleted: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var name by remember(tag?.str("id")) { mutableStateOf(tag?.str("name").orEmpty()) }
    var color by remember(tag?.str("id")) { mutableStateOf(normalizeTagColor(tag?.str("color").orEmpty()) ?: TAG_DEFAULT_COLOR) }
    var confirmDelete by remember(tag?.str("id")) { mutableStateOf(false) }
    val creating = tag == null
    val payload = tagDefinitionPayload(name, color)
    val canSubmit = !busy && payload != null
    val path = tag?.let { "/tags/definitions/${encode(it.id)}" }.orEmpty()

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (confirmDelete) tr("태그를 삭제할까요?") else if (creating) tr("태그 추가") else tr("태그 수정")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                if (confirmDelete) {
                    Text(tr("모든 메일에서 ‘{1}’ 태그가 사라집니다. 메일은 유지됩니다.", name))
                } else {
                    OutlinedTextField(name, { name = it.take(TAG_NAME_MAX) }, enabled = !busy,
                        singleLine = true, label = { Text(tr("이름")) })
                    Text(tr("색상"), style = MaterialTheme.typography.labelLarge)
                    TagSwatchChoices(color, !busy) { color = it }
                    OutlinedTextField(color, {
                        val input = it.removePrefix("#").take(6)
                        color = "#$input"
                    }, enabled = !busy, singleLine = true, isError = !validTagColor(color),
                        label = { Text(tr("색상")) })
                    if (!creating) TextButton(onClick = { confirmDelete = true }, enabled = !busy) {
                        Text(tr("태그 삭제"), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            if (confirmDelete) {
                TextButton(enabled = !busy, onClick = {
                    onBusy(true)
                    onError("")
                    scope.launch {
                        try {
                            mail.api.request("DELETE", path)
                            onDeleted(tag?.id.orEmpty())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onError(e.userMessage())
                        } finally {
                            onBusy(false)
                        }
                    }
                }) { Text(tr("삭제"), color = MaterialTheme.colorScheme.error) }
            } else {
                TextButton(enabled = canSubmit, onClick = {
                    val body = payload ?: return@TextButton
                    onBusy(true)
                    onError("")
                    scope.launch {
                        try {
                            if (creating) {
                                val created = mail.api.request("POST", "/tags/definitions", body) as JSONObject
                                onSaved(created, true)
                            } else {
                                val updated = mail.api.request("PATCH", path, body) as JSONObject
                                onSaved(updated, false)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onError(e.userMessage())
                        } finally {
                            onBusy(false)
                        }
                    }
                }) { Text(if (creating) tr("만들기") else tr("저장")) }
            }
        },
        dismissButton = {
            if (confirmDelete) {
                TextButton({ confirmDelete = false }, enabled = !busy) { Text(tr("취소")) }
            } else {
                TextButton(onCancel, enabled = !busy) { Text(tr("취소")) }
            }
        }
    )
}
