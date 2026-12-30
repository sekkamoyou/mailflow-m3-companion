package dev.mailflow.m3

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap

internal data class Snippet(val id: String = "", val name: String = "", val subject: String = "", val content: MailDocument = MailDocument())
private val tokens get() = linkedMapOf(
    "date.date" to tr("날짜"), "date.longDate" to tr("긴 날짜"), "date.dateTime" to tr("날짜와 시간"), "date.month" to tr("월"),
    "contact.fullName" to tr("성명"), "contact.givenName" to tr("이름"), "contact.surname" to tr("성")
)
private val token = Regex("""\{\{\s*([\w.]+)\s*\}\}""")
private val nameVariables = setOf("contact.fullName", "contact.givenName", "contact.surname")
private val demos = WeakHashMap<MailApi, MutableList<JSONObject>>()

internal fun templateVariableToken(key: String) = "{{ $key }}"
internal fun hasNameTokens(text: String) = token.findAll(text).any { it.groupValues[1] in nameVariables }

private fun nameValues(contact: JSONObject?): Map<String, String> {
    val first = contact?.str("first_name").orEmpty()
    val last = contact?.str("last_name").orEmpty()
    return mapOf(
        "contact.givenName" to first,
        "contact.surname" to last,
        "contact.fullName" to contact?.str("display_name").orEmpty().ifBlank { "$first $last".trim() }
    )
}

private fun fillNames(text: String, values: Map<String, String>) =
    token.replace(text) { values[it.groupValues[1]]?.takeIf(String::isNotBlank) ?: it.value }

internal fun fillSnippet(template: JSONObject, contact: JSONObject?, now: LocalDateTime = LocalDateTime.now()): Snippet {
    val values = mapOf(
        "date.date" to now.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(AppLanguage.locale)),
        "date.longDate" to now.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(AppLanguage.locale)),
        "date.dateTime" to now.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(AppLanguage.locale)),
        "date.month" to now.month.getDisplayName(java.time.format.TextStyle.FULL, AppLanguage.locale)
    ) + nameValues(contact)
    fun render(text: String) = token.replace(text) { values[it.groupValues[1]]?.takeIf(String::isNotBlank) ?: it.value }
    val root = composeDom(template.str("body"))
    // Expand only text nodes. A contact name must never become an image URL or a link.
    root.allElements.forEach { element -> element.textNodes().forEach { it.text(render(it.wholeText)) } }
    val subject = render(template.str("subject")).replace(Regex("[\\r\\n\\u0000]+"), " ").take(2000)
    return Snippet(template.id, template.str("name"), subject, MailDocument.fromHtml(root.html()))
}

internal fun needsDeferredNames(form: MailForm) = hasNameTokens(form.subject) || hasNameTokens(form.document.text)

internal fun templateFromForm(form: MailForm, selection: TextRange? = null): Snippet {
    val content = if (selection != null && selection.min != selection.max) {
        form.document.slice(selection.min, selection.max)
    } else form.document
    return Snippet(subject = form.subject, content = content)
}

internal fun snippetForInsertion(snippet: Snippet, plainText: Boolean): Snippet =
    if (plainText) snippet.copy(content = plainSnippetContent(snippet.content)) else snippet

private suspend fun contactForTemplate(api: MailApi, recipient: String): JSONObject? {
    val address = recipientEmail(recipientParts(recipient).first()) ?: return null
    val data = api.request("GET", "/contacts?q=${encode(address)}&limit=500") as JSONObject
    return data.optJSONArray("contacts")?.objects().orEmpty().filter {
        it.str("primary_email").equals(address, true) ||
            it.optJSONArray("emails")?.objects()?.any { email -> email.str("value").equals(address, true) } == true
    }.minByOrNull { if (it.optBoolean("is_auto")) 1 else 0 }
}

// A template can be selected before its first recipient. Keep unknown variables intact and
// complete only contact-name variables, preserving dates, placeholders and user edits.
internal suspend fun lookupTemplateContact(api: MailApi, recipient: String): JSONObject? =
    contactForTemplate(api, recipient)

internal fun fillContactNames(text: String, contact: JSONObject?): String =
    fillNames(text, nameValues(contact))

internal fun fillContactNamesHtml(html: String, contact: JSONObject?): String {
    if (contact == null) return html
    val names = nameValues(contact)
    val root = composeDom(html)
    root.allElements.forEach { element ->
        element.textNodes().forEach { node ->
            val next = fillNames(node.wholeText, names)
            if (next != node.wholeText) node.text(next)
        }
    }
    return root.html()
}

