package dev.mailflow.m3

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatColorText
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.StrikethroughS
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64

@Composable
internal fun AccountSignature(value: String, enabled: Boolean, update: (String) -> Unit) {
    var source by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr("서명"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        TextButton(
            { source = !source }, enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = if (source) tr("서식 편집") else tr("HTML 원본")
            }
        ) { Text(if (source) tr("서식 편집") else tr("HTML 원본")) }
    }
    if (!source) {
        // Leave existing HTML untouched until the user actually edits the signature.
        val initial = remember { runCatching { MailDocument.fromHtml(value) }.getOrNull() }
        if (initial != null) {
            var document by remember { mutableStateOf(initial) }
            val cursor = remember { ComposeCursor() }
            val change: (MailDocument) -> Unit = { next ->
                document = next
                update(next.toHtml())
            }
            if (document.simplified) Text(tr("지원되지 않는 서식은 편집 시 바뀔 수 있습니다. 원래 구조를 유지하려면 HTML 원본을 수정하세요."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OutlinedCard(Modifier.fillMaxWidth()) {
                RichField(document, cursor, enabled, change)
                SignatureToolbar(document, cursor, enabled, change)
            }
            return
        }
    }
    OutlinedTextField(value, update, Modifier.fillMaxWidth(), enabled = enabled, minLines = 4, maxLines = 16,
        label = { Text(tr("서명 HTML")) })
}

@Composable
private fun SignatureToolbar(
    document: MailDocument, cursor: ComposeCursor, enabled: Boolean, onChange: (MailDocument) -> Unit
) {
    fun change(value: MailDocument) {
        cursor.record(document)
        onChange(value)
    }
    var savedRange by remember { mutableStateOf<TextRange?>(null) }
    val range = savedRange ?: cursor.selection
    val start = range.min.coerceAtMost(document.text.length)
    val end = range.max.coerceAtMost(document.text.length)
    fun release() {
        cursor.selection = TextRange(start, end)
        savedRange = null
    }
    val active = cursor.typing ?: document.active(start, end)
    var colorDialog by remember { mutableStateOf(false) }
    var colorHex by remember { mutableStateOf("#000000") }
    var linkDialog by remember { mutableStateOf<String?>(null) }
    var imageDialog by remember { mutableStateOf<String?>(null) }
    var imageError by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    val latestDocument by rememberUpdatedState(document)
    val latestChange by rememberUpdatedState(::change)
    val canChange by rememberUpdatedState(enabled)
    val latestRange by rememberUpdatedState(TextRange(start, end))
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val point = latestRange
        savedRange = null
        if (uri == null || !canChange) return@rememberLauncherForActivityResult
        scope.launch {
            loading = true
            imageError = ""
            try {
                val image = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    val mime = resolver.getType(uri)
                    val data = ByteArrayOutputStream()
                    checkNotNull(resolver.openInputStream(uri)).use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            require(data.size() + size <= SIGNATURE_IMAGE_MAX_BYTES) {
                                tr("이미지는 300KB 이하여야 합니다. 더 큰 이미지에는 외부 URL을 사용하세요.")
                            }
                            data.write(buffer, 0, size)
                        }
                    }
                    val bytes = data.toByteArray()
                    require(signatureImageAllowed(bytes.size, mime)) {
                        tr("지원하지 않는 이미지 형식입니다. 300KB 이하의 PNG, JPEG, WebP, GIF 이미지를 선택하세요.")
                    }
                    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
                    require(info.outWidth in 1..32768 && info.outHeight in 1..32768 &&
                        info.outMimeType in setOf("image/png", "image/jpeg", "image/webp", "image/gif")) {
                        tr("유효한 이미지가 아닙니다.")
                    }
                    val src = "data:${info.outMimeType};base64,${Base64.getEncoder().encodeToString(bytes)}"
                    MailDocument.image(src, width = 800.takeIf { info.outWidth > it })
                }
                if (canChange) {
                    if (latestDocument == document) cursor.selection = point
                    latestChange(cursor.insert(latestDocument, image))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { imageError = e.userMessage() }
            finally { loading = false }
        }
    }
    @Composable fun toggle(kind: Format, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String) {
        val selected = kind in active
        IconToggleButton(selected, {
            if (start == end) cursor.typing = if (selected) active - kind else active + kind
            else change(document.toggle(kind, start, end))
        }, enabled = enabled) { Icon(icon, label) }
    }
    Column(Modifier.fillMaxWidth()) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (imageError.isNotBlank()) Text(imageError, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            toggle(Format.BOLD, Icons.Outlined.FormatBold, tr("굵게"))
            toggle(Format.ITALIC, Icons.Outlined.FormatItalic, tr("기울임"))
            toggle(Format.UNDERLINE, Icons.Outlined.FormatUnderlined, tr("밑줄"))
            toggle(Format.STRIKE, Icons.Outlined.StrikethroughS, tr("취소선"))
            IconToggleButton(false, {
                savedRange = cursor.selection
                colorHex = "#000000"
                colorDialog = true
            }, enabled = enabled) { Icon(Icons.Outlined.FormatColorText, tr("텍스트 색상")) }
            IconToggleButton(false, {
                savedRange = cursor.selection
                linkDialog = document.marks.find { it.kind == Format.LINK && start in it.start..it.end }?.value ?: "https://"
            }, enabled = enabled) { Icon(Icons.Outlined.Link, tr("링크 삽입")) }
            IconToggleButton(false, {
                savedRange = cursor.selection
                imageDialog = "https://"
            }, enabled = enabled) { Icon(Icons.Outlined.Image, tr("URL의 이미지")) }
            IconToggleButton(false, {
                savedRange = cursor.selection
                picker.launch("image/*")
            }, enabled = enabled && !loading) { Icon(Icons.Outlined.Upload, tr("이미지 업로드(최대 300KB)")) }
        }
    }
    if (colorDialog) {
        val valid = colorHex.matches(Regex("#[a-fA-F0-9]{6}"))
        AlertDialog(
            onDismissRequest = { colorDialog = false; savedRange = null },
            title = { Text(tr("텍스트 색상")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (hex in listOf("#000000", "#1565C0", "#00838F", "#2E7D32", "#EF6C00", "#C62828", "#6A1B9A", "#757575")) {
                            FilterChip(hex.equals(colorHex, true), { colorHex = hex }, { Text(hex) })
                        }
                    }
                    OutlinedTextField(colorHex, { colorHex = it.take(7) }, singleLine = true,
                        label = { Text(tr("색상 코드 (#RRGGBB)")) }, isError = !valid)
                }
            },
            confirmButton = {
                TextButton({
                    val a: Int
                    val b: Int
                    if (start == end) {
                        val lineStart = document.text.lastIndexOf('\n', (start - 1).coerceAtLeast(0)).let {
                            if (start == 0) 0 else it + 1
                        }
                        val lineEnd = document.text.indexOf('\n', maxOf(start, end - 1).coerceAtLeast(0))
                            .let { if (it < 0) document.text.length else it }
                        a = lineStart.coerceAtLeast(0)
                        b = lineEnd.coerceAtLeast(a)
                    } else { a = start; b = end }
                    release()
                    change(document.toggle(Format.COLOR, a, b, colorHex.lowercase()))
                    colorDialog = false
                }, enabled = valid) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ colorDialog = false; savedRange = null }) { Text(tr("취소")) } }
        )
    }
    linkDialog?.let { initial ->
        var link by remember(initial) { mutableStateOf(initial) }
        val existing = document.marks.find { it.kind == Format.LINK && it.start <= start && end <= it.end }
        val first = if (existing != null && start == end) existing.start else start
        val last = if (existing != null && start == end) existing.end else end
        val normalizedLink = normalizeMailLink(link)
        AlertDialog(
            onDismissRequest = { linkDialog = null; savedRange = null },
            title = { Text(tr("링크")) },
            text = {
                Column {
                    OutlinedTextField(link, { link = it }, singleLine = true, label = { Text(tr("링크 주소")) })
                    if (existing != null) TextButton({
                        release()
                        change(document.toggle(Format.LINK, first, last))
                        linkDialog = null
                    }) { Text(tr("링크 삭제")) }
                }
            },
            confirmButton = {
                TextButton({
                    val target = normalizeMailLink(link) ?: return@TextButton
                    release()
                    if (first == last) {
                        change(cursor.insert(document, MailDocument(target, listOf(Mark(0, target.length, Format.LINK, target)))))
                    } else change(document.toggle(Format.LINK, first, last, target))
                    linkDialog = null
                }, enabled = normalizedLink != null) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ linkDialog = null; savedRange = null }) { Text(tr("취소")) } }
        )
    }
    imageDialog?.let { initial ->
        var url by remember(initial) { mutableStateOf(initial) }
        val valid = url.startsWith("https://", true) && safeMailLink(url)
        AlertDialog(
            onDismissRequest = { imageDialog = null; savedRange = null },
            title = { Text(tr("URL의 이미지")) },
            text = {
                Column {
                    OutlinedTextField(url, { url = it }, singleLine = true, label = { Text(tr("이미지 URL:")) }, isError = url.isNotBlank() && !valid)
                    Text(tr("이미지는 HTTPS 주소여야 합니다."), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton({
                    release()
                    change(cursor.insert(document, MailDocument.image(url)))
                    imageDialog = null
                }, enabled = valid) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ imageDialog = null; savedRange = null }) { Text(tr("취소")) } }
        )
    }
}

