package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class ReaderHeaderField(val key: String, val value: String)

internal data class ParsedHeaders(val fields: List<ReaderHeaderField>, val truncated: Boolean)

// Header lines are unfolded into field rows for display, keeping the raw text intact for copy.
internal fun parseRawHeadersResult(raw: String): ParsedHeaders {
    val fields = mutableListOf<ReaderHeaderField>()
    var truncated = raw.length > 512_000
    var key: String? = null
    var value = StringBuilder()
    fun flush() {
        val current = key ?: return
        val text = value.toString().trim()
        if (text.length > 16_384) truncated = true
        fields.add(ReaderHeaderField(current, text.take(16_384)))
        key = null
        value = StringBuilder()
    }
    val normalized = raw.take(512_000).replace("\r\n", "\n").replace('\r', '\n')
    for (line in normalized.split('\n')) {
        if (fields.size >= 1000) { truncated = true; break }
        if (line.isNotEmpty() && (line[0] == ' ' || line[0] == '\t')) {
            if (key != null) {
                if (value.isNotEmpty()) value.append(' ')
                value.append(line.trim())
            }
            continue
        }
        flush()
        val colon = line.indexOf(':')
        if (colon > 0) {
            val rawName = line.substring(0, colon).trim()
            if (rawName.length > 200) truncated = true
            val name = rawName.take(200)
            if (name.isNotEmpty()) {
                key = name
                value = StringBuilder(line.substring(colon + 1).trim())
            }
        }
    }
    flush()
    return ParsedHeaders(fields, truncated)
}

internal fun parseRawHeaders(raw: String): List<ReaderHeaderField> = parseRawHeadersResult(raw).fields

private fun readerFolderRole(folder: JSONObject, mapping: JSONObject?): String? {
    val path = folder.str("path")
    if (path.equals("INBOX", true)) return "inbox"
    when (folder.str("special_use").lowercase()) {
        "\\inbox" -> return "inbox"
        "\\sent" -> return "sent"
        "\\drafts" -> return "drafts"
        "\\trash" -> return "trash"
        "\\junk" -> return "spam"
        "\\archive" -> return "archive"
    }
    if (mapping != null) for (key in listOf("sent", "drafts", "trash", "spam", "archive")) {
        if (mapping.str(key) == path) return key
    }
    return null
}

private fun readerRoleLabel(role: String): String = when (role) {
    "inbox" -> folderName("inbox")
    "sent" -> folderName("role:sent")
    "drafts" -> folderName("role:drafts")
    "trash" -> folderName("trash")
    "spam" -> folderName("spam")
    "archive" -> folderName("role:archive")
    else -> role
}

private fun readerFolderDisplayName(folder: JSONObject, mapping: JSONObject?, folders: List<JSONObject>): String {
    val path = folder.str("path")
    val role = readerFolderRole(folder, mapping)
    if (role != null) {
        val label = readerRoleLabel(role)
        val others = folders.filter { it.str("path") != path }
        val mapped = mapping?.str(role).orEmpty()
        val ownedByMapping = mapped.isNotEmpty() && mapped != path && others.any { it.str("path") == mapped }
        val repeatsName = others.any {
            it.str("name").equals(label, ignoreCase = true) && readerFolderRole(it, mapping) != role
        }
        if (label.isNotBlank() && !ownedByMapping && !repeatsName) return label
    }
    return folder.str("name").ifBlank { folder.str("path") }
}

internal fun readerFolderLabels(
    message: JSONObject, folders: List<JSONObject> = emptyList(), account: JSONObject? = null
): List<String> {
    val raw = message.opt("folder_paths")
    val paths = when {
        raw is JSONArray -> (0 until raw.length()).mapNotNull { raw.optString(it).takeIf(String::isNotBlank) }
        raw is String && raw.isNotBlank() -> runCatching { JSONArray(raw) }.getOrNull()?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        } ?: listOf(raw)
        else -> emptyList()
    }
    val source = (paths.ifEmpty { listOf(message.str("folder")) }).filter { it.isNotBlank() }.distinct()
    if (source.isEmpty()) return emptyList()
    val mapping = account?.optJSONObject("folder_mappings")
    val defaultDelimiter = folders.firstOrNull { it.str("delimiter").isNotBlank() }?.str("delimiter") ?: "/"
    return source.mapNotNull { path ->
        val found = folders.firstOrNull { it.str("path") == path }
        val delimiter = found?.str("delimiter")?.takeIf { it.isNotBlank() } ?: defaultDelimiter
        val fallbackName = path.split(delimiter).lastOrNull { it.isNotEmpty() } ?: path
        val rawName = found?.str("name").orEmpty()
        val folder = JSONObject(found?.toString() ?: "{}")
            .put("path", path)
            .put("delimiter", delimiter)
            .put("name", if (rawName.isNotBlank() && rawName != path) rawName else fallbackName)
        if (folder.str("special_use").equals("\\All", true) && source.size > 1) return@mapNotNull null
        val role = readerFolderRole(folder, mapping)
        val parent = if (role != null) "" else folderParentLabel(folder)
        val name = readerFolderDisplayName(folder, mapping, folders)
        listOf(parent, name).filter { it.isNotBlank() }.joinToString(" / ")
    }
}

internal fun readerCategoryLabel(message: JSONObject): String? {
    val category = message.str("category")
    if (category !in setOf("primary", "newsletter", "promotion", "automated", "social")) return null
    return categories[category] ?: category
}