internal fun applyDeferredContactNames(form: MailForm, contact: JSONObject?): MailForm {
    if (contact == null || !needsDeferredNames(form)) return form
    val names = nameValues(contact)
    val subject = fillNames(form.subject, names).replace(Regex("[\\r\\n\\u0000]+"), " ").take(2000)
    val document = if (form.document.source == null && form.document.marks.isEmpty()) {
        MailDocument(fillNames(form.document.text, names), simplified = form.document.simplified,
            removedContent = form.document.removedContent)
    } else {
        MailDocument.fromHtml(fillContactNamesHtml(form.document.toHtml(), contact))
            .copy(removedContent = form.document.removedContent)
    }
    return form.copy(document = document, subject = subject)
}

internal suspend fun fillDeferredNames(api: MailApi, form: MailForm, recipient: String = form.to): MailForm =
    if (!needsDeferredNames(form)) form
    else applyDeferredContactNames(form, lookupTemplateContact(api, recipient))

@Composable
fun TemplatesScreen(mail: Mailbox, back: () -> Unit) {
    val entry = LocalSettingsEntry.current
    val startNew = rememberSaveable { mutableStateOf(entry == "templates-new") }
    TemplatesLibrary(mail.api, back, initialNew = startNew.value)
}

@Composable
private fun TemplateVariableActions(enabled: Boolean, onInsert: (String) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("date.date") }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip({ picker = true }, { Text(tr("변수 삽입")) }, enabled = enabled)
        AssistChip({ onInsert("{{ add placeholder }}") }, { Text(tr("자리표시자")) }, enabled = enabled)
    }
    if (picker) {
        val labels = tokens
        AlertDialog(
            onDismissRequest = { picker = false },
            title = { Text(tr("변수 삽입")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("삽입할 변수를 선택하면 실제 표기를 먼저 확인할 수 있습니다."),
                        style = MaterialTheme.typography.bodySmall)
                    Text(tr("날짜"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp))
                    for (key in listOf("date.date", "date.longDate", "date.dateTime", "date.month")) {
                        Row(Modifier.fillMaxWidth().clickable { selected = key }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == key, { selected = key })
                            Text(labels[key] ?: key)
                        }
                    }
                    Text(tr("수신자 이름"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp))
                    for (key in listOf("contact.fullName", "contact.givenName", "contact.surname")) {
                        Row(Modifier.fillMaxWidth().clickable { selected = key }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == key, { selected = key })
                            Text(labels[key] ?: key)
                        }
                    }
                    Text(tr("미리보기"), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                    OutlinedTextField(templateVariableToken(selected), {}, readOnly = true, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({
                    picker = false
                    onInsert(templateVariableToken(selected))
                }) { Text(tr("삽입")) }
            },
            dismissButton = { TextButton({ picker = false }) { Text(tr("취소")) } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TemplatesLibrary(
    api: MailApi, back: () -> Unit, form: MailForm? = null, insert: ((Snippet) -> Unit)? = null,
    selection: TextRange? = null, plainText: Boolean = false, initialNew: Boolean = false
) {
    val demo = if (api.demo) demos.getOrPut(api) {
        mutableListOf(json("id" to "greeting", "name" to tr("일정 확인"), "subject" to tr("일정 확인 요청"),
            "body" to tr("<p>안녕하세요.</p><p><b>{{date.longDate}}</b> 일정을 확인해 주세요.</p>")))
    } else null
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(emptyList<JSONObject>()) }
    var initial by remember { mutableStateOf<Snippet?>(if (initialNew) Snippet() else null) }
    var edit by remember { mutableStateOf<Snippet?>(if (initialNew) Snippet() else null) }
    var busy by remember { mutableStateOf(false) }
    var disabled by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<JSONObject?>(null) }
    val cursor = remember(initial) { ComposeCursor() }
    var subjectFocused by remember { mutableStateOf(false) }
    fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is ApiError && e.status == 403) disabled = true
                else error = e.userMessage()
            } finally { busy = false }
        }
    }
    suspend fun reload() {
        if (demo != null) {
            disabled = (api.request("GET", "/plugins") as JSONArray).objects()
                .none { it.id == "templates" && it.optBoolean("activated") }
            items = if (disabled) emptyList() else demo.toList()
        } else items = (api.request("GET", "/templates") as JSONArray).objects()
    }
    fun begin(value: Snippet?) { initial = value; edit = value; error = "" }
    fun close() {
        if (busy) return
        if (edit == null) back() else if (initial == edit) begin(null) else discard = true
    }
    fun select(row: JSONObject, use: Boolean) = task {
        val item = if (demo != null) row else api.request("GET", "/templates/${encode(row.id)}") as JSONObject
        if (use && insert != null) {
            val person = if (hasNameTokens(item.str("body")) || hasNameTokens(item.str("subject")))
                contactForTemplate(api, form?.to.orEmpty()) else null
            val filled = withContext(Dispatchers.Default) { fillSnippet(item, person) }
            insert(snippetForInsertion(filled, plainText))
        } else begin(withContext(Dispatchers.Default) {
            Snippet(item.id, item.str("name"), item.str("subject"), MailDocument.fromHtml(item.str("body")))
        })
    }
    LaunchedEffect(api) { task { reload() } }
    val current = edit
    val library: @Composable () -> Unit = {
        BackHandler { close() }
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(if (current == null) tr("템플릿") else if (current.id.isEmpty()) tr("새 템플릿") else tr("템플릿 수정")) },
                    navigationIcon = { BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("뒤로"), !busy) { close() } },
                    actions = {
                        if (current != null) TextButton({
                            task {
                                val html = current.content.toHtml()
                                require(html.length <= 1024 * 1024) { tr("템플릿은 1MB까지 저장할 수 있습니다.") }
                                val data = json("name" to current.name.trim(), "subject" to current.subject, "body" to html)
                                val saved = when {
                                    demo != null -> data.put("id", current.id.ifBlank { UUID.randomUUID().toString() })
                                    current.id.isEmpty() -> api.request("POST", "/templates", data) as JSONObject
                                    else -> api.request("PUT", "/templates/${encode(current.id)}", data) as JSONObject
                                }
                                items = listOf(saved) + items.filterNot { it.id == saved.id }
                                demo?.apply { clear(); addAll(items) }
                                begin(null)
                            }
                        }, enabled = !busy && current.name.isNotBlank()) { Text(tr("저장")) }
                    })
            },
            floatingActionButton = {
                if (current == null && !disabled && !busy) ExtendedFloatingActionButton(
                    onClick = { begin(Snippet()) }, icon = { Icon(Icons.Outlined.Add, tr("새 템플릿")) }, text = { Text(tr("새 템플릿")) })
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                when {
                    disabled -> StatusPanel(Icons.Outlined.Description, tr("템플릿 플러그인이 꺼져 있습니다."),
                        tr("플러그인을 켜면 자주 쓰는 문구를 저장하고 메일에 삽입할 수 있습니다."), tr("사용 설정")) {
                        task { api.request("PATCH", "/plugins/templates", json("activated" to true)); disabled = false; reload() }
                    }
                    current != null -> {
                        fun insertValue(value: String) {
                            val item = edit ?: return
                            if (subjectFocused) edit = item.copy(subject = (item.subject + value).take(2000))
                            else {
                                cursor.record(item.content)
                                edit = item.copy(content = cursor.insert(item.content, MailDocument(value)))
                            }
                        }
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(current.name, { edit = current.copy(name = it.take(200)) }, Modifier.fillMaxWidth(),
                                enabled = !busy, label = { Text(tr("이름")) }, singleLine = true)
                            OutlinedTextField(current.subject, { edit = current.copy(subject = it.take(2000)) },
                                Modifier.fillMaxWidth().onFocusChanged { subjectFocused = it.isFocused },
                                enabled = !busy, label = { Text(tr("제목")) }, singleLine = true)
                            TemplateVariableActions(!busy) { insertValue(it) }
                            if (current.content.needsReview)
                                Text(tr("지원하지 않는 서식이나 이미지는 단순화되거나 제외됩니다."), color = MaterialTheme.colorScheme.error)
                            RichField(current.content, cursor, !busy) { edit = current.copy(content = it) }
                        }
                        FormattingBar(current.content, cursor, !busy,
                            { edit = current.copy(content = it) },
                            maxGifBytes = TEMPLATE_GIF_BYTES,
                            sourceActions = { insert -> TemplateVariableActions(!busy) { insert(it) } })
                    }
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                        if (form != null) item {
                            val scoped = templateFromForm(form, selection)
                            TextButton({ begin(scoped) },
                                Modifier.padding(horizontal = 8.dp), enabled = !busy) {
                                Text(if (selection != null && selection.min != selection.max) tr("선택 구간으로 템플릿 만들기")
                                else tr("현재 메일로 템플릿 만들기"))
                            }
                        }
                        if (items.isEmpty() && !busy && error.isEmpty()) item {
                            StatusPanel(Icons.Outlined.Description, tr("저장한 템플릿이 없습니다"), tr("제목과 자주 쓰는 문구를 함께 저장하세요."))
                        }
                        items(items, key = { it.id }) { row ->
                            ListItem(
                                content = { Text(row.str("name")) },
                                supportingContent = { Text(row.str("subject"), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                leadingContent = { Icon(Icons.Outlined.Description, null) },
                                enabled = !busy,
                                onClick = { select(row, insert != null) },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        BarIcon(Icons.Outlined.Edit, tr("템플릿 수정"), !busy) { select(row, false) }
                                        BarIcon(Icons.Outlined.Delete, tr("템플릿 삭제"), !busy) { deleting = row }
                                    }
                                })
                        }
                    }
                }
            }
        }
    }
    if (insert != null) {
        // Route every exit through close(), including clicks outside a dirty template editor.
        Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                modifier = Modifier.padding(16.dp).widthIn(max = 760.dp).fillMaxSize(),
                shape = MaterialTheme.shapes.medium,
                content = library
            )
        }
    } else library()
    val remove = deleting
    if (remove != null || discard) {
        val dismiss = { deleting = null; discard = false }
        AlertDialog(onDismissRequest = dismiss,
            title = { Text(if (remove != null) tr("템플릿을 삭제할까요?") else tr("수정한 내용을 버릴까요?")) },
            confirmButton = {
                TextButton({
                    dismiss()
                    if (remove == null) begin(null)
                    else task {
                        if (demo == null) api.request("DELETE", "/templates/${encode(remove.id)}")
                        else demo.remove(remove)
                        items = items.filterNot { it.id == remove.id }
                    }
                }) { Text(if (remove == null) tr("버리기") else tr("삭제")) }
            },
            dismissButton = { TextButton(dismiss) { Text(tr("취소")) } })
    }
}