@Composable
internal fun AliasList(api: MailApi, account: JSONObject, back: () -> Unit, onChanged: () -> Unit) {
    val base = "/accounts/${encode(account.id)}/aliases"
    var items by remember { mutableStateOf(account.optJSONArray("aliases")?.objects().orEmpty()) }
    var editing by retain(account) { mutableStateOf<JSONObject?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(refresh) {
        error = ""
        try { items = (api.request("GET", base) as JSONArray).objects() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    editing?.let { alias ->
        val id = alias.id
        val path = "$base/${encode(id)}"
        val initial = remember(alias) { MailAlias(alias) }
        var form by retain(alias) { mutableStateOf(initial) }
        DirectoryEditor(
            title = if (id.isEmpty()) tr("발신 별칭 추가") else tr("발신 별칭 수정"),
            dirty = initial != form, close = { editing = null },
            onChanged = { editing = null; refresh++; onChanged() },
            save = {
                if (id.isEmpty()) api.request("POST", base, form.payload())
                else api.request("PUT", path, form.payload())
            },
            delete = if (id.isEmpty()) null else suspend { api.request("DELETE", path); Unit },
            deleteLabel = tr("발신 별칭 삭제"),
            deleteDetail = tr("{1} 주소를 이 계정의 발신 목록에서 삭제할까요?", initial.email)
        ) { enabled ->
            DirectoryField(tr("이름"), form.name, enabled) { form = form.copy(name = it) }
            DirectoryField(tr("이메일 주소"), form.email, enabled, keyboard = KeyboardType.Email) { form = form.copy(email = it) }
            DirectoryField(tr("답장 주소 (선택)"), form.reply, enabled, keyboard = KeyboardType.Email) { form = form.copy(reply = it) }
            AccountSignature(form.signature, enabled) { form = form.copy(signature = it) }
        }
        return
    }
    Scaffold(topBar = { DirectoryBar(tr("발신 별칭"), back) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { editing = JSONObject() }, icon = { Icon(Icons.Outlined.Add, null) },
                text = { Text(tr("별칭 추가")) })
        }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 100.dp)) {
            item {
                Text(tr("{1} 계정으로 메일을 보낼 때 사용할 다른 주소를 추가하세요.", account.str("email_address")),
                    Modifier.padding(20.dp), style = MaterialTheme.typography.bodyMedium)
                if (error.isNotEmpty()) {
                    Text(error, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
                    TextButton({ refresh++ }) { Text(tr("다시 시도")) }
                }
            }
            items(items, key = { it.id }) { alias ->
                ListItem(
                    content = { Text(alias.str("name")) },
                    supportingContent = {
                        Column {
                            Text(alias.str("email"))
                            if (alias.str("reply_to").isNotEmpty()) Text(tr("답장 주소  {1}", alias.str("reply_to")))
                        }
                    },
                    leadingContent = { Icon(Icons.Outlined.AlternateEmail, null) },
                    trailingContent = { Icon(Icons.Outlined.Edit, tr("별칭 수정")) },
                    onClick = { editing = alias }
                )
            }
        }
    }
}

internal val folderRoles get() = linkedMapOf(
    "sent" to tr("보낸편지함"), "drafts" to tr("임시보관함"), "trash" to tr("휴지통"), "spam" to tr("스팸함"), "archive" to tr("보관함")
)

internal fun folderMappingPatch(account: JSONObject, roles: Map<String, String>): JSONObject {
    val mapping = JSONObject(account.optJSONObject("folder_mappings")?.toString() ?: "{}")
    roles.forEach { (role, path) ->
        require(role in folderRoles)
        if (path.isBlank()) mapping.remove(role) else mapping.put(role, path)
    }
    return json("folder_mappings" to mapping)
}

@Composable
internal fun FolderMappingEditor(api: MailApi, account: JSONObject, back: () -> Unit, onChanged: () -> Unit) {
    val id = encode(account.id)
    val original = remember(account) { folderRoles.keys.associateWith { account.optJSONObject("folder_mappings")?.str(it).orEmpty() } }
    var roles by retain(account) { mutableStateOf(original) }
    var folders by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    LaunchedEffect(generation) {
        error = ""
        try {
            folders = (api.request("GET", "/accounts/$id/folders") as JSONArray).objects().filterNot { it.optBoolean("no_select") }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    DirectoryEditor(tr("기본 폴더 지정"), roles != original, back, onChanged, save = {
        api.request("PUT", "/accounts/$id", folderMappingPatch(account, roles))
    }) { enabled ->
        Text(account.str("email_address"), style = MaterialTheme.typography.titleSmall)
        Text(tr("자동 감지는 서버가 지정한 특수 폴더를 사용합니다."), style = MaterialTheme.typography.bodyMedium)
        if (error.isNotBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error)
            TextButton({ generation++ }) { Text(tr("다시 시도")) }
        } else if (folders == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else folderRoles.forEach { (role, title) ->
            val special = if (role == "spam") "junk" else role
            val auto = folders?.find { it.str("special_use").removePrefix("\\").equals(special, true) }?.str("path")
            val choices = linkedMapOf("" to if (auto == null) tr("자동 감지") else tr("자동 감지 · {1}", auto))
            for (folder in folders.orEmpty()) choices[folder.str("path")] = folder.str("path")
            DirectoryChoice(title, roles[role].orEmpty(), choices, enabled) { roles = roles + (role to it) }
        }
    }
}

@Composable
internal fun AccountRemoval(api: MailApi, account: JSONObject, dismiss: () -> Unit, removed: () -> Unit) {
    val id = encode(account.id)
    val scope = rememberCoroutineScope()
    var count by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val close = { if (!busy) dismiss() }
    suspend fun scheduledCount() = (api.request("GET", "/mail/scheduled/count?accountId=$id") as JSONObject).getInt("count")
    LaunchedEffect(attempt) {
        error = ""
        try { count = scheduledCount() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("계정을 삭제할까요?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(account.str("email_address"))
                Text(tr("MailFlow에서 이 계정과 동기화한 메일, 폴더, 발신 별칭이 사라집니다. 이메일 제공업체의 원본 메일은 유지됩니다."))
                when {
                    error.isNotEmpty() -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        if (count == null) TextButton({ attempt++ }) { Text(tr("다시 확인")) }
                    }
                    count == null || busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if ((count ?: 0) > 0) Text(tr("전송되지 않은 예약 메일 {1}개도 영구 삭제됩니다.", count),
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                if (busy) return@TextButton
                busy = true
                scope.launch {
                    try {
                        val latest = scheduledCount()
                        if (latest != count) {
                            count = latest
                            error = tr("예약 메일 수가 변경되었습니다. 다시 확인하세요.")
                        } else {
                            api.request("DELETE", "/accounts/$id")
                            removed()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.userMessage() }
                    finally { busy = false }
                }
            }, enabled = !busy && count != null) { Text(tr("계정 삭제"), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(close, enabled = !busy) { Text(tr("취소")) } }
    )
}
