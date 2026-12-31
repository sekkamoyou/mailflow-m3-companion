package dev.mailflow.m3

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.LocalPhone
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun senderDomainFromEmail(email: String): String? {
    val value = email.trim()
    val firstAt = value.indexOf('@')
    if (firstAt <= 0 || firstAt != value.lastIndexOf('@')) return null
    val rawDomain = value.substring(firstAt + 1)
    if (rawDomain.isEmpty() || rawDomain.any { it in "/:\\s?#" }) return null
    val domain = rawDomain.lowercase().trimEnd('.')
    if ('.' !in domain || domain.split('.').all { it.toIntOrNull() != null } || ':' in domain) return null
    val labels = domain.split('.')
    if (labels.any { !Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?").matches(it) }) return null
    return domain
}

internal fun avatarPaths(email: String, hasPhoto: Boolean, prefs: JSONObject): List<String> {
    val trimmed = email.trim()
    if (trimmed.isEmpty()) return emptyList()
    val paths = mutableListOf<String>()
    if (hasPhoto) paths.add("/contacts/photo?email=${encode(trimmed)}")
    if (prefs.optBoolean("gravatarAvatars")) paths.add("/contacts/gravatar?email=${encode(trimmed)}")
    if (prefs.optBoolean("senderFavicons")) senderDomainFromEmail(trimmed)?.let {
        paths.add("/sender-favicons/${encode(it)}")
    }
    return paths
}

@Composable
fun ContactsScreen(api: MailApi, onBack: () -> Unit, onCompose: (String) -> Unit) {
    var query by retain(api) { mutableStateOf("") }
    var rows by remember(api) { mutableStateOf(emptyList<JSONObject>()) }
    var offset by remember(api) { mutableIntStateOf(0) }
    var total by remember(api) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var filter by retain(api) { mutableStateOf("") }
    var carddav by retain(api) { mutableStateOf(false) }
    var endReached by remember(api) { mutableStateOf(false) }
    var editing by retain(api) { mutableStateOf<JSONObject?>(null) }
    var selectedId by retain(api) { mutableStateOf<String?>(null) }
    var detail by remember(api) { mutableStateOf<JSONObject?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf("") }
    var detailRefresh by remember { mutableIntStateOf(0) }
    var prefs by remember(api) { mutableStateOf(JSONObject()) }
    val scroll = rememberLazyListState()

    LaunchedEffect(api) {
        if (!api.demo) {
            runCatching { api.request("GET", "/auth/preferences") as? JSONObject }.getOrNull()?.let { prefs = it }
        }
    }

    if (carddav) {
        ContactsCardDav(api) { carddav = false; offset = 0; refresh++ }
        return
    }
    // Keep the last page visible while a new search settles. Loading and errors
    // belong to one request, so a cancelled lookup cannot re-enable stale rows.
    var loading by remember(api, query, filter, offset, refresh) { mutableStateOf(true) }
    var error by remember(api, query, filter, offset, refresh) { mutableStateOf("") }
    val replacing = loading && offset == 0
    LaunchedEffect(api, query, filter, offset, refresh) {
        val firstPage = offset == 0
        val path = "/contacts?limit=$M3_CONTACT_PAGE_SIZE&offset=$offset&q=${encode(query.trim())}" +
            if (filter.isNotEmpty()) "&is_auto=$filter" else ""
        if (firstPage && query.isNotBlank()) delay(M3_CONTACT_SEARCH_DEBOUNCE_MS)
        try {
            val response = api.request("GET", path) as JSONObject
            ensureActive()
            val page = response.getJSONArray("contacts").objects()
            rows = (if (firstPage) page else rows + page).distinctBy { it.getString("id") }
            total = response.optInt("total", rows.size)
            endReached = page.isEmpty() || rows.size >= total
            if (firstPage) scroll.requestScrollToItem(0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            if (firstPage) {
                rows = emptyList()
                total = 0
                endReached = false
            }
            error = e.userMessage()
        }
        loading = false
    }

    LaunchedEffect(api, selectedId, detailRefresh) {
        val id = selectedId ?: return@LaunchedEffect
        detailLoading = true
        detailError = ""
        try {
            detail = api.request("GET", "/contacts/${encode(id)}") as JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            detailError = e.userMessage()
        } finally {
            detailLoading = false
        }
    }

    // Load the next page as the list approaches the bottom, honoring the current query/filter.
    LaunchedEffect(scroll, rows.size, total, loading, error, endReached, query, filter) {
        snapshotFlow { scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { last ->
            if (last >= rows.size - 5 && !loading && error.isEmpty() && !endReached && rows.size < total) {
                offset = rows.size
            }
        }
    }

    fun openContact(contact: JSONObject) {
        if (editing != null) return
        if (selectedId != contact.id) detail = null
        selectedId = contact.id
        detailRefresh++
    }

    fun afterSaved(contact: JSONObject, saved: JSONObject) {
        editing = null
        val savedId = saved.str("id")
        selectedId = savedId.takeIf { it.isNotBlank() }
        detail = null
        detailRefresh++
        if (contact.str("id").isEmpty()) query = ""
        if (filter == "true") filter = ""
        offset = 0
        refresh++
    }

    fun afterDeleted() {
        editing = null
        selectedId = null
        detail = null
        offset = 0
        refresh++
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = m3DirectoryWideLayout(maxWidth.value)
        val activeEditor = editing
        val activeDetail = selectedId
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                Surface(
                    Modifier.width(340.dp).fillMaxHeight(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(Modifier.fillMaxSize()) {
                        DirectoryBar(tr("연락처"), onBack) {
                            if (!api.demo) BarIcon(Icons.Outlined.CloudSync, tr("CardDAV 동기화")) { carddav = true }
                            BarIcon(Icons.Outlined.Refresh, tr("연락처 새로고침"), !loading) { offset = 0; refresh++ }
                            IconButton({ if (editing == null) editing = JSONObject() }) {
                                Icon(Icons.Outlined.PersonAdd, tr("연락처 추가"))
                            }
                        }
                        ContactsListBody(
                            api, rows, loading, replacing, error, query, filter, total, prefs, scroll, selectedId,
                            onQuery = { query = it; offset = 0 },
                            onFilter = { filter = it; offset = 0 },
                            onRetry = { refresh++ },
                            onOpen = ::openContact,
                            onCompose = onCompose
                        )
                    }
                }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when {
                        activeEditor != null -> ContactEditor(
                            api, activeEditor, { editing = null }, onCompose,
                            onSaved = { saved -> afterSaved(activeEditor, saved) },
                            onDeleted = ::afterDeleted
                        )
                        activeDetail != null -> ContactDetailScreen(
                            api, activeDetail, detail, detailLoading, detailError, prefs,
                            onBack = { selectedId = null; detail = null },
                            onRetry = { detailRefresh++ },
                            onEdit = { detail?.let { editing = it } },
                            onCompose = onCompose,
                            onDeleted = ::afterDeleted
                        )
                        else -> M3DirectoryEmptyContactDetail { editing = JSONObject() }
                    }
                }
            }
            return@BoxWithConstraints
        }
        when {
            activeEditor != null -> ContactEditor(
                api, activeEditor, { editing = null }, onCompose,
                onSaved = { saved -> afterSaved(activeEditor, saved) },
                onDeleted = ::afterDeleted
            )
            activeDetail != null -> ContactDetailScreen(
                api, activeDetail, detail, detailLoading, detailError, prefs,
                onBack = { selectedId = null; detail = null },
                onRetry = { detailRefresh++ },
                onEdit = { detail?.let { editing = it } },
                onCompose = onCompose,
                onDeleted = ::afterDeleted
            )
            else -> Scaffold(
                topBar = {
                    DirectoryBar(tr("연락처"), onBack) {
                        if (!api.demo) BarIcon(Icons.Outlined.CloudSync, tr("CardDAV 동기화")) { carddav = true }
                        BarIcon(Icons.Outlined.Refresh, tr("연락처 새로고침"), !loading) { offset = 0; refresh++ }
                    }
                },
                floatingActionButton = {
                    FloatingActionButton(onClick = { editing = JSONObject() }) {
                        Icon(Icons.Outlined.PersonAdd, tr("연락처 추가"))
                    }
                }
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                    ContactsListBody(
                        api, rows, loading, replacing, error, query, filter, total, prefs, scroll, selectedId,
                        onQuery = { query = it; offset = 0 },
                        onFilter = { filter = it; offset = 0 },
                        onRetry = { refresh++ },
                        onOpen = ::openContact,
                        onCompose = onCompose
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactsListBody(
    api: MailApi,
    rows: List<JSONObject>,
    loading: Boolean,
    replacing: Boolean,
    error: String,
    query: String,
    filter: String,
    total: Int,
    prefs: JSONObject,
    scroll: LazyListState,
    selectedId: String?,
    onQuery: (String) -> Unit,
    onFilter: (String) -> Unit,
    onRetry: () -> Unit,
    onOpen: (JSONObject) -> Unit,
    onCompose: (String) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            leadingIcon = {
                if (replacing && rows.isNotEmpty()) {
                    CircularProgressIndicator(
                        Modifier.size(24.dp).semantics { contentDescription = tr("검색 중…") },
                        strokeWidth = 2.dp
                    )
                } else Icon(Icons.Outlined.Search, null)
            },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton({ onQuery("") }) {
                    Icon(Icons.Outlined.Close, tr("검색어 지우기"))
                }
            },
            placeholder = { Text(tr("이름, 이메일, 전화번호 검색")) },
            shape = CircleShape, singleLine = true
        )
        if (!api.demo) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in listOf("" to tr("전체"), "false" to tr("주소록"), "true" to tr("자동 저장"))) {
                FilterChip(filter == value, { onFilter(value) }, { Text(label) })
            }
        }
        LazyColumn(
            state = scroll, contentPadding = PaddingValues(bottom = 100.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) {
            items(rows, key = { it.getString("id") }) { contact ->
                val email = contact.str("primary_email")
                val name = contact.str("display_name").ifBlank { email.ifBlank { tr("이름 없음") } }
                ListItem(
                    colors = ListItemDefaults.colors(
                        containerColor = if (selectedId == contact.id) MaterialTheme.colorScheme.surfaceContainerHigh
                        else Color.Transparent
                    ),
                    content = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = {
                        M3ContactAvatar(api, email, contact.optBoolean("has_contact_photo"), name, prefs, contact.str("etag"))
                    },
                    supportingContent = {
                        val detailLine = if (email != name) email else contact.str("organization")
                        Column {
                            if (detailLine.isNotEmpty()) Text(detailLine, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (contact.optBoolean("read_only")) Text("CardDAV", style = MaterialTheme.typography.labelSmall)
                            else if (contact.optBoolean("is_auto")) Text(tr("자동 저장"), style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    trailingContent = {
                        if (email.matches(directoryAddress)) IconButton({ onCompose(email) }, enabled = !replacing) {
                            Icon(Icons.Outlined.Mail, tr("{1} 메일 쓰기", name))
                        }
                    },
                    enabled = !replacing,
                    onClick = { onOpen(contact) }
                )
            }
            item {
                when {
                    loading && rows.isEmpty() -> CircularProgressIndicator(Modifier.padding(24.dp))
                    error.isNotEmpty() -> Column(Modifier.padding(20.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton({ onRetry() }) { Text(tr("다시 시도")) }
                    }
                    rows.isEmpty() -> Text(
                        if (query.isBlank()) tr("등록된 연락처가 없습니다.") else tr("검색 결과가 없습니다."),
                        Modifier.padding(24.dp)
                    )
                    loading && !replacing -> CircularProgressIndicator(Modifier.padding(16.dp))
                }
            }
            if (total > 0) item {
                Text(
                    if (rows.size < total) "${rows.size} / ${tr("{1} 연락처", total)}"
                    else tr("{1} 연락처", total),
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ContactDetailScreen(
    api: MailApi, id: String, contact: JSONObject?, loading: Boolean, error: String, prefs: JSONObject,
    onBack: () -> Unit, onRetry: () -> Unit, onEdit: () -> Unit, onCompose: (String) -> Unit, onDeleted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf("") }
    val readOnly = contact?.optBoolean("read_only") == true
    val displayName = contact?.let {
        it.str("display_name").ifBlank { it.str("primary_email").ifBlank { tr("연락처") } }
    } ?: tr("연락처")
    Scaffold(topBar = {
        DirectoryBar(displayName, onBack) {
            if (contact != null && !readOnly) {
                TextButton(onEdit, enabled = !deleting) { Text(tr("수정")) }
                IconButton({ confirmDelete = true }, enabled = !deleting) { Icon(Icons.Outlined.Delete, tr("삭제")) }
            }
        }
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when {
                loading && contact == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error.isNotEmpty() && contact == null -> {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton(onRetry) { Text(tr("다시 시도")) }
                }
                contact == null -> Text(tr("연락처를 찾을 수 없습니다."))
                else -> {
                    val name = contact.str("display_name").ifBlank {
                        contact.str("primary_email").ifBlank { tr("이름 없음") }
                    }
                    val primaryEmail = contact.str("primary_email")
                    val hasPhoto = contact.optBoolean("has_contact_photo") ||
                        (!contact.isNull("photo_data") && contact.str("photo_data").isNotEmpty())
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        M3ContactAvatar(api, primaryEmail, hasPhoto, name, prefs, contact.str("etag"), 60.dp)
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleLarge)
                            if (contact.str("organization").isNotBlank()) {
                                Text(contact.str("organization"), style = MaterialTheme.typography.bodyMedium)
                            }
                            if (readOnly) Surface(shape = RoundedCornerShape(100),
                                color = MaterialTheme.colorScheme.surfaceVariant) {
                                Text(tr("CardDAV에서 동기화됨"), Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            if (contact.optBoolean("is_auto")) {
                                Text(tr("받은 메일에서 발견됨"), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (contact.optBoolean("is_auto")) {
                        Text(tr("이 주소는 자동 저장되었습니다. 변경 사항을 저장하면 일반 연락처로 전환됩니다."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val emails = contact.optJSONArray("emails")?.objects().orEmpty()
                    val phones = contact.optJSONArray("phones")?.objects().orEmpty()
                    val notes = contact.str("notes")
                    if (emails.isNotEmpty() || phones.isNotEmpty() || notes.isNotBlank()) {
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                emails.forEach { entry ->
                                    val value = entry.str("value")
                                    if (value.isNotBlank()) Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onCompose(value) },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(contactEmailType(entry.str("type")), Modifier.width(74.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(value, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
                                        Icon(Icons.Outlined.Mail, tr("{1} 메일 쓰기", value), Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                phones.forEach { entry ->
                                    val value = entry.str("value")
                                    if (value.isNotBlank()) Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                            runCatching {
                                                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null)))
                                            }
                                        },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(contactPhoneType(entry.str("type")), Modifier.width(74.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(value, Modifier.weight(1f))
                                        Icon(Icons.Outlined.LocalPhone, tr("{1} 전화 걸기", value), Modifier.size(18.dp))
                                    }
                                }
                                if (notes.isNotBlank()) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(tr("메모"), Modifier.width(74.dp), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(notes, Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    val sendCount = contact.optInt("send_count")
                    val lastSent = contact.str("last_sent")
                    if (sendCount > 0 || lastSent.isNotBlank()) {
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (sendCount > 0) Row(Modifier.fillMaxWidth()) {
                                    Text(tr("보낸 메일 수"), Modifier.width(110.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(sendCount.toString())
                                }
                                if (lastSent.isNotBlank()) Row(Modifier.fillMaxWidth()) {
                                    Text(tr("마지막 연락"), Modifier.width(110.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(messageDate(lastSent).ifBlank { lastSent })
                                }
                            }
                        }
                    }
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirmDelete && contact != null && !readOnly) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirmDelete = false },
            title = { Text(tr("연락처를 삭제할까요?")) },
            text = {
                Column {
                    Text(tr("이 연락처를 영구적으로 삭제하시겠습니까?"))
                    if (deleteError.isNotBlank()) Text(deleteError, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton({
                    if (deleting) return@TextButton
                    deleting = true
                    deleteError = ""
                    scope.launch {
                        try {
                            api.request("DELETE", "/contacts/${encode(id)}")
                            confirmDelete = false
                            onDeleted()
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { deleteError = e.userMessage() }
                        finally { deleting = false }
                    }
                }, enabled = !deleting) { Text(tr("삭제"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirmDelete = false }, enabled = !deleting) { Text(tr("취소")) } }
        )
    }
}

internal fun contactEmailType(type: String): String = when (type) {
    "work" -> tr("직장")
    "home" -> tr("집")
    else -> tr("기타")
}

internal fun contactPhoneType(type: String): String = when (type) {
    "mobile", "cell", "iphone" -> tr("휴대전화")
    "work" -> tr("직장")
    "home" -> tr("집")
    "fax" -> tr("팩스")
    else -> tr("기타")
}

// The editor offers the same fixed set the web form does (mobile/work/home/other),
// with a legacy "cell"/"iphone" value shown as mobile instead of raw server text.
internal fun contactEntryType(entryType: String, email: Boolean): String {
    val type = entryType.trim().lowercase()
    if (email) return if (type in setOf("work", "home", "other")) type else "other"
    return when (type) {
        "", "mobile", "cell", "iphone" -> "mobile"
        "work", "home", "fax", "other" -> type
        else -> "other"
    }
}

@Composable
private fun ContactEditor(
    api: MailApi, contact: JSONObject, close: () -> Unit,
    onCompose: (String) -> Unit, onSaved: (JSONObject) -> Unit, onDeleted: () -> Unit
) {
    val id = contact.str("id")
    val readOnly = contact.optBoolean("read_only")
    val original = remember(contact) { ContactFields(contact) }
    var form by retain(contact) { mutableStateOf(original) }
    var saved by remember(contact) { mutableStateOf<JSONObject?>(null) }
    var deleted by remember(contact) { mutableStateOf(false) }
    val path = "/contacts/${encode(id)}"
    DirectoryEditor(
        title = when {
            readOnly -> tr("연락처")
            id.isEmpty() -> tr("연락처 추가")
            else -> tr("연락처 수정")
        },
        dirty = form != original, close = close,
        // PATCH promotes an automatically collected contact even when no field has changed.
        allowUnchangedSave = !readOnly && id.isNotBlank() && contact.optBoolean("is_auto"),
        onChanged = {
            val result = saved
            if (deleted) onDeleted() else if (result != null) onSaved(result) else close()
        },
        save = if (readOnly) null else suspend {
            val payload = form.payload(original)
            val result = if (id.isEmpty()) api.request("POST", "/contacts", payload) as? JSONObject
            else api.request("PATCH", path, payload) as? JSONObject
            saved = result ?: json("id" to id)
        },
        delete = if (readOnly || id.isEmpty()) null else suspend {
            api.request("DELETE", path)
            deleted = true
        }
    ) { enabled ->
        if (readOnly) Text(tr("CardDAV에서 동기화한 읽기 전용 연락처입니다."))
        if (contact.optBoolean("is_auto")) Text(tr("이 주소는 자동 저장되었습니다. 변경 사항을 저장하면 일반 연락처로 전환됩니다."))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DirectoryField(tr("성"), form.lastName, enabled, Modifier.weight(1f)) { form = form.copy(lastName = it) }
            DirectoryField(tr("이름"), form.firstName, enabled, Modifier.weight(1f)) { form = form.copy(firstName = it) }
        }
        DirectoryField(tr("표시 이름"), form.name, enabled) { form = form.copy(name = it) }
        DirectoryField(tr("회사 또는 단체"), form.organization, enabled) { form = form.copy(organization = it) }

        DirectorySection(tr("이메일"))
        for ((index, entry) in form.emails.withIndex()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DirectoryField(
                    if (index == 0) tr("기본 이메일") else tr("이메일 {1}", index + 1),
                    entry.value, enabled, Modifier.weight(1f), KeyboardType.Email
                ) { form = form.copy(emails = form.emails.replace(index, it)) }
                if (entry.value.matches(directoryAddress) && form == original) {
                    IconButton({ onCompose(entry.value) }) { Icon(Icons.Outlined.Mail, tr("메일 쓰기")) }
                }
            }
            ContactEntryOptions(entry, true, index, enabled, readOnly, form.emails) { form = form.copy(emails = it) }
        }
        if (!readOnly) TextButton({ form = form.copy(emails = form.emails + ContactEntry()) }, enabled = enabled) {
            Text(tr("이메일 추가"))
        }
        DirectorySection(tr("전화번호"))
        for ((index, entry) in form.phones.withIndex()) {
            DirectoryField(tr("전화번호 {1}", index + 1), entry.value, enabled, keyboard = KeyboardType.Phone) {
                form = form.copy(phones = form.phones.replace(index, it))
            }
            ContactEntryOptions(entry, false, index, enabled, readOnly, form.phones) { form = form.copy(phones = it) }
        }
        if (!readOnly) TextButton({ form = form.copy(phones = form.phones + ContactEntry()) }, enabled = enabled) {
            Text(tr("전화번호 추가"))
        }
        OutlinedTextField(
            value = form.notes, onValueChange = { form = form.copy(notes = it) },
            modifier = Modifier.fillMaxWidth(), label = { Text(tr("메모")) }, readOnly = !enabled, minLines = 3
        )
    }
}

@Composable
private fun ContactEntryOptions(entry: ContactEntry, email: Boolean, index: Int, enabled: Boolean, readOnly: Boolean,
                                entries: List<ContactEntry>, change: (List<ContactEntry>) -> Unit) {
    val choices = linkedMapOf("work" to tr("직장"), "home" to tr("집"), "other" to tr("기타"))
    if (!email) choices.putAll(mapOf("mobile" to tr("휴대전화"), "fax" to tr("팩스")))
    val type = contactEntryType(entry.type, email)
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box {
            TextButton({ expanded = true }, enabled = enabled) { Text(choices[type] ?: type) }
            DropdownMenu(expanded, { expanded = false }) {
                choices.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        change(entries.toMutableList().also { it[index] = entry.copy(type = key) })
                        expanded = false
                    })
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (!readOnly && index > 0 && email) {
            BarIcon(Icons.Outlined.ArrowUpward, tr("기본 이메일로 설정"), enabled) {
                change(entries.toMutableList().also { it.add(0, it.removeAt(index)) })
            }
        }
        if (!readOnly && (!email || entries.size > 1)) BarIcon(Icons.Outlined.Delete, tr("항목 삭제"), enabled) {
            change(entries.filterIndexed { i, _ -> i != index })
        }
    }
}

internal data class ContactEntry(val value: String = "", val source: JSONObject? = null, val type: String = source?.str("type").orEmpty())

private fun List<ContactEntry>.replace(index: Int, value: String) =
    toMutableList().also { it[index] = this[index].copy(value = value) }

private fun JSONObject.entries(key: String) = optJSONArray(key)?.objects().orEmpty().map {
    ContactEntry(it.str("value"), it)
}

internal data class ContactFields(
    val name: String, val organization: String, val notes: String,
    val emails: List<ContactEntry>, val phones: List<ContactEntry>,
    val firstName: String = "", val lastName: String = ""
) {
    constructor(contact: JSONObject) : this(
        contact.str("display_name"), contact.str("organization"), contact.str("notes"),
        contact.entries("emails").ifEmpty { listOf(ContactEntry(contact.str("primary_email"))) },
        contact.entries("phones"),
        contact.str("first_name"), contact.str("last_name")
    )

    fun payload(initial: ContactFields): JSONObject {
        val display = name.trim().ifBlank { listOf(firstName, lastName).map(String::trim).filter(String::isNotBlank).joinToString(" ") }
        require(display.isNotBlank() || emails.any { it.value.isNotBlank() }) { tr("이름이나 이메일 주소를 입력하세요.") }
        val data = JSONObject()
        if (name != initial.name || name.isBlank() && (firstName != initial.firstName || lastName != initial.lastName)) {
            data.put("displayName", display)
        }
        if (firstName != initial.firstName) data.put("firstName", firstName.trim())
        if (lastName != initial.lastName) data.put("lastName", lastName.trim())
        if (organization != initial.organization) data.put("organization", organization.trim())
        if (notes != initial.notes) data.put("notes", notes)
        if (emails != initial.emails) data.put("emails", emails.toArray(email = true))
        if (phones != initial.phones) data.put("phones", phones.toArray(email = false))
        return data
    }

    private fun List<ContactEntry>.toArray(email: Boolean): JSONArray {
        val entries = JSONArray()
        for ((value, source, type) in this) {
            if (value.isBlank()) continue
            if (email) require(value.trim().matches(directoryAddress)) { tr("이메일 주소를 확인하세요.") }
            // Retain labels and extra metadata on existing entries. The server uses the first address as primary.
            val item = source?.let { JSONObject(it.toString()) } ?: json("type" to if (email) "other" else "mobile")
            if (type.isNotBlank()) item.put("type", type)
            if (email) item.put("primary", entries.length() == 0)
            entries.put(item.put("value", value.trim()))
        }
        return entries
    }
}