// Source-mode template picker shared with FormattingBar's HTML editor. Only sanitized template
// HTML with variables expanded for the current first recipient is handed back for insertion.
@Composable
internal fun TemplateSourcePicker(api: MailApi, recipient: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val demo = if (api.demo) demos.getOrPut(api) {
        mutableListOf(json("id" to "greeting", "name" to tr("일정 확인"), "subject" to tr("일정 확인 요청"),
            "body" to tr("<p>안녕하세요.</p><p><b>{{date.longDate}}</b> 일정을 확인해 주세요.</p>")))
    } else null
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var disabled by remember { mutableStateOf(false) }
    LaunchedEffect(api) {
        try {
            if (demo != null) {
                disabled = (api.request("GET", "/plugins") as JSONArray).objects()
                    .none { it.id == "templates" && it.optBoolean("activated") }
                rows = if (disabled) emptyList() else demo.toList()
            } else rows = (api.request("GET", "/templates") as JSONArray).objects()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(tr("템플릿 삽입")) },
        text = {
            Column(Modifier.heightIn(max = 380.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                val list = rows
                when {
                    disabled -> Text(tr("템플릿 플러그인이 꺼져 있습니다."), Modifier.padding(12.dp))
                    list == null && error.isBlank() -> Text(tr("불러오는 중…"), Modifier.padding(12.dp))
                    list != null && list.isEmpty() -> Text(tr("저장한 템플릿이 없습니다"), Modifier.padding(12.dp))
                    list != null -> LazyColumn {
                        items(list, key = { it.str("id") }) { row ->
                            ListItem(
                                content = { Text(row.str("name")) },
                                supportingContent = { Text(row.str("subject"), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                leadingContent = { Icon(Icons.Outlined.Description, null) },
                                enabled = !busy,
                                onClick = {
                                    if (!busy) scope.launch {
                                        busy = true
                                        error = ""
                                        try {
                                            val item = if (demo != null) row
                                            else api.request("GET", "/templates/${encode(row.str("id"))}") as JSONObject
                                            val needs = hasNameTokens(item.str("body")) || hasNameTokens(item.str("subject"))
                                            val person = if (needs) contactForTemplate(api, recipient) else null
                                            val filled = withContext(Dispatchers.Default) { fillSnippet(item, person) }
                                            onPick(filled.content.toHtml())
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: Exception) { error = e.userMessage() }
                                        finally { busy = false }
                                    }
                                })
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text(tr("취소")) } })
}
