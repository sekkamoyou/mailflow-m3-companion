package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
private fun Dot(tag: JSONObject) {
    val color = normalizeTagColor(tag.str("color"))?.drop(1)?.toIntOrNull(16) ?: 0x6750a4
    Box(Modifier.size(9.dp).background(Color(color or 0xff000000.toInt()), CircleShape))
}

@Composable
fun TagLabels(tags: List<JSONObject>?, modifier: Modifier = Modifier) {
    if (tags.isNullOrEmpty()) return
    Row(modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        tags.forEach {
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dot(it)
                    Text(it.str("name"), Modifier.padding(start = 6.dp).widthIn(max = 160.dp), maxLines = 1,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
fun TagDialog(mail: Mailbox, messageId: String, close: () -> Unit) {
    var definitions by remember { mutableStateOf<List<JSONObject>?>(null) }
    var applied by remember { mutableStateOf(emptySet<String>()) }
    var name by remember { mutableStateOf("") }
    var newColor by remember { mutableStateOf(TAG_DEFAULT_COLOR) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var removing by remember { mutableStateOf(false) }
    var editedName by remember { mutableStateOf("") }
    var editedColor by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val revision = tagDefinitionsRevision(mail)
    var seenRevision by remember { mutableIntStateOf(revision) }
    val scope = rememberCoroutineScope()

    suspend fun fetch() {
        val labels = mail.api.request("GET", "/tags/messages?ids=${encode(messageId)}") as JSONObject
        applied = labels.optJSONArray(messageId)?.objects().orEmpty().map { it.str("tagId") }.toSet()
        definitions = (mail.api.request("GET", "/tags/definitions") as JSONArray).objects()
    }

    suspend fun apply(tag: JSONObject) {
        val enabled = tag.id !in applied
        mail.api.request("PUT", "/tags/messages/${encode(messageId)}/tags/${encode(tag.id)}", json("applied" to enabled))
        applied = if (enabled) applied + tag.id else applied - tag.id
        mail.refreshTags()
    }

    fun update(block: suspend () -> Unit) {
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }

    LaunchedEffect(messageId) { update { fetch() } }
    // Local mutations update the list directly and bump the revision for SettingsTags; only
    // external bumps (another device) trigger this reload.
    LaunchedEffect(revision) {
        if (revision == seenRevision) return@LaunchedEffect
        seenRevision = revision
        if (!busy) try { fetch() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }
    LaunchedEffect(messageId) {
        while (true) {
            delay(TAG_DEFINITIONS_POLL_MS)
            if (!busy) try { fetch() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }
    val selected = editing
    if (selected != null) {
        val path = "/tags/definitions/${encode(selected.id)}"
        fun leave() {
            if (busy) return
            if (removing) removing = false else editing = null
            error = ""
        }
        val payload = tagDefinitionPayload(editedName, editedColor)
        AlertDialog(onDismissRequest = ::leave,
            title = { Text(if (removing) tr("태그를 삭제할까요?") else tr("태그 수정")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    if (removing) Text(tr("모든 메일에서 ‘{1}’ 태그가 사라집니다. 메일은 유지됩니다.", selected.str("name")))
                    else {
                        OutlinedTextField(editedName, { editedName = it.take(TAG_NAME_MAX) }, enabled = !busy,
                            singleLine = true, label = { Text(tr("태그 이름")) })
                        FlowRow {
                            tagColorSwatches.forEach { (hex, label) ->
                                val color = Color(hex.drop(1).toInt(16) or 0xff000000.toInt())
                                IconToggleButton(checked = editedColor.equals(hex, true), enabled = !busy,
                                    onCheckedChange = { editedColor = hex },
                                    modifier = Modifier.semantics { contentDescription = tr(label) }) {
                                    Box(Modifier.size(32.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                                        if (editedColor.equals(hex, true)) Icon(Icons.Outlined.Check, null,
                                            tint = if (color.luminance() > .5f) Color.Black else Color.White)
                                    }
                                }
                            }
                        }
                        OutlinedTextField(editedColor, { editedColor = "#" + it.removePrefix("#").take(6) },
                            enabled = !busy, singleLine = true, isError = !validTagColor(editedColor),
                            label = { Text(tr("색상 코드")) })
                        TextButton({ removing = true }, enabled = !busy) {
                            Icon(Icons.Outlined.DeleteOutline, null, tint = MaterialTheme.colorScheme.error)
                            Text(tr("태그 삭제"), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({
                    update {
                        if (removing) {
                            mail.api.request("DELETE", path)
                            definitions = definitions.orEmpty().filterNot { it.id == selected.id }
                            applied = applied - selected.id
                            mail.bumpTagDefinitions()
                            mail.refreshTags()
                            removing = false
                            editing = null
                        } else {
                            val data = payload ?: error(tr("태그 이름과 색상을 확인하세요."))
                            val saved = mail.api.request("PATCH", path, data) as JSONObject
                            definitions = definitions.orEmpty().map { if (it.id == saved.id) saved else it }
                            mail.bumpTagDefinitions()
                            mail.refreshTags()
                            editing = null
                        }
                    }
                }, enabled = !busy && (removing || payload != null)) {
                    if (removing) Text(tr("삭제"), color = MaterialTheme.colorScheme.error) else Text(tr("저장"))
                }
            },
            dismissButton = { TextButton(::leave, enabled = !busy) { Text(tr("취소")) } })
        return
    }
    val createPayload = tagDefinitionPayload(name, newColor)
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(tr("태그 관리")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                val loaded = definitions
                if (loaded == null && error.isBlank()) {
                    Text(tr("태그를 불러오는 중…"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (loaded != null && loaded.isEmpty()) {
                    Text(tr("아직 정의된 태그가 없습니다. 설정에서 만들어 보세요."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                loaded.orEmpty().forEach { tag ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy) {
                        update { apply(tag) }
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Dot(tag)
                        Text(tag.str("name"), Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 1)
                        Checkbox(tag.id in applied, null)
                        IconButton({
                            editedName = tag.str("name")
                            editedColor = normalizeTagColor(tag.str("color")) ?: TAG_DEFAULT_COLOR
                            error = ""
                            editing = tag
                        }, enabled = !busy) { Icon(Icons.Outlined.Edit, tr("{1} 태그 수정", tag.str("name"))) }
                    }
                }
                FlowRow(Modifier.padding(top = 8.dp)) {
                    tagColorSwatches.forEach { (hex, label) ->
                        val color = Color(hex.drop(1).toInt(16) or 0xff000000.toInt())
                        IconToggleButton(checked = newColor.equals(hex, true), enabled = !busy,
                            onCheckedChange = { newColor = hex },
                            modifier = Modifier.semantics { contentDescription = tr(label) }) {
                            Box(Modifier.size(28.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                                if (newColor.equals(hex, true)) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp),
                                    tint = if (color.luminance() > .5f) Color.Black else Color.White)
                            }
                        }
                    }
                }
                OutlinedTextField(name, { name = it.take(TAG_NAME_MAX) }, label = { Text(tr("새 태그")) }, singleLine = true,
                    enabled = !busy, trailingIcon = {
                        IconButton({
                            val body = createPayload ?: return@IconButton
                            update {
                                val tag = mail.api.request("POST", "/tags/definitions", body) as JSONObject
                                definitions = definitions.orEmpty() + tag
                                name = ""
                                apply(tag)
                                mail.bumpTagDefinitions()
                            }
                        }, enabled = !busy && createPayload != null) { Icon(Icons.Outlined.Add, tr("태그 만들고 적용")) }
                    })
            }
        },
        confirmButton = { TextButton(close, enabled = !busy) { Text(tr("완료")) } }
    )
}