@Composable
fun MessageContent(
    api: MailApi, message: JSONObject, body: JSONObject, onCompose: (String) -> Unit,
    modifier: Modifier = Modifier, thread: @Composable () -> Unit = {},
    onStar: (() -> Unit)? = null, search: String = "", mail: Mailbox? = null,
    findCommand: Int = 0, onRetryBody: (() -> Unit)? = null, onSubjectResolved: (String) -> Unit = {},
    showHeaderTags: Boolean = true,
    onAssistantAccess: ((JSONObject?) -> Unit)? = null,
    readerDarkState: MutableState<Boolean>? = null,
    onDarkRefused: ((Boolean) -> Unit)? = null,
    onTranslatedTitle: ((String?) -> Unit)? = null
) = key(message.id) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var resolvedSubject by remember(message.id) { mutableStateOf(message.str("subject")) }
    val subject = resolvedSubject.takeUnless { it.isBlank() || it == "(no subject)" } ?: tr("(제목 없음)")
    val folderAccountId = message.str("account_id")
    val folderAccount = mail?.accounts?.firstOrNull { it.id == folderAccountId }
    val accountFolders = folderAccountId.takeIf { it.isNotBlank() }?.let { mail?.folders?.get(it) }.orEmpty()
    val foldersLoaded = folderAccountId.isBlank() || mail?.folders?.containsKey(folderAccountId) == true
    LaunchedEffect(mail, folderAccountId, foldersLoaded) {
        if (mail != null && folderAccount != null && !foldersLoaded) {
            try {
                mail.fetchFolders(folderAccountId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Labels fall back to path segments when the folder list is unavailable.
            }
        }
    }
    val folders = remember(message, message.str("folder_paths"), message.str("folder"), accountFolders, folderAccount) {
        readerFolderLabels(message, accountFolders, folderAccount)
    }
    val categoryLabel = remember(message.str("category")) { readerCategoryLabel(message) }
    var shown by remember(message.id, body) { mutableStateOf(body) }
    val imagePolicyRevision = mail?.remoteImageRevision ?: 0
    val imageGrantRevision = mail?.remoteImageGrantRevision ?: 0
    DisposableEffect(mail, message.id, message.str("from_email")) {
        val release = mail?.watchReaderBody(message) ?: {}
        onDispose { release() }
    }
    LaunchedEffect(mail, message.id, imagePolicyRevision, imageGrantRevision, body) {
        val box = mail ?: return@LaunchedEffect
        val oneTime = box.hasOneTimeRemoteImageGrant(message.id)
        if (!remoteImageBodyStale(shown, box.prefs, message.str("from_email"), oneTime)) return@LaunchedEffect
        try {
            val fresh = box.loadReaderBodyForPolicy(message)
            if (fresh !== shown) shown = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep policy-gated content; a later policy revision or retry can refresh it.
        }
    }
    val files = remember(shown) { attachmentFiles(message.id, shown) }
    val (saving, save) = attachmentSaveAction(api, files)
    var destination by remember { mutableStateOf<String?>(null) }
    var plain by remember { mutableStateOf(false) }
    var retrying by remember { mutableStateOf(false) }
    var retryError by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf(false) }
    var selectAll by remember { mutableStateOf(false) }
    var showSpamExplain by remember(message.id) { mutableStateOf(false) }
    var matchCase by rememberSaveable(message.id) { mutableStateOf(false) }
    var handledCommand by remember(message.id) { mutableIntStateOf(findCommand) }
    val darkTheme = MaterialTheme.colorScheme.surface.luminance() < .35f
    val darkEnabled = mail?.prefs?.optBoolean("darkEmailBodies", true) ?: true
    val localDark = rememberSaveable(darkEnabled) { mutableStateOf(darkEnabled) }
    var darkBody by (readerDarkState ?: localDark)
    val empty = shown.str("html").isBlank() && shown.str("text").isBlank()
    var contrastFallback by remember(shown, plain, darkBody) { mutableStateOf(false) }
    LaunchedEffect(contrastFallback, shown, darkBody) { onDarkRefused?.invoke(contrastFallback) }
    val wantDark = darkTheme && darkBody && !contrastFallback && !shown.optBoolean("lightOnly")
    val lightPaper = darkTheme && !wantDark
    val paper = if (lightPaper) remember { lightColorScheme() } else MaterialTheme.colorScheme
    val translation = rememberAiTranslation(api, message, shown, plain)
    LaunchedEffect(translation.access) { onAssistantAccess?.invoke(translation.access) }
    val displayed = translation.body
    val notifyTitle by rememberUpdatedState(onTranslatedTitle)
    DisposableEffect(translation.subject) {
        notifyTitle?.invoke(translation.subject?.takeIf { it.isNotBlank() })
        onDispose { notifyTitle?.invoke(null) }
    }
    val proxyAllowed = remember(mail, mail?.prefs, message.id, message.str("from_email"), imageGrantRevision) {
        mail?.let { box ->
            remoteImageProxyAllowed(box.prefs, message.str("from_email"), box.hasOneTimeRemoteImageGrant(message.id))
        } ?: true
    }
    val allowProxy = shown.optBoolean("remoteImagesProxied") && !shown.optBoolean("remoteImagesBlocked") && proxyAllowed
    val scroll = rememberLazyListState()
    val html = displayed.str("html")
    val darkCss = displayed.str("darkCss")
    val lightOnly = shown.optBoolean("lightOnly")
    var htmlFailed by remember(html, darkCss, lightOnly, allowProxy) { mutableStateOf(false) }
    val showDocument = !plain && !empty && !htmlFailed && html.isNotBlank() && (search.isBlank() || !matchCase)
    // An envelope change must drop the previous WebView immediately, before a
    // coroutine starts building the replacement (including on an image revoke).
    val document by key(html, darkCss, lightOnly, showDocument, wantDark, paper, allowProxy) {
        produceState<String?>(null) {
            if (!showDocument) return@produceState
            fun color(value: Color) = "#%06x".format(value.toArgb() and 0xffffff)
            val prepared = withContext(Dispatchers.Default) {
                if (html.length > 8_000_000 || html.count { it == '<' } > 50_000) return@withContext null
                try {
                    mailHtmlDocument(html, message.id, allowProxy, wantDark, darkCss,
                        lightOnly, color(paper.surface), color(paper.onSurface), color(paper.primary))
                } catch (_: IllegalArgumentException) { null }
            }
            if (prepared.isNullOrBlank()) htmlFailed = true else value = prepared
        }
    }
    // Text-only mail, case-sensitive search, and devices without a usable WebView keep
    // the selectable native reader. Do not parse a rich document twice on open.
    val text = displayed.str("text")
    val snippet = displayed.str("snippet").ifBlank { message.str("snippet") }
    val blocks by key(html, text, snippet, paper, plain, allowProxy, empty, showDocument, selectAll) {
        produceState<List<ReaderBlock>?>(null) {
            if (empty && !plain || showDocument && !selectAll) {
                value = emptyList()
                return@produceState
            }
            val result = withContext(Dispatchers.Default) {
                readerBlocks(if (plain) "" else html, text, snippet, message.id,
                    allowProxy, paper.primary, paper.surface, paper.onSurface) { destination = it }
            }
            if (!showDocument && wantDark && paper.surface.luminance() < .35f &&
                readerContrastIssue(result, paper.surface, paper.onSurface)) contrastFallback = true
            value = result
        }
    }
    val fullText = remember(blocks, shown, plain) {
        blocks?.let { readerBodyText(it) }.orEmpty().ifBlank {
            if (plain) shown.str("text") else shown.str("text").ifBlank { shown.str("snippet") }
        }
    }
    val plainSource = remember(displayed) {
        displayed.str("text").ifBlank { displayed.str("snippet") }
    }
    val plainFallback = displayed.str("html").isBlank()
    val plainTruncated = (plain || plainFallback) && plainSource.length > READER_MAX_TEXT
    var fullPlainView by remember(message.id, plainSource) { mutableStateOf(false) }
    val saveFullPlain = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = plainSource
        if (uri != null && text.isNotEmpty()) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) {
                        tr("파일을 열 수 없습니다.")
                    }.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(context, tr("파일을 저장했습니다."), Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(context, tr("파일을 저장하지 못했습니다."), Toast.LENGTH_SHORT).show()
            }
        }
    }
    val tables = remember(blocks) {
        buildMap<Int, ReaderTableState> {
            blocks.orEmpty().forEachIndexed { index, block ->
                val group = (block as? ReaderText)?.table?.group
                if (group != null) getOrPut(group) { ReaderTableState(index) }
            }
        }
    }
    val searchResult = remember(blocks, search, matchCase) {
        readerSearch(blocks.orEmpty(), search, matchCase)
    }
    val documentFind = remember(document, search, showDocument) {
        if (showDocument && document != null && search.isNotBlank()) MailDocumentFind(search) else null
    }
    // Compose the document even when a long sender card fills the initial viewport.
    LaunchedEffect(documentFind) {
        if (documentFind != null) scroll.scrollToItem(1)
    }
    val matches = searchResult.matches
    var position by remember(search, matchCase, blocks) { mutableIntStateOf(0) }
    val match = matches.getOrNull(position)
    LaunchedEffect(search, matchCase, match) {
        val firstBlock = match?.parts?.firstOrNull()?.first
        if (firstBlock != null) scroll.scrollToItem(firstBlock + if (plainTruncated) 2 else 1)
    }
    val count = documentFind?.count ?: matches.size
    fun move(step: Int) {
        if (documentFind != null) documentFind.move(step > 0)
        else if (matches.isNotEmpty()) position = (position + step + matches.size) % matches.size
    }
    LaunchedEffect(findCommand, count) {
        if (findCommand != handledCommand) {
            val step = if (findCommand > handledCommand) 1 else -1
            handledCommand = findCommand
            move(step)
        }
    }
    Column(modifier.fillMaxSize()) {
        if (search.isNotBlank()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val counter = when {
                        count < 0 || (showDocument && document == null) -> tr("검색 중…")
                        count == 0 -> tr("일치하는 내용이 없습니다.")
                        else -> "${(documentFind?.position ?: position) + 1} / $count${if (searchResult.truncated) "+" else ""}"
                    }
                    Text(counter, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton({ matchCase = !matchCase }, Modifier.semantics {
                        contentDescription = tr("대소문자 구분")
                    }) {
                        Text("Aa", fontWeight = if (matchCase) FontWeight.Bold else FontWeight.Normal,
                            textDecoration = if (matchCase) TextDecoration.Underline else null,
                            color = if (matchCase) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    BarIcon(Icons.Outlined.KeyboardArrowUp, tr("이전 검색 결과"), count > 1) {
                        move(-1)
                    }
                    BarIcon(Icons.Outlined.KeyboardArrowDown, tr("다음 검색 결과"), count > 1) {
                        move(1)
                    }
                }
                if (searchResult.truncated) Text(tr("검색 결과가 2,000개를 넘어 앞부분만 표시됩니다."),
                    Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (mail != null) {
            AssistParityPinnedResults(mail, message.id, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        SelectionContainer {
        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 48.dp)) {
            item {
                DisableSelection {
                SenderInfo(
                    mail = mail, message = message, body = shown,
                    subjectText = translation.subject ?: subject,
                    folders = folders, categoryLabel = categoryLabel,
                    tags = if (showHeaderTags) mail?.tags?.get(message.id) else null,
                    onCompose = onCompose, canSave = !saving, onHeaders = { headers = true },
                    plain = plain, togglePlain = { plain = !plain },
                    darkBody = if (darkTheme) darkBody else null, toggleDark = { darkBody = !darkBody },
                    onSaveRaw = { save("/mail/messages/${encode(message.id)}/raw.eml", "${subject.take(72)}.eml") },
                    canSelectAll = showDocument || (blocks != null && fullText.isNotBlank()),
                    onSelectAll = { selectAll = true },
                    contrastFallback = contrastFallback,
                    onSpamExplain = mail?.let { { showSpamExplain = true } },
                    onStar = onStar, star = message.starred
                )
                thread()
                if (mail != null && showHeaderTags && canClassifyMessage(translation.access, message, mail.prefs, folderAccount)) {
                    AiClassifyNotice(mail, message)
                }
                TranslationControls(translation)
                if (!plain) MessageImageControls(api, mail, message, shown) { shown = it }
                if (files.isNotEmpty()) AttachmentList(api, message.id, files, !saving, save)
                Spacer(Modifier.height(16.dp))
                if (!empty && (if (showDocument) document == null else blocks == null))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            if (plainTruncated) item(key = "plain-truncated") {
                DisableSelection {
                    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(tr("본문이 길어 앞부분만 표시됩니다. 전체 텍스트를 페이지로 보거나 파일로 저장할 수 있습니다."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton({ fullPlainView = true }) { Text(tr("전체 텍스트 보기")) }
                                TextButton({ saveFullPlain.launch("mailflow-message.txt") }) { Text(tr("파일로 저장")) }
                            }
                        }
                    }
                }
            }
            val rendered = document
            if (showDocument && rendered != null) item(key = "mail-document") {
                DisableSelection {
                    MailHtmlView(rendered, api, message.id, allowProxy,
                        onLink = { destination = it }, onFailure = { htmlFailed = true }, find = documentFind)
                }
            }
            if (!showDocument) itemsIndexed(blocks.orEmpty()) { index, block ->
                val paperPadding = if (lightPaper) 12.dp else 0.dp
                val blockMatches = remember(matches, index) {
                    matches.mapIndexedNotNull { matchIndex, item ->
                        item.parts.firstOrNull { it.first == index }?.let { matchIndex to it.second }
                    }
                }
                val currentMatch = position.takeIf { it in matches.indices }
                Box(Modifier.fillMaxWidth().background(paper.surface).padding(
                    start = paperPadding, end = paperPadding, top = if (index == 0) paperPadding else 0.dp,
                    bottom = if (index == blocks.orEmpty().lastIndex) paperPadding else 0.dp)) {
                    CompositionLocalProvider(LocalContentColor provides paper.onSurface) {
                        when (block) {
                            is ReaderImage -> DisableSelection {
                                InlineImage(api, block) { destination = it }
                            }
                            is ReaderText -> ReaderParagraph(block, blockMatches, currentMatch,
                                paper, block.table?.let { tables[it.group] }, index)
                        }
                    }
                }
            }
            if (empty && !plain) {
                item {
                    DisableSelection {
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(tr("메시지 내용을 찾을 수 없습니다."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (retryError.isNotBlank()) Text(retryError, color = MaterialTheme.colorScheme.error)
                        if (retrying) LinearProgressIndicator(Modifier.fillMaxWidth())
                        OutlinedButton(onClick = {
                            retryError = ""
                            val retry = onRetryBody
                            if (retry != null) retry() else scope.launch {
                                retrying = true
                                try {
                                    val next = api.request("GET", "/mail/messages/${encode(message.id)}/body") as JSONObject
                                    shown = next
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    retryError = e.userMessage()
                                } finally {
                                    retrying = false
                                }
                            }
                        }, enabled = !retrying) { Text(tr("다시 시도")) }
                    }
                    }
                }
            }
        }
        }
    }
    if (headers) HeaderDialog(api, message, onSubjectResolved = { resolvedSubject = it; onSubjectResolved(it) }) {
        headers = false
    }
    if (selectAll && blocks != null) SelectAllDialog(fullText) { selectAll = false }
    if (fullPlainView) PagedTextDialog(tr("전체 텍스트"), plainSource, { fullPlainView = false }) {
        saveFullPlain.launch("mailflow-message.txt")
    }
    destination?.let { target ->
        LinkDialog(target, onCompose, mail) { destination = null }
    }
    if (showSpamExplain && mail != null) {
        SpamExplanation(mail, message.id) { showSpamExplain = false }
    }
}

@Composable
private fun TranslationControls(state: AiTranslationState) {
    if (state.available) {
        AiTranslationControls(state)
        return
    }
    val meaningful = state.saved || state.loadFailed || state.generationFailed ||
        state.syncFailed || state.generating || state.retry
    if (!meaningful) return
    val task = state.task
    // The shared controls row prints the unavailable explanation whenever AI status is known,
    // even without a translation request. Keep saved translations and failures usable without
    // showing that unsolicited notice on every message.
    FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.saved) TextButton(state::toggle, enabled = !task.busy && !state.retry) {
            Text(if (state.translated) tr("원문 보기") else tr("번역문 보기"))
        }
        if (state.generating) {
            Text(state.progress, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelMedium)
            TextButton({ task.cancel() }) { Text(tr("중지")) }
        } else if (state.retry) {
            TextButton(state::retrySave, enabled = !task.busy) { Text(tr("번역 저장 다시 시도")) }
        }
        if (state.loadFailed) {
            Text(tr("번역을 서버와 동기화하지 못했습니다."), Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(state::lookup, enabled = !task.busy) { Text(tr("번역 상태 다시 확인")) }
        }
        if (state.generationFailed) {
            Text(tr("이 메일을 번역하지 못했습니다."), Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (state.syncFailed) {
            Text(tr("번역을 서버와 동기화하지 못했습니다."), Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (!state.retry) TextButton(state::toggle, enabled = !task.busy) { Text(tr("다시 시도")) }
        }
    }
    ToolProgress(task)
}

internal const val READER_TABLE_ORIGINAL_CELL_WIDTH_DP = 120f
internal const val READER_TABLE_MIN_FONT_SCALE = 0.7f

internal fun readerTableUnitWidth(availableWidth: Dp, columns: Int, originalWidth: Boolean): Dp {
    if (columns <= 0) return availableWidth
    val exact = availableWidth / columns
    return if (originalWidth) exact.coerceAtLeast(READER_TABLE_ORIGINAL_CELL_WIDTH_DP.dp) else exact
}

internal fun readerTableFontScale(cellWidth: Dp): Float =
    (cellWidth.value / READER_TABLE_ORIGINAL_CELL_WIDTH_DP).coerceIn(READER_TABLE_MIN_FONT_SCALE, 1f)

internal fun readerTableHasOverflow(availableWidth: Dp, columns: Int): Boolean =
    columns > 0 && availableWidth / columns < READER_TABLE_ORIGINAL_CELL_WIDTH_DP.dp

private fun readerTableCellStyle(base: androidx.compose.ui.text.TextStyle, scale: Float): androidx.compose.ui.text.TextStyle {
    if (scale >= 1f) return base
    val size = base.fontSize.value * scale
    return base.copy(fontSize = size.sp, lineHeight = (size * 1.35f).sp)
}

private class ReaderTableState(val firstRow: Int) {
    val scroll = ScrollState(0)
    var originalWidth by mutableStateOf(false)
}

@Composable
private fun ReaderParagraph(block: ReaderText, matches: List<Pair<Int, IntRange>>, currentMatch: Int?,
                           colors: ColorScheme, tableState: ReaderTableState?, index: Int) {
    val marked = remember(matches, currentMatch, block, colors) {
        if (matches.isEmpty()) block.value else AnnotatedString.Builder(block.value).apply {
            for ((matchIndex, range) in matches) {
                if (range.first < 0 || range.last >= block.value.length) continue
                val style = if (matchIndex == currentMatch) SpanStyle(colors.onPrimary, background = colors.primary)
                    else SpanStyle(colors.onTertiaryContainer, background = colors.tertiaryContainer)
                addStyle(style, range.first, range.last + 1)
            }
        }.toAnnotatedString()
    }
    val currentRange = matches.firstOrNull { it.first == currentMatch }?.second
    val table = block.table
    if (table == null || tableState == null) {
        BodyText(marked, block.alignment, currentRange?.first, Modifier.fillMaxWidth(),
            MaterialTheme.typography.bodyLarge.withReaderDirection(block.direction))
    } else BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scroll = tableState.scroll
        val originalWidth = tableState.originalWidth
        val unit = readerTableUnitWidth(maxWidth, table.columns, originalWidth)
        val tableWidth = if (originalWidth) unit * table.columns else maxWidth
        val canOverflow = readerTableHasOverflow(maxWidth, table.columns)
        val fontScale = if (originalWidth) 1f else readerTableFontScale(unit)
        val density = LocalDensity.current
        val activeCell = currentRange?.let { range ->
            table.cells.firstOrNull { range.first >= it.start && range.first < it.end }
        }
        LaunchedEffect(activeCell, scroll.maxValue, unit) {
            if (scroll.maxValue <= 0) {
                if (scroll.value != 0) scroll.scrollTo(0)
            } else if (activeCell != null) {
                val target = with(density) { (unit * activeCell.column).roundToPx() }
                scroll.animateScrollTo(target.coerceIn(0, scroll.maxValue))
            }
        }
        Column(Modifier.fillMaxWidth()) {
            if (canOverflow && tableState.firstRow == index) DisableSelection {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.End) {
                    FilterChip(
                        selected = originalWidth,
                        onClick = { tableState.originalWidth = !originalWidth },
                        label = { Text(tr("원래 너비")) },
                    )
                }
            }
            Row(Modifier.horizontalScroll(scroll).width(tableWidth).height(IntrinsicSize.Min)
                .border(.5.dp, colors.outlineVariant)) {
                var col = 0
                for (cell in table.cells) {
                    if (col < cell.column) Spacer(Modifier.width(unit * (cell.column - col)))
                    val localCurrent = currentRange?.let { range ->
                        if (range.first < cell.end && range.last >= cell.start) {
                            maxOf(range.first, cell.start) - cell.start
                        } else null
                    }
                    val horizontalPad = if (originalWidth) 12.dp else (unit / 8).coerceIn(2.dp, 12.dp)
                    val verticalPad = if (originalWidth) 8.dp else 6.dp
                    val baseStyle = if (cell.header) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium
                    BodyText(marked.subSequence(cell.start, cell.end), cell.alignment, localCurrent,
                        Modifier.width(unit * cell.span).fillMaxHeight()
                            .background(if (cell.header) colors.surfaceContainer else colors.surface)
                            .border(.5.dp, colors.outlineVariant).padding(horizontal = horizontalPad, vertical = verticalPad),
                        readerTableCellStyle(baseStyle, fontScale).withReaderDirection(cell.direction))
                    col = cell.column + cell.span
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BodyText(marked: AnnotatedString, alignment: TextAlign, current: Int?, modifier: Modifier,
                     style: androidx.compose.ui.text.TextStyle) {
    val reveal = remember { BringIntoViewRequester() }
    var matchBounds by remember(current, marked) { mutableStateOf<Rect?>(null) }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var hoveredLink by remember { mutableStateOf<String?>(null) }
    val tooltipState = rememberTooltipState()
    LaunchedEffect(matchBounds) {
        matchBounds?.let { bounds -> reveal.bringIntoView(bounds) }
    }
    LaunchedEffect(hoveredLink) {
        if (hoveredLink == null) {
            tooltipState.dismiss()
        } else {
            try {
                tooltipState.show()
            } catch (e: CancellationException) {
                throw e
            }
        }
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(spacingBetweenTooltipAndAnchor = 0.dp),
        tooltip = {
            val target = hoveredLink
            if (target != null) PlainTooltip { Text(target) }
        },
        state = tooltipState,
        enableUserInput = false,
        focusable = false,
    ) {
        Text(marked,
            modifier = modifier.bringIntoViewRequester(reveal).pointerInput(marked) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Enter, PointerEventType.Move -> {
                                if (event.changes.any { it.pressed }) {
                                    hoveredLink = null
                                } else {
                                    val position = event.changes.firstOrNull()?.position
                                    val offset = position?.let { layoutResult?.getOffsetForPosition(it) }
                                    hoveredLink = offset?.let { readerLinkAt(marked, it) }
                                }
                            }
                            PointerEventType.Exit -> hoveredLink = null
                            else -> Unit
                        }
                    }
                }
            },
            textAlign = alignment,
            style = style,
            onTextLayout = { layout ->
                layoutResult = layout
                if (current != null && current in marked.indices) matchBounds = layout.getBoundingBox(current)
            })
    }
}

@Composable
private fun InlineImage(api: MailApi, image: ReaderImage, link: (String) -> Unit) {
    var zoom by remember(image) { mutableStateOf(false) }
    var failed by remember(image) { mutableStateOf(false) }
    val picture by produceState<MailPicture?>(null, image) {
        value = null
        try { value = readerPicture(api, image) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val decoded = picture
    val description = image.alt.ifBlank { tr("본문 이미지") }
    when {
        decoded != null -> {
            val target = image.link
            val shape = if (image.width != null) Modifier.widthIn(max = image.width.dp) else Modifier
            val size = shape.fillMaxWidth().padding(vertical = 6.dp).heightIn(min = 48.dp, max = 640.dp)
                .aspectRatio(decoded.width.toFloat() / decoded.height.coerceAtLeast(1))
            if (zoom) Spacer(size)
            else MailPictureView(decoded, description, size.clickable { if (target != null) link(target) else zoom = true })
            if (zoom) Dialog({ zoom = false }, DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxSize()) {
                    Box {
                        ZoomableImage(decoded, description)
                        FilledTonalIconButton({ zoom = false }, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                            Icon(Icons.Outlined.Close, tr("이미지 닫기"))
                        }
                    }
                }
            }
        }
        failed -> Text(tr("이미지 표시 실패 · {1}", description), style = MaterialTheme.typography.bodySmall)
        else -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
    }
}

private fun addresses(value: Any?, compact: Boolean = false): String {
    val data = when (value) {
        is JSONArray -> value
        is String -> runCatching { JSONArray(value) }.getOrNull() ?: return value
        else -> return ""
    }
    return (0 until data.length()).joinToString(", ") { i ->
        val item = data.optJSONObject(i) ?: return@joinToString data.optString(i)
        val name = item.str("name")
        val email = item.str("email").ifBlank { item.str("address") }
        when {
            name.isBlank() -> email
            compact || email.isBlank() -> name
            else -> "$name <$email>"
        }
    }
}

private fun identity(name: String, email: String): String = when {
    name.isBlank() -> email
    email.isBlank() -> name
    else -> "$name <$email>"
}

@Composable
private fun SenderIdentity(sender: String, email: String) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Column {
        Text(sender, style = MaterialTheme.typography.titleSmall)
        if (email.isNotBlank() && email != sender) {
            Text(email, style = small, color = muted)
        }
    }
}

@Composable
private fun SenderDate(
    date: String, accountName: String, account: String, accountColor: Color?, compact: Boolean
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    Column(
        if (compact) Modifier.fillMaxWidth().padding(top = 2.dp) else Modifier,
        horizontalAlignment = if (compact) Alignment.Start else Alignment.End
    ) {
        Text(date, style = small, color = muted)
        if (accountName.isNotBlank() || account.isNotBlank() && !compact) {
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(6.dp).background(accountColor ?: MaterialTheme.colorScheme.primary, CircleShape))
                Text(accountName.ifBlank { account }, style = small, color = muted, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SenderInfo(
    mail: Mailbox?, message: JSONObject, body: JSONObject, subjectText: String,
    folders: List<String>, categoryLabel: String?, tags: List<JSONObject>?,
    onCompose: (String) -> Unit, canSave: Boolean,
    onHeaders: () -> Unit, plain: Boolean, togglePlain: () -> Unit, darkBody: Boolean?, toggleDark: () -> Unit,
    onSaveRaw: () -> Unit, canSelectAll: Boolean, onSelectAll: () -> Unit, contrastFallback: Boolean,
    onSpamExplain: (() -> Unit)?, onStar: (() -> Unit)?, star: Boolean
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val email = message.str("from_email")
    val sender = message.sender
    val to = message.opt("to_addresses")
    val cc = message.opt("cc_addresses")
    val bcc = body.opt("bccAddresses")
    val account = message.str("account_email")
    val accountName = message.str("account_name")
    val accountLabel = accountName.takeIf { it.isNotBlank() && it != account }?.let { "$it <$account>" } ?: account
    val accountColor = parseReaderColor(message.str("account_color"))
    val via = identity(body.str("senderName"), body.str("senderEmail"))
    val forwarded = identity(body.str("forwardedFromName"), body.str("forwardedFromEmail"))
    val forwardedVia = body.str("forwardedVia")
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    val clock = mail?.prefs?.str("timeFormat").orEmpty()
    val dateText = messageDate(message.str("date"), clock = clock)
    Surface(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(Modifier.weight(1f)) {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SelectionContainer {
                            Text(subjectText, style = MaterialTheme.typography.titleLarge)
                        }
                        for (label in folders) M3ReaderChip(label)
                        categoryLabel?.let {
                            M3ReaderChip(it, containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        SpamAutoBadge(message, onClick = onSpamExplain)
                        if (mail != null) GtdMessageHeader(mail, message, Modifier.padding(vertical = 2.dp))
                    }
                    tags?.takeIf { it.isNotEmpty() }?.let { TagLabels(it, Modifier.padding(top = 4.dp)) }
                }
                if (onStar != null) {
                    IconButton(onClick = onStar, modifier = Modifier.size(48.dp)) {
                        Icon(if (star) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            if (star) tr("별표 삭제") else tr("별표 추가"),
                            tint = if (star) MaterialTheme.colorScheme.primary else muted)
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compactSender = maxWidth < 560.dp
                Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable { expanded = !expanded }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    if (mail != null) MailAvatar(mail, message, sender)
                    else Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) { Text(initial(sender), style = MaterialTheme.typography.titleMedium) }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        if (compactSender) {
                            SenderIdentity(sender, email)
                        } else {
                            Row(verticalAlignment = Alignment.Top) {
                                Column(Modifier.weight(1f)) { SenderIdentity(sender, email) }
                                SenderDate(dateText, accountName, account, accountColor, compact = false)
                            }
                        }
                        if (via.isNotBlank()) {
                            Text("${tr("경유")}  $via", style = small, color = muted)
                        }
                        if (forwarded.isNotBlank()) {
                            Text("${tr("원래 발신자")}  $forwarded" + forwardedVia.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                                style = small, color = muted)
                        }
                        val recipients = addresses(to, compact = true).ifBlank { account }
                        if (recipients.isNotBlank()) Text(tr("받는 사람  {1}", recipients), style = small,
                            color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val ccText = addresses(cc, compact = true)
                        if (ccText.isNotBlank()) {
                            Text(tr("참조  {1}", ccText), style = small, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        val bccText = addresses(bcc, compact = true)
                        if (bccText.isNotBlank()) {
                            Text(tr("숨은참조  {1}", bccText), style = small, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (contrastFallback) {
                            Text(tr("텍스트를 읽기 어렵게 만들지 않고는 이 이메일을 어둡게 표시할 수 없습니다"),
                                style = small, color = muted)
                        }
                    }
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        if (expanded) tr("상세 정보 접기") else tr("상세 정보 펼치기"), tint = muted)
                }
                if (compactSender) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                    SenderDate(dateText, accountName, account, accountColor, compact = true)
                }
                }
            }
            AnimatedVisibility(expanded) {
                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(16.dp)) {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val details = buildList {
                                    add(tr("보낸 사람") to identity(sender, email).ifBlank { email })
                                    if (via.isNotBlank()) add(tr("경유") to via)
                                    if (forwarded.isNotBlank()) add(tr("원래 발신자") to
                                        forwarded + forwardedVia.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty())
                                    add(tr("답장 주소") to addresses(message.opt("reply_to")))
                                    add(tr("받는 사람") to addresses(to).ifBlank { account })
                                    add(tr("참조") to addresses(cc))
                                    add(tr("숨은참조") to addresses(bcc))
                                    add(tr("계정") to accountLabel)
                                    add(tr("날짜") to messageDate(message.str("date"), full = true, clock = clock))
                                }
                                for ((label, detail) in details) if (detail.isNotBlank()) {
                                    Text("$label  $detail", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        FlowRow {
                            if (email.isNotBlank()) TextButton({ onCompose(email) }) { Text(tr("새 메일 쓰기")) }
                            TextButton(onHeaders) { Text(tr("메일 헤더")) }
                            TextButton(onClick = onSaveRaw, enabled = canSave) { Text(tr("원본 저장 (.eml)")) }
                            if (darkBody != null) TextButton(toggleDark, enabled = !contrastFallback) {
                                Icon(if (darkBody) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, null)
                                Spacer(Modifier.width(6.dp))
                                Text(when {
                                    contrastFallback -> tr("텍스트를 읽기 어렵게 만들지 않고는 이 이메일을 어둡게 표시할 수 없습니다")
                                    darkBody -> tr("밝은 본문")
                                    else -> tr("어두운 본문")
                                })
                            }
                            if (body.str("text").isNotBlank() && body.str("html").isNotBlank()) {
                                TextButton(togglePlain) { Text(if (plain) tr("서식 있는 본문") else tr("일반 텍스트")) }
                            }
                            TextButton(onClick = onSelectAll, enabled = canSelectAll) { Text(tr("본문 전체 선택")) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HeaderDialog(api: MailApi, message: JSONObject, onSubjectResolved: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var headers by remember { mutableStateOf<String?>(null) }
    var dialogSubject by remember { mutableStateOf(message.str("subject")) }
    var error by remember { mutableStateOf("") }
    var rawView by remember { mutableStateOf(false) }
    val saveHeaders = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = headers
        if (uri != null && !text.isNullOrEmpty()) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(context, tr("파일을 저장했습니다."), Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(context, tr("파일을 저장하지 못했습니다."), Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(message.id) {
        try {
            if (api.demo) {
                val raw = listOfNotNull(
                    "From: ${identity(message.str("from_name"), message.str("from_email"))}",
                    "To: ${addresses(message.opt("to_addresses"))}",
                    "Cc: ${addresses(message.opt("cc_addresses"))}".takeIf { addresses(message.opt("cc_addresses")).isNotBlank() },
                    "Reply-To: ${addresses(message.opt("reply_to"))}".takeIf { addresses(message.opt("reply_to")).isNotBlank() },
                    "Subject: ${message.subject}",
                    "Date: ${message.str("date")}",
                    "Message-ID: ${message.str("message_id")}"
                ).joinToString("\n")
                headers = raw
            } else {
                val response = api.request("GET", "/mail/messages/${encode(message.id)}/headers") as JSONObject
                headers = response.str("headers")
                val resolved = response.str("subject").trim()
                if (resolved.isNotBlank() && resolved != "(no subject)") {
                    dialogSubject = resolved
                    if (resolved != message.str("subject")) onSubjectResolved(resolved)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
    }
    val raw = headers
    val parsedResult = remember(raw) { raw?.let(::parseRawHeadersResult) }
    val parsed = parsedResult?.fields.orEmpty()
    val displayTruncated = parsedResult?.truncated == true
    AlertDialog(
        onDismissRequest = close,
        title = {
            Column {
                Text(tr("메일 헤더"))
                val shownSubject = dialogSubject.takeUnless { it.isBlank() || it == "(no subject)" }
                    ?: parsed.firstOrNull { it.key.equals("Subject", true) }?.value
                if (!shownSubject.isNullOrBlank()) {
                    Text(shownSubject, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        text = {
            when {
                error.isNotEmpty() -> Text(error, color = MaterialTheme.colorScheme.error)
                raw == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(tr("헤더 로드 중…"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                parsed.isNotEmpty() -> Column {
                    if (displayTruncated) {
                        Text(tr("헤더가 길어 일부 필드만 표시됩니다. 전체 헤더 보기 또는 파일로 저장으로 전체 내용을 확인하세요."),
                            Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SelectionContainer {
                        Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 420.dp)) {
                            parsed.forEachIndexed { index, field ->
                                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                                Text(field.key, style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(field.value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                            }
                        }
                    }
                }
                else -> SelectionContainer {
                    Text(raw.ifBlank { tr("사용 가능한 헤더가 없습니다.") },
                        Modifier.verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } },
        dismissButton = {
            val copySource = raw
            if (copySource != null && copySource.isNotBlank()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({
                        val copied = copyOrSaveSensitiveText(context, copySource) {
                            saveHeaders.launch("mailflow-headers.txt")
                        }
                        if (copied && Build.VERSION.SDK_INT < 33) {
                            Toast.makeText(context, tr("헤더를 복사했습니다."), Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(tr("헤더 복사")) }
                    TextButton({ saveHeaders.launch("mailflow-headers.txt") }) { Text(tr("파일로 저장")) }
                    TextButton({ rawView = true }) { Text(tr("전체 헤더 보기")) }
                }
            }
        })
    if (rawView && raw != null) {
        PagedTextDialog(tr("메일 헤더"), raw, { rawView = false }) {
            saveHeaders.launch("mailflow-headers.txt")
        }
    }
}

internal fun copySensitiveText(context: Context, text: String): Boolean {
    val clip = ClipData.newPlainText("MailFlow", text)
    clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    return runCatching {
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(clip)
    }.isSuccess
}

internal fun copyOrSaveSensitiveText(context: Context, text: String, onSave: () -> Unit): Boolean {
    val copied = copySensitiveText(context, text)
    if (!copied) {
        Toast.makeText(context, tr("복사하지 못했습니다. 파일로 저장합니다."), Toast.LENGTH_SHORT).show()
        onSave()
    }
    return copied
}

@Composable
internal fun PagedTextDialog(title: String, text: String, close: () -> Unit, onSave: (() -> Unit)? = null) {
    val context = LocalContext.current
    val chunks = remember(text) { readerTextChunks(text) }
    var page by remember(text) { mutableIntStateOf(0) }
    val safePage = page.coerceIn(0, (chunks.lastIndex).coerceAtLeast(0))
    val chunk = chunks.getOrElse(safePage) { "" }
    AlertDialog(
        onDismissRequest = close,
        title = {
            Column {
                Text(title)
                if (chunks.size > 1) Text("${safePage + 1} / ${chunks.size}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            SelectionContainer {
                Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(chunk.ifBlank { tr("표시할 내용이 없습니다.") },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({
                    val success = copySensitiveText(context, chunk)
                    if (!success || Build.VERSION.SDK_INT < 33) {
                        Toast.makeText(context, if (success) tr("복사했습니다.") else tr("복사하지 못했습니다."),
                            Toast.LENGTH_SHORT).show()
                    }
                }) { Text(tr("복사")) }
                if (onSave != null) TextButton({
                    onSave()
                    close()
                }) { Text(tr("파일로 저장")) }
                TextButton(close) { Text(tr("닫기")) }
            }
        },
        dismissButton = {
            Row {
                TextButton({ page = (safePage - 1).coerceAtLeast(0) }, enabled = safePage > 0) { Text(tr("이전")) }
                TextButton({ page = (safePage + 1).coerceAtMost(chunks.lastIndex.coerceAtLeast(0)) },
                    enabled = safePage < chunks.lastIndex) { Text(tr("다음")) }
            }
        }
    )
}

@Composable
private fun SelectAllDialog(text: String, close: () -> Unit) {
    val context = LocalContext.current
    var value by remember(text) {
        mutableStateOf(TextFieldValue(text, selection = TextRange(0, text.length)))
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("본문 전체 선택")) },
        text = {
            Box(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                BasicTextField(
                    value = value,
                    onValueChange = { value = it },
                    readOnly = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton({
                val clip = ClipData.newPlainText("MailFlow", text)
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                val success = runCatching {
                    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(clip)
                }.isSuccess
                if (!success || Build.VERSION.SDK_INT < 33) {
                    Toast.makeText(context, if (success) tr("복사했습니다.") else tr("복사하지 못했습니다"),
                        Toast.LENGTH_SHORT).show()
                }
                if (success) close()
            }) { Text(tr("복사")) }
        },
        dismissButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

@Composable
private fun LinkDialog(target: String, onCompose: (String) -> Unit, mail: Mailbox?, close: () -> Unit) {
    val context = LocalContext.current
    val web = target.startsWith("https://", true) || target.startsWith("http://", true)
    val mailto = target.startsWith("mailto:", true)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (web) tr("외부 링크를 열까요?") else tr("이 주소로 메일을 쓸까요?")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("실제 이동 주소"), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer { Text(target, Modifier.verticalScroll(rememberScrollState())) }
            }
        },
        confirmButton = {
            TextButton({
                close()
                when {
                    web -> {
                        val intent = Intent(Intent.ACTION_VIEW, target.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
                        runCatching { context.startActivity(intent) }.onFailure {
                            Toast.makeText(context, tr("링크를 열 수 없습니다."), Toast.LENGTH_SHORT).show()
                        }
                    }
                    mailto && mail != null -> mail.openMailtoTarget(target)
                    mailto -> parseMailtoDraft(target)?.to?.firstOrNull()?.let(onCompose)
                    else -> onCompose(target)
                }
            }) { Text(if (web) tr("열기") else tr("메일 쓰기")) }
        },
        dismissButton = { TextButton(close) { Text(tr("취소")) } }
    )
}
