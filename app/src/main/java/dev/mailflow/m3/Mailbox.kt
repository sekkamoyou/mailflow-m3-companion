package dev.mailflow.m3

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

enum class Page {
    MAIL, ACCOUNTS, CONTACTS, SETTINGS, SCHEDULED, ADMIN, DIAGNOSTICS, PROFILE, FOLDERS,
    RULES, SPAM, CATEGORIES, WEBHOOKS, PLUGINS, GTD, AI, NOTIFICATIONS, TEMPLATES, OAUTH
}

internal val Page.isSettingsChild: Boolean
    get() = when (this) {
        Page.MAIL, Page.SETTINGS, Page.SCHEDULED, Page.CONTACTS, Page.GTD -> false
        else -> true
    }

class Mailbox(val api: MailApi, user: JSONObject, parent: CoroutineScope) {
    var user by mutableStateOf(user)
    internal val backupTransfer = BackupTransfer()
    internal val microsoftLogin = MicrosoftLogin()
    internal val gtdIndex = GtdIndex()
    internal val aiHistory = AiHistory()
    val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    val snackbar = SnackbarHostState()
    var page by mutableStateOf(Page.MAIL)
    var instanceName by mutableStateOf("MailFlow M3")
        private set
    internal fun applyInstanceName(name: String) {
        val clean = name.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(100)
        instanceName = clean.ifBlank { "MailFlow M3" }
    }
    var unsubscribedLocally by mutableStateOf(emptySet<String>())
        private set
    private var settingsChild: Page? = null
    private var settingsEntryId by mutableStateOf("")
    internal var sidebarAccountTarget: Pair<String, Boolean>? = null
    internal var lastSettingsTab = SettingsTabId.ACCOUNTS
    var ruleSender by mutableStateOf("")
    internal var keyHandler: ((android.view.KeyEvent) -> Boolean)? = null
    internal var commandMode by mutableStateOf("")
    internal var searchFieldFocused = false
    internal var searchRequested by mutableStateOf(false)
    internal var findingText = false
    internal var showImageConfirm by mutableStateOf("")
    fun settingsPage(next: Page) {
        settingsEntryId = ""
        settingsChild = next
        page = next
    }

    internal fun openSettingsResult(entry: SettingsEntry) {
        val target = (entry.destination as? SettingsDestination.Page)?.page ?: return
        if (!entry.availableTo(user, api.demo)) return
        settingsPage(target)
        settingsEntryId = entry.id
    }

    internal fun initialSettingsEntry(target: Page): String =
        if (settingsChild == target && page == target) settingsEntryId else ""

    fun previousPage() {
        page = if (page.isSettingsChild) Page.SETTINGS else Page.MAIL
        settingsChild = null
        settingsEntryId = ""
        ruleSender = ""
    }
    var hasPin by mutableStateOf(user.optBoolean("hasLockPin"))
    var gtdRevision by mutableIntStateOf(0)
        private set
    var scheduleRevision by mutableIntStateOf(0)
        private set
    private var activeComposer by mutableStateOf<ComposeSeed?>(null, referentialEqualityPolicy())
    var composing: ComposeSeed?
        get() = activeComposer
        set(value) {
            if (value != null && activeComposer != null && value !== activeComposer) {
                show(tr("이미 작성 중인 메일이 있습니다. 먼저 닫아 주세요."))
                return
            }
            activeComposer = value
        }
    internal val editors = androidx.compose.runtime.mutableStateListOf<ComposeSeed>()
    internal val windows = androidx.compose.runtime.mutableStateListOf<ReadingWindow>()

    internal fun minimizeEditor(seed: ComposeSeed) {
        if (composing !== seed) return
        editors.add(seed)
        composing = null
    }

    internal fun restoreEditor(seed: ComposeSeed) {
        if (composing != null || !editors.removeAll { it === seed }) return
        composing = seed
    }

    internal fun bringForward(win: ReadingWindow) {
        win.minimized = false
        if (windows.lastOrNull() !== win && windows.remove(win)) windows.add(win)
    }

    internal fun detach(row: JSONObject, content: JSONObject) {
        val saved = windows.firstOrNull { it.message.id == row.id }
        if (saved != null) bringForward(saved)
        else {
            val shift = 24f * (windows.size % 5)
            windows.add(ReadingWindow(row, content).apply { x = 32f + shift; y = 12f + shift })
        }
        closeMessage()
    }
    var accounts by mutableStateOf(emptyList<JSONObject>())
        private set
    var folders by mutableStateOf(emptyMap<String, List<JSONObject>>())
        private set
    var counts by mutableStateOf(JSONObject())
        private set
    var categoryCounts by mutableStateOf(JSONObject())
        private set
    private var categoryJob: Job? = null
    var tags by mutableStateOf<Map<String, List<JSONObject>>>(emptyMap())
        private set
    internal var replyDrafts by mutableStateOf(emptyMap<String, ReplyDraftStatus>())
        private set
    val draftIds: Set<String> get() = replyDrafts.filterValues { it.exists }.keys
    private val automaticReplySeeds = java.util.IdentityHashMap<ComposeSeed, Boolean>()
    var conversation by mutableStateOf(emptyList<JSONObject>())
        private set
    var recentSearches by mutableStateOf(emptyList<String>())
    private val pictureCache = lazy { android.util.LruCache<String, android.graphics.Bitmap>(80) }
    val pictures by pictureCache
    val conversationMode get() = conversationMode(prefs)
    internal fun categorizedFor(account: String) = prefs.optBoolean("categorizationEnabled") ||
        (account.isNotBlank() && accounts.any { it.id == account && it.optBoolean("categorization_enabled") })
    val categorized get() = categorizedFor(query.account)
    val threaded get() = conversationMode != "off" && query.search.isBlank() && query.folder != "Snoozed"
    var expandedId by mutableStateOf<String?>(null)
        private set
    var inlineMessages by mutableStateOf(emptyList<JSONObject>())
        private set
    var inlineError by mutableStateOf("")
        private set
    private var inlineJob: Job? = null
    private var linkJob: Job? = null
    private var draftJob: Job? = null
    private var singleDraftJob: Job? = null
    private var singleDraft by mutableStateOf<ReplyDraftStatus?>(null)
    private var autoDraftJob: Job? = null
    private var draftRequestSequence = 0L
    private var directDraftRequest = 0L
    private var manualDraftRequest = 0L
    private var replyDraftRevision = 0L
    private var autoDraftToken = 0L
    private var autoDraftKey = ""
    private var autoDraftHandledKey = ""
    private var lastDraftIndicatorIds: Set<String> = emptySet()
    private var lastDraftIndicatorQuery: MailQuery? = null
    private var lastDraftIndicatorRevision = -1L
    private var threadJob: Job? = null
    private var metadataJob: Job? = null
    private var tagsJob: Job? = null
    var prefs by mutableStateOf(JSONObject())
        private set
    internal var appearanceController: M3AppearanceController? = null
    val appearance get() = appearanceController?.appearance ?: Appearance.parse(prefs.optJSONObject("materialAppearance"))
    var query by mutableStateOf(MailQuery())
        private set
    private var retainedUnreadId: String? = null
    var messages by mutableStateOf(emptyList<JSONObject>())
        private set
    var more by mutableStateOf(false)
    var loading by mutableStateOf(true)
    var error by mutableStateOf("")
    var selection by mutableStateOf(emptySet<String>())
    var current by mutableStateOf<JSONObject?>(null)
        private set
    var body by mutableStateOf<JSONObject?>(null)
        private set
    var bodyError by mutableStateOf("")
    var mutating by mutableStateOf(false)
        private set
    var updatingPrefs by mutableStateOf(false)
        private set
    private val prefsQueue by lazy {
        PrefSaveQueue(
            scope,
            send = { changes -> api.request("PATCH", "/auth/preferences", changes) as JSONObject },
            applied = ::applySavedPrefs,
            busy = { updatingPrefs = it },
            failed = {}
        )
    }
    private var assistantActionsChecked = false
    private var listJob: Job? = null
    internal var pendingSearch by mutableStateOf<MailQuery?>(null)
        private set
    internal var userLoading by mutableStateOf(false)
        private set
    private var loadJob: Job? = null
    private var bodyJob: Job? = null
    private var manualReadRevision = 0L
    private var idleRefresh: Job? = null
    private var prefetchJob: Job? = null
    private var offset = 0
    var pageStart by mutableIntStateOf(0)
        private set
    var total by mutableStateOf<Int?>(null)
        private set
    val paginated get() = prefs.str("scrollMode") == "paginated"
    val pageSize get() = inboxPageSize(prefs)
    private var beforeSearch: MailQuery? = null
    private var beforeSearchPageStart = 0
    private var beforeSearchOffset = 0
    var searchAllFolders by mutableStateOf(false)
        private set
    var roleViewFolders by mutableStateOf(emptyList<JSONObject>())
        private set
    var cachedBodies by mutableStateOf(emptyMap<String, JSONObject>())
        private set
    private class RemoteBodyRequest(val once: Boolean) {
        val result = CompletableDeferred<JSONObject>()
        var job: Job? = null
    }
    private class ReaderBodyWatcher(var message: JSONObject, var refs: Int)
    private val remoteImageLock = Any()
    private val remoteBodyRequests = mutableMapOf<String, RemoteBodyRequest>()
    private val oneTimeRemoteImageIds = mutableSetOf<String>()
    private val activeReaderBodies = mutableMapOf<String, ReaderBodyWatcher>()
    var remoteImageRevision by mutableIntStateOf(0)
        private set
    var remoteImageGrantRevision by mutableIntStateOf(0)
        private set
    private val folderSyncedAt = mutableMapOf<String, Long>()
    private var scheduledFeedJob: Job? = null
    private var scheduledFeedFirstAt = 0L
    private val scheduledNotices = ScheduledNoticeTracker()
    private var scheduledBaseline: Job? = null
    private val flags = Mutex()
    private val removing = mutableSetOf<String>()
    private val removingThreads = mutableSetOf<String>()

    fun show(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    private fun task(onError: (String) -> Unit = ::show, action: suspend () -> Unit) = scope.launch {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A cancelled transport can still complete with an IOException.
            if (isActive) onError(e.userMessage())
        }
    }

    fun load() {
        cancelPendingSearch()
        revalidation?.cancel()
        loadJob?.cancel()
        if (!api.demo) task(onError = {}) {
            val config = api.request("GET", "/auth/registration-status") as JSONObject
            applyInstanceName(config.str("displayName"))
        }
        loadJob = task({ error = it; loading = false }) {
            assistantActionsChecked = false
            accounts = loadAccountsWithRetry(api)
            current?.let { row ->
                if (accounts.none { it.id == row.str("account_id") && it.optBoolean("enabled", true) }) closeMessage()
            }
            val loadedPrefs = api.request("GET", "/auth/preferences") as JSONObject
            applyServerPrefsSnapshot(loadedPrefs, reset = true)
            prefs.str("language").takeIf { it.isNotEmpty() }?.let(AppLanguage::choose)
            seedAssistantActionsWhenEnabled()
            resetReplyDraftState()
            query = inboxNormalizedCategory(query.withOrder(prefs), categorized)
            clearBodyCache()
            clearRowPrefetch()
            roleViewFolders = emptyList()
            folderSyncedAt.clear()
            if (query.account.isNotBlank() && accounts.none { it.id == query.account }) {
                navigate(MailQuery())
            } else refresh()
            refreshCounts()
            accounts.filter { it.optBoolean("enabled", true) && (it.id == query.account || isExpanded(it.id)) }
                .forEach { getFolders(it.id) }
            // A settings reload must not navigate away from the message or restart
            // automatic read/reply actions. Revalidate it under the new image policy.
            current?.let { row ->
                val displayed = body
                if (displayed == null || remoteImageBodyStale(
                        displayed, prefs, row.str("from_email"), hasOneTimeRemoteImageGrant(row.id)
                    )) {
                    openReader(row, inThread = false, reply = null)
                } else {
                    ensureSelectedReplyDraftIndicator(row)
                    revalidateReader(row)
                }
            }
        }
    }

    private var revalidation: Job? = null

    private fun revalidateReader(row: JSONObject) {
        revalidation?.cancel()
        revalidation = task(onError = { error ->
            if (current?.id == row.id) {
                body = null
                bodyError = error
            }
        }) {
            val fresh = try {
                loadReaderBodyForPolicy(row)
            } catch (error: java.io.IOException) {
                // An offline refresh does not invalidate existing content. Always
                // drop it on an access denial, deletion or policy change.
                if (error is ApiError && error.status < 500) throw error
                if (currentCoroutineContext().isActive && current?.id == row.id) show(error.userMessage())
                return@task
            }
            if (currentCoroutineContext().isActive && current?.id == row.id) {
                body = fresh
                bodyError = ""
                prefetchNeighbors(row)
            }
        }
    }

    fun reloadPrefs() {
        task {
            refreshPrefsFromServer()
        }
    }

    // Web seeds editable actions on first preferences load, but only once AI is actually usable
    // for this account; checking status first avoids writes on servers/accounts without AI.
    private fun seedAssistantActionsWhenEnabled() {
        if (api.demo || assistantActionsChecked || prefs.length() == 0 ||
            prefs.optJSONArray("aiActions") != null || updatingPrefs) return
        assistantActionsChecked = true
        scope.launch {
            try {
                val status = api.request("GET", "/ai/status") as JSONObject
                if (status.optBoolean("enabled") && prefs.optJSONArray("aiActions") == null) {
                    ensureAssistantActions(this@Mailbox)
                } else if (!status.optBoolean("enabled")) {
                    assistantActionsChecked = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                assistantActionsChecked = false
            }
        }
    }

    private var countsSequence = 0L
    private var appliedCounts = 0L
    private suspend fun updateCounts() {
        val ticket = ++countsSequence
        val fresh = api.request("GET", "/mail/unread-counts") as JSONObject
        if (currentCoroutineContext().isActive && ticket > appliedCounts) {
            counts = fresh
            appliedCounts = ticket
            primeScheduledFeed(fresh)
        }
    }

    private fun refreshCounts() {
        task(onError = {}) { updateCounts() }
        refreshCategories()
    }

    private fun refreshCategories() {
        categoryJob?.cancel()
        if (!categorized || query.folder != "INBOX" || query.search.isNotBlank()) {
            categoryCounts = JSONObject()
            return
        }
        val account = query.account
        val suffix = if (account.isEmpty()) "" else "?accountId=${encode(account)}"
        categoryJob = task(onError = {}) {
            val result = api.request("GET", "/mail/category-counts$suffix") as JSONObject
            if (currentCoroutineContext().isActive && account == query.account &&
                categorized && query.folder == "INBOX" && query.search.isBlank()) categoryCounts = result
        }
    }

    fun getFolders(id: String) { task { fetchFolders(id) } }

    suspend fun fetchFolders(id: String): List<JSONObject> {
        val list = api.request("GET", "/accounts/${encode(id)}/folders") as JSONArray
        val selectable = list.objects().filterNot { it.optBoolean("no_select") }
        folders = folders + (id to selectable)
        return selectable
    }

    internal fun cancelPendingSearch() {
        if (pendingSearch == null) return
        listJob?.cancel()
        pendingSearch = null
        userLoading = false
        loading = false
    }

    fun closeSearch() {
        cancelPendingSearch()
        if (query.search.isBlank()) return
        val origin = beforeSearch ?: MailQuery(query.account, query.folder)
        val restorePage = beforeSearchPageStart.coerceAtLeast(0)
        val restoreLoaded = beforeSearchOffset.coerceAtLeast(0)
        navigateInternal(origin, restoreOrder = true, targetPage = restorePage, restoreLoaded = restoreLoaded)
    }

    fun search(value: String, all: Boolean = searchAllFolders) = search(value, all, rememberTerm = true)

    internal fun search(value: String, all: Boolean, rememberTerm: Boolean) {
        val term = value.trim().take(500)
        if (term.isEmpty()) return
        if (query.canScope) searchAllFolders = all
        val ref = (api as? HttpMailApi)?.let { messageReference(it.origin, term) }
        if (ref == null) {
            val target = query.forInboxSearch(term, all)
            if (target == pendingSearch) {
                if (rememberTerm) recentSearches = inboxCommitRecentSearch(recentSearches, term)
                return
            }
            navigateInternal(target, restoreOrder = true, targetPage = null, rememberTerm = rememberTerm)
            return
        }
        cancelPendingSearch()
        linkJob?.cancel()
        linkJob = task {
            val row = api.request("GET", "/mail/resolve-message?ref=${encode(ref)}") as JSONObject
            linkJob = null
            navigate(MailQuery(row.str("account_id"), row.str("folder")))
            open(row)
        }
    }

    fun sort(next: MailQuery) {
        if (next == query) return
        savePrefs(next.orderPreferences(prefs))
        navigate(next, restoreOrder = false)
    }

    fun navigate(next: MailQuery, restoreOrder: Boolean = true) {
        navigateInternal(next, restoreOrder, targetPage = null)
    }

    private fun navigateInternal(
        next: MailQuery, restoreOrder: Boolean, targetPage: Int?, restoreLoaded: Int = 0,
        rememberTerm: Boolean = true
    ) {
        val enteringSearch = next.search.isNotBlank() && query.search.isBlank()
        if (enteringSearch) {
            beforeSearch = query
            beforeSearchPageStart = pageStart
            beforeSearchOffset = offset
        }
        linkJob?.cancel()
        cancelPendingSearch()
        page = Page.MAIL
        val scopeChanged = query.account != next.account || query.folder != next.folder
        val destination = if (scopeChanged && next.search.isBlank() && query.search.isBlank())
            next.copy(category = "") else next
        val normalized = inboxNormalizedCategory(destination, categorizedFor(next.account))
        val changed = scopeChanged || query.search != normalized.search || query.category != normalized.category
        val countsChanged = scopeChanged || query.search.isBlank() != normalized.search.isBlank()
        val target = if (restoreOrder && (changed || normalized.atRoot && normalized == MailQuery())) {
            normalized.withOrder(prefs)
        } else normalized
        if (target.search.isNotBlank()) recentSearches = inboxSearchHistoryResult(recentSearches, target.search, rememberTerm)
        if (target == query && targetPage == null) {
            closeMessage()
            collapseThread()
            selection = emptySet()
            refresh()
            return
        }
        fun commitDestination() {
            metadataJob?.cancel()
            collapseThread()
            resetReplyDraftState()
            closeMessage()
            selection = emptySet()
            query = target
            if (target.search.isBlank()) {
                beforeSearch = null
                beforeSearchPageStart = 0
                beforeSearchOffset = 0
            }
            if (countsChanged) categoryCounts = JSONObject()
            if (changed) {
                refreshCategories()
                clearBodyCache()
            }
            offset = if (paginated) 0 else restoreLoaded.coerceAtLeast(0)
            pageStart = if (paginated) (targetPage ?: 0).coerceAtLeast(0) else 0
            total = null
            messages = emptyList()
            more = false
            roleViewFolders = emptyList()
        }
        // Only carry a list across a search within the same account and folder.
        // Publish the query with its first page, never a new query with old rows.
        if (!scopeChanged && messages.isNotEmpty() && (target.search.isNotBlank() || query.search.isNotBlank())) {
            pendingSearch = target
            requestList(target, append = false, sync = false, target = targetPage ?: 0,
                loaded = restoreLoaded, onArrival = ::commitDestination)
        } else {
            commitDestination()
            refresh(target = pageStart)
        }
    }

    fun turnPage(forward: Boolean) {
        if (!paginated || userLoading || pendingSearch != null || (forward && !more) || (!forward && pageStart == 0)) return
        closeMessage()
        collapseThread()
        selection = emptySet()
        refresh(target = if (forward) pageStart + pageSize else (pageStart - pageSize).coerceAtLeast(0))
    }

    fun refresh(append: Boolean = false, sync: Boolean = false, target: Int = pageStart) {
        if (pendingSearch == null) requestList(query, append, sync, target, offset)
    }

    private fun requestList(
        view: MailQuery, append: Boolean, sync: Boolean, target: Int, loaded: Int,
        onArrival: (() -> Unit)? = null
    ) {
        listJob?.cancel()
        val paged = paginated
        val start = if (paged) target else if (append) loaded else 0
        val limit = if (append || paged) pageSize else maxOf(pageSize, loaded)
        val grouped = conversationMode != "off" && view.search.isBlank() && view.folder != "Snoozed"
        error = ""
        loading = true
        userLoading = sync || append || (paged && target != pageStart)
        listJob = task({
            if (pendingSearch == view) onArrival?.invoke()
            pendingSearch = null
            error = it
            loading = false
            userLoading = false
        }) {
            if (sync) {
                val payload = JSONObject()
                if (view.account.isNotEmpty()) payload.put("accountId", view.account)
                api.request("POST", "/mail/sync", payload)
                // NT-025: manual sync refreshes the account's INBOX too; a non-INBOX folder
                // currently open is additionally pulled on its own.
                if (view.account.isNotEmpty() && view.search.isEmpty() && view.folder != "Snoozed" &&
                    !view.folder.startsWith("role:") && view.folder != "INBOX") {
                    folderSyncedAt[folderSyncKey(view.account, view.folder)] = System.currentTimeMillis()
                    api.request("POST", "/mail/sync-folder", json("accountId" to view.account, "folder" to view.folder))
                }
                refreshCounts()
            }
            var roleFolderPayload: List<JSONObject>? = null
            val result = loadMailRange(start, limit, if (view.search.isEmpty()) 500 else 200, paged) { position, count ->
                val data = api.request("GET", view.path(position, count, grouped, conversationMode == "pane")) as JSONObject
                if (roleFolderPayload == null) roleFolderPayload = data.optJSONArray("roleFolders")?.objects()
                data
            }
            if (!currentCoroutineContext().isActive) return@task
            val priorRows = messages
            onArrival?.invoke()
            pendingSearch = null
            userLoading = false
            if (query != view) return@task
            val openedRow = if (!append && view.unread && view.search.isBlank() &&
                (!paged || pageStart == result.start)) messages.find { it.id == current?.id } else null
            val expandedKey = expandedId?.let { id ->
                messages.find { it.id == id }?.let { inboxRowKey(it, threaded) }
            }
            pageStart = if (paged) result.start else 0
            total = result.total
            offset = result.start + result.rows.size
            val rows = (if (append && !paged) messages else emptyList()) + result.rows
            val distinct = distinctInboxRows(rows, threaded)
            if (!append) {
                retainedUnreadId = openedRow?.id?.takeUnless { id -> distinct.any { it.id == id } }
            }
            val retained = keepOpenUnreadRow(distinct, openedRow, threaded)
            val incoming = retained.filterNot { row ->
                row.id in removing || threadRemovalKey(row)?.let { it in removingThreads } == true
            }
            val previews = prefs.optBoolean("showMessagePreviews", true)
            val missing = if (api.demo) emptySet() else missingInboxMetadata(incoming, previews)
            messages = retainInboxMetadata(incoming, priorRows, missing, previews)
            selection = selection.intersect(messages.map { it.id }.toSet())
            more = result.more
            loading = false
            roleViewFolders = if (view.roleView) roleFolderPayload.orEmpty() else emptyList()
            if (view.roleView) {
                val needed = roleViewFolders.map { it.str("accountId") }.filter { it.isNotBlank() && it !in folders }.distinct()
                for (accountId in needed) task(onError = {}) { fetchFolders(accountId) }
            }
            syncFoldersOnEntry(view)
            expandedId?.let { id ->
                val row = messages.find { it.id == id || inboxRowKey(it, threaded) == expandedKey }
                if (row == null || !inline(row)) collapseThread()
                else if (!append || row.id != id) {
                    expandedId = row.id
                    expandThread(row)
                }
            }
            val open = current
            if (open != null && conversation.isNotEmpty() && open.str("thread_id").isNotBlank() &&
                conversationMode == "pane") {
                threadJob?.cancel()
                threadJob = task(onError = {}) {
                    val rows = threadMessages(open, unified = readerQueryFor(open).account.isBlank())
                    if (current?.id == open.id) {
                        conversation = rows
                        refreshTags()
                    }
                }
            }
            refreshTags()
            gtdIndex.reload(this@Mailbox)
            enrichMessages(missing)
        }
    }

    private fun refreshReplyDraftIndicators() {
        draftJob?.cancel()
        draftJob = null
        val view = query
        if (api.demo || !view.folder.equals("INBOX", ignoreCase = true)) return
        val ids = replyDraftIndicatorIds(messages, current.takeUnless { singleReader }, view)
        val revision = replyDraftRevision
        val threadedScope = threaded
        val account = view.account
        lastDraftIndicatorIds = ids.toSet()
        lastDraftIndicatorQuery = view
        lastDraftIndicatorRevision = revision
        val batches = replyDraftIndicatorBatches(ids)
        if (batches.isEmpty()) return
        draftJob = task(onError = {}) {
            val returned = mutableSetOf<String>()
            try {
                for (batch in batches) {
                    if (query != view || replyDraftRevision != revision) return@task
                    val data = api.request(
                        "POST", "/mail/reply-drafts/indicators",
                        replyDraftIndicatorPayload(batch, threadedScope, account)
                    ) as JSONObject
                    if (query != view || replyDraftRevision != revision) return@task
                    val indicators = data.optJSONObject("indicators") ?: JSONObject()
                    val updated = replyDrafts.toMutableMap()
                    for (id in batch) {
                        val info = indicators.optJSONObject(id) ?: continue
                        returned.add(id)
                        val existing = updated[id]
                        if (existing?.source == "live" && !existing.stale) continue
                        updated[id] = ReplyDraftStatus(
                            exists = info.optBoolean("exists"),
                            accountId = info.str("accountId"),
                            source = "cached",
                            stale = false
                        )
                    }
                    replyDrafts = updated
                }
                val requested = ids.toSet()
                replyDrafts = replyDrafts.filterNot { (id, status) ->
                    status.stale && id in requested && id !in returned
                }
                maybeScheduleAutoReplyDraft(current, null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Indicator lookups are hints; explicit opening reports its own errors.
            }
        }
    }

    private fun syncFoldersOnEntry(view: MailQuery) {
        val now = System.currentTimeMillis()
        val targets = folderSyncTargetsForView(view, roleViewFolders, folderSyncedAt, now)
        if (targets.isEmpty()) return
        targets.forEach { (accountId, path) -> folderSyncedAt[folderSyncKey(accountId, path)] = now }
        scope.launch {
            for ((accountId, path) in targets) {
                try {
                    api.request("POST", "/mail/sync-folder", json("accountId" to accountId, "folder" to path))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Folder-entry sync is a freshness pull; the list still shows cached rows.
                }
            }
        }
    }

    private fun refreshLoadedFolders() {
        val ids = folders.keys.toList()
        if (ids.isEmpty()) return
        task(onError = {}) {
            for (id in ids) {
                try {
                    fetchFolders(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep other accounts' fresh folder lists when one account fails.
                }
            }
        }
    }

    private fun enrichMessages(missing: Set<String>) {
        metadataJob?.cancel()
        if (api.demo) return
        if (missing.isNotEmpty()) metadataJob = task(onError = {}) {
            val data = api.request("POST", "/mail/message-metadata", json("ids" to JSONArray(missing))) as JSONObject
            if (!currentCoroutineContext().isActive) return@task
            val updates = data.getJSONArray("messages").objects().associateBy { it.id }
            val previews = prefs.optBoolean("showMessagePreviews", true)
            messages = messages.map { row ->
                if (row.id !in missing) row else applyInboxMetadata(row, updates[row.id], previews)
            }
        }
        refreshReplyDraftIndicators()
    }

    private fun resetReplyDraftState() {
        singleDraftJob?.cancel()
        singleDraft = null
        draftJob?.cancel()
        draftJob = null
        autoDraftJob?.cancel()
        autoDraftJob = null
        autoDraftToken++
        autoDraftKey = ""
        autoDraftHandledKey = ""
        draftRequestSequence++
        directDraftRequest++
        replyDraftRevision++
        replyDrafts = emptyMap()
        lastDraftIndicatorIds = emptySet()
        lastDraftIndicatorQuery = null
        lastDraftIndicatorRevision = -1L
    }

    private fun invalidateReplyDrafts() {
        replyDraftRevision++
        replyDrafts = replyDrafts.filterValues { it.exists }.mapValues { (_, status) ->
            status.copy(source = "stale", stale = true)
        }
        lastDraftIndicatorRevision = -1L
        if (singleReader) current?.let(::ensureSelectedReplyDraftIndicator)
        refreshReplyDraftIndicators()
        maybeScheduleAutoReplyDraft(current, null)
    }

    internal fun readerDraftStatus(row: JSONObject): ReplyDraftStatus? =
        if (singleReader && current?.id == row.id) singleDraft else replyDrafts[row.id]

    private fun updateReplyDraftStatus(id: String, status: ReplyDraftStatus) {
        if (id.isBlank()) return
        if (singleReader && current?.id == id) singleDraft = status
        else replyDrafts = replyDrafts + (id to status)
    }

    private fun ensureSelectedReplyDraftIndicator(row: JSONObject) {
        if (singleReader) {
            // The list can represent another account or an entire thread. A direct
            // selection must never open another account's draft from its indicator.
            singleDraftJob?.cancel()
            singleDraft = null
            if (api.demo || !row.str("folder").equals("INBOX", true)) return
            val account = row.str("account_id")
            val cached = replyDrafts[row.id]
            if (!threaded && cached != null && !cached.stale && (!cached.exists || cached.accountId == account)) {
                singleDraft = cached
                return
            }
            singleDraftJob = task(onError = {}) {
                val request = replyDraftIndicatorPayload(listOf(row.id), false, account)
                val result = api.request("POST", "/mail/reply-drafts/indicators", request) as JSONObject
                val info = result.optJSONObject("indicators")?.optJSONObject(row.id) ?: return@task
                if (!currentCoroutineContext().isActive || !singleReader || current?.id != row.id) return@task
                if (info.optBoolean("exists") && info.str("accountId") == account) {
                    singleDraft = ReplyDraftStatus(exists = true, accountId = account)
                    maybeScheduleAutoReplyDraft(current, null)
                }
            }
            return
        }
        if (api.demo || !replyDraftIndicatorEligible(row, query)) return
        if (lastDraftIndicatorQuery != query || lastDraftIndicatorRevision != replyDraftRevision) {
            refreshReplyDraftIndicators()
            return
        }
        if (row.id !in replyDrafts && row.id !in lastDraftIndicatorIds) {
            refreshReplyDraftIndicators()
        }
    }

    fun refreshTags() {
        tagsJob?.cancel()
        val visible = (messages.map { it.id } + listOfNotNull(current?.id) +
            conversation.map { it.id } + inlineMessages.map { it.id } +
            windows.map { it.message.id }).filter { it.isNotBlank() }.distinct()
        tagsJob = task {
            val result = mutableMapOf<String, List<JSONObject>>()
            for (batch in visible.chunked(100)) {
                val ids = batch.joinToString(",") { encode(it) }
                try {
                    val data = api.request("GET", "/tags/messages?ids=$ids") as JSONObject
                    batch.forEach { id -> data.optJSONArray(id)?.let { result[id] = it.objects() } }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A failed batch says nothing about its tags. A successful omission clears them.
                    batch.forEach { id -> tags[id]?.let { result[id] = it } }
                }
            }
            if (currentCoroutineContext().isActive) tags = result
        }
    }

    private fun mergeRemoteFlags(change: JSONObject) {
        val updates = change.optJSONArray("changes")?.objects()?.associateBy { it.id } ?: return
        fun apply(row: JSONObject): JSONObject {
            val patch = updates[row.id] ?: return row
            var result = row
            for (key in listOf("is_read", "is_starred")) {
                val value = patch.opt(key) as? Boolean ?: continue
                if (value == result.optBoolean(key)) continue
                result = result.with(key, value)
                if (key == "is_read" && result.has("unread_count")) {
                    result.put("unread_count", (row.optInt("unread_count") + if (value) -1 else 1).coerceAtLeast(0))
                }
            }
            return result
        }
        current = current?.let(::apply)
        windows.forEach { it.message = apply(it.message) }
        conversation = conversation.map(::apply)
        inlineMessages = inlineMessages.map(::apply)
        messages = messages.map(::apply)
    }

    private val resumeClock = ResumeClock()

    suspend fun liveUpdates() {
        if (api !is HttpMailApi) return
        try {
            collectEvents(api)
        } finally {
            resumeClock.stop(android.os.SystemClock.elapsedRealtime())
        }
    }

    private suspend fun collectEvents(remote: HttpMailApi) = coroutineScope {
        var backoff = 2000L
        var connected = false
        var connectedOnce = false
        var countsDue = false
        fun queueRefresh(includeCounts: Boolean = true) {
            countsDue = countsDue || includeCounts
            if (idleRefresh?.isActive == true) return
            idleRefresh = launch {
                delay(750)
                while (loading || mutating || selection.isNotEmpty()) delay(250)
                if (scope.isActive) {
                    refresh()
                    if (countsDue) refreshCounts()
                    countsDue = false
                }
            }
        }
        // Runs only under the activity's STARTED lifecycle, including during reconnect backoff.
        val fallback = launch {
            while (isActive && scope.isActive) {
                val seconds = prefs.optInt("syncInterval", 60).takeIf { it > 0 } ?: 60
                delay(seconds.coerceAtLeast(15) * 1000L)
                if (!connected && page == Page.MAIL && composing == null) queueRefresh()
            }
        }
        // NT-034: while the socket is healthy, poll counts and loaded folders once a minute.
        val periodic = launch {
            while (isActive && scope.isActive) {
                delay(READER_PERIODIC_REFRESH_MS)
                refreshCounts()
                refreshLoadedFolders()
            }
        }
        var resume: Job? = null
        fun resync(reconnected: Boolean): Boolean {
            if (!resumeClock.due(android.os.SystemClock.elapsedRealtime(), reconnected)) return false
            resume?.cancel()
            resume = launch {
                if (accounts.isEmpty() && !loading && error.isNotBlank()) load()
                resumeUntilOnline {
                    if (accounts.isNotEmpty()) queueRefresh(includeCounts = false)
                    refreshLoadedFolders()
                    refreshCategories()
                    updateCounts()
                }
            }
            return true
        }
        resync(reconnected = false)
        while (isActive && scope.isActive) {
            remote.rawEvents().collect { data ->
                val event = data.str("type")
                val accountId = data.str("accountId")
                if (event == "gtd_sections_updated" || event == "connected") gtdRevision++
                if (event == "message_flags" && !flags.isLocked) mergeRemoteFlags(data)
                if (event == "rules_run_complete") {
                    RuleRun.complete(data, this@Mailbox)
                    show(ruleRunMessage(data))
                }
                if (event == "new_messages") recordDiagnosticEvent(newMessagesDiagnostic(data))
                if (event in setOf("folders_synced", "folder_counts", "folder_updated", "folder_emptied", "sync_complete") &&
                    accountId.isNotBlank() && (accountId in folders || query.account == accountId || isExpanded(accountId))) {
                    getFolders(accountId)
                }
                when (event) {
                    "session_check" -> task {
                        applyServerPrefsSnapshot(remote.request("GET", "/auth/preferences") as JSONObject)
                    }
                    "material_appearance_updated" -> task {
                        applyServerPrefsSnapshot(remote.request("GET", "/auth/preferences") as JSONObject)
                    }
                    "folder_counts" -> refreshCounts()
                    "account_error", "account_connected" -> accounts = accounts.map {
                        if (it.id != accountId) it else it.with("sync_error", data.str("error")).put("sync_error_code", data.str("code"))
                    }
                    "tags_updated" -> refreshTags()
                    "tag_definitions_updated" -> {
                        refreshTags()
                        bumpTagDefinitions()
                    }
                    "gtd_sections_updated" -> gtdIndex.reload(this@Mailbox)
                    "scheduled_changed" -> {
                        scheduleRevision++
                        refreshCounts()
                        scheduleScheduledFeed()
                    }
                    "folder_emptied" -> {
                        show(if (data.optBoolean("ok", false)) tr("폴더를 비웠습니다.") else tr("폴더를 비우지 못했습니다."))
                        queueRefresh()
                    }
                    "rules_run_complete" -> queueRefresh()
                    "connected" -> {
                        val pendingResult = RuleRun.takePending(this@Mailbox)
                        if (pendingResult != null) show(ruleRunMessage(pendingResult))
                        else if (RuleRun.unknownIfRunning(this@Mailbox)) {
                            show(tr("서버와의 연결이 끊어졌습니다. 작업 결과를 확인하세요."))
                        }
                        if (connectedOnce) recordDiagnosticEvent(reconnectDiagnostic())
                        if (connectedOnce || resume?.isActive == true) {
                            resync(reconnected = true)
                        } else queueRefresh()
                        connectedOnce = true
                        connected = true
                        backoff = 2000L
                    }
                    "new_messages", "folder_updated", "sync_complete", "message_flags", "backfill_complete",
                    "flags_synced", "drafts_changed", "snooze_wakeup" -> {
                        if (query.account.isBlank() || accountId.isBlank() || accountId == query.account) queueRefresh()
                        else refreshCounts()
                    }
                }
                if (event == "drafts_changed") invalidateReplyDrafts()
            }
            connected = false
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60000L)
        }
        fallback.cancel()
        periodic.cancel()
        resume?.cancel()
    }

    fun savePrefs(changes: JSONObject) {
        prefsQueue.enqueue(JSONObject(changes.toString()))
    }

    fun retryPrefs() {
        prefsQueue.retry()
    }

    fun flushPrefs() {
        prefsQueue.flush()
    }

    internal val hasPendingPrefs: Boolean get() = prefsQueue.hasPending
    internal val pendingPrefs: JSONObject? get() = prefsQueue.pendingSnapshot()

    private fun applySavedPrefs(changes: JSONObject, result: JSONObject) {
        val previousImagePolicy = remoteImagePolicy(prefs)
        val next = JSONObject(prefs.toString())
        changes.keys().forEach { key ->
            if (prefsQueue.pendingHas(key)) return@forEach
            val value = if (key == "materialAppearance") {
                result.optJSONObject(key) ?: changes.opt(key)
            } else changes.opt(key)
            next.put(key, value)
        }
        prefs = next
        reconcileRemoteImagePolicy(previousImagePolicy, remoteImagePolicy(next))
        if (changes.has("language")) AppLanguage.choose(next.str("language"))
        if (changes.has("categorizationEnabled")) refreshCategories()
        val normalized = inboxNormalizedCategory(query, categorized)
        if (normalized != query) {
            if (page == Page.MAIL) {
                navigate(normalized)
            } else {
                // A preference save must never pull the user out of settings or another page.
                query = normalized.withOrder(prefs)
                clearBodyCache()
                clearRowPrefetch()
                refresh()
            }
        }
        if (changes.has("threadedView") || changes.has("conversationMode") || changes.has("pageSize") || changes.has("scrollMode")) {
            offset = 0
            pageStart = 0
            if (changes.has("threadedView") || changes.has("conversationMode")) resetReplyDraftState()
            collapseThread()
            closeMessage()
            refresh()
        }
        if (changes.has("autoOpenReplyDrafts")) {
            if (prefs.optBoolean("autoOpenReplyDrafts")) maybeScheduleAutoReplyDraft(current, null)
            else {
                autoDraftJob?.cancel()
                autoDraftJob = null
                autoDraftToken++
            }
        }
    }

    internal fun composeAiReply(row: JSONObject, body: JSONObject) {
        val mode = if (prefs.str("replyDefault") == "replyAll") "replyAll" else "reply"
        compose(mode, source = row, content = body, openAiReply = true)
    }

    internal fun applyAiCategory(row: JSONObject, category: String) {
        require(category in categories) { tr("요청을 완료하지 못했습니다.") }
        fun update(item: JSONObject) =
            if (item.id == row.id && item.str("account_id") == row.str("account_id"))
                item.with("category", category.takeUnless { it == "primary" }) else item
        messages = messages.map(::update)
        conversation = conversation.map(::update)
        inlineMessages = inlineMessages.map(::update)
        current = current?.let(::update)
        windows.forEach { it.message = update(it.message) }
        refresh()
        show(tr("분류 변경 · {1}", categories.getValue(category)))
    }

    fun applyResolvedSubject(id: String, resolved: String) {
        val clean = resolved.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(998)
        if (id.isBlank() || clean.isBlank()) return
        fun update(row: JSONObject) = if (row.id == id) row.with("subject", clean) else row
        messages = messages.map(::update)
        conversation = conversation.map(::update)
        inlineMessages = inlineMessages.map(::update)
        current = current?.let { if (it.id == id) it.with("subject", clean) else it }
        windows.forEach { window -> window.message = update(window.message) }
    }

    // An alert is a single-message selection over the current list. Navigating to its
    // source folder would also discard the search origin, page and scroll position.
    internal suspend fun openAlertMessage(tap: AlertTap, stillCurrent: () -> Boolean) {
        if (tap.scheduled || !validNotificationId(tap.id)) return
        val owner = user.id
        val load = loadJob
        fun valid() = stillCurrent() && scope.isActive && user.id == owner &&
            load === loadJob && page == Page.MAIL && composing == null
        // Accounts are published before preferences on cold start and after unlock.
        load?.join()
        if (!valid() || accounts.isEmpty()) return
        val view = query
        val start = pageStart
        val selected = current?.id
        val row = api.request("GET", "/mail/messages/${encode(tap.id)}") as JSONObject
        if (!currentCoroutineContext().isActive || !valid() || row.id != tap.id ||
            query != view || pageStart != start || current?.id != selected) return
        openSingleMessage(row, reply = tap.reply)
    }

    private var singleReader = false

    // Preserve the account and folder boundary of the reader for conversation actions.
    // An ordinary row in the underlying unified list still uses the list's own scope.
    internal fun readerQueryFor(row: JSONObject): MailQuery =
        if (singleReader && current === row) MailQuery(row.str("account_id"), row.str("folder"))
        else query

    private fun openSingleMessage(row: JSONObject, reply: Boolean = false) {
        val account = row.str("account_id")
        if (account.isBlank() || row.str("folder").isBlank() ||
            accounts.none { it.id == account && it.optBoolean("enabled", true) }) return
        // A resolved UUID represents one message, never a whole thread or a checked set.
        val message = row.with("message_count", 1)
        endRowSelection()
        if (reply) {
            closeMessage()
            composeReplyFromList(message)
        } else openReader(message, inThread = false, reply = null, single = true)
    }

    // Called by the host only after an authenticated unlock for the same server and user.
    // The caller consumes the stored id first and supplies a guard so a stale response or any
    // user activity, share, deep link, notification tap or logout cancels the restore.
    fun restoreSelectedMessage(messageId: String, canRestore: () -> Boolean = { true }) {
        val id = messageId.trim()
        if (id.isBlank() || page != Page.MAIL || current != null || composing != null || !canRestore()) return
        val startPage = page
        val startQuery = query
        val startComposing = composing
        val startSelection = selection
        val startCurrent = current?.id
        val startWindows = windows.size
        val startEditors = editors.size
        scope.launch {
            try {
                val row = api.request("GET", "/mail/resolve-message?ref=${encode(id)}") as JSONObject
                if (row.id != id || !canRestore()) return@launch
                if (page != startPage || query != startQuery || current?.id != startCurrent ||
                    composing != startComposing || selection != startSelection ||
                    windows.size != startWindows || editors.size != startEditors) return@launch
                if (canRestore()) openSingleMessage(row)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The message may have been deleted or moved; leaving the normal inbox is safe.
            }
        }
    }

    internal fun cachedReaderBody(id: String): JSONObject? = cachedBodies[id]

    internal fun cacheReaderBody(id: String, body: JSONObject) {
        if (id.isBlank()) return
        val message = messageForRemoteImagePolicy(id)
        if (message != null && remoteImageBodyStale(
                body, prefs, message.str("from_email"), hasOneTimeRemoteImageGrant(id)
            )
        ) return
        cachedBodies = mergeCachedReaderBody(cachedBodies, id, body)
    }

    private fun messageForRemoteImagePolicy(id: String): JSONObject? =
        synchronized(remoteImageLock) { activeReaderBodies[id]?.message }
            ?: current?.takeIf { it.id == id }
            ?: windows.firstOrNull { it.message.id == id }?.message
            ?: messages.firstOrNull { it.id == id }
            ?: conversation.firstOrNull { it.id == id }
            ?: inlineMessages.firstOrNull { it.id == id }

    internal fun hasOneTimeRemoteImageGrant(id: String): Boolean =
        id.isNotBlank() && synchronized(remoteImageLock) { id in oneTimeRemoteImageIds }

    internal fun watchReaderBody(message: JSONObject): () -> Unit {
        val id = message.id
        if (id.isBlank()) return {}
        synchronized(remoteImageLock) {
            val watcher = activeReaderBodies[id]
            if (watcher == null) activeReaderBodies[id] = ReaderBodyWatcher(message, 1)
            else {
                watcher.message = message
                watcher.refs++
            }
        }
        return {
            synchronized(remoteImageLock) {
                val watcher = activeReaderBodies[id]
                if (watcher != null) {
                    watcher.refs--
                    if (watcher.refs <= 0) activeReaderBodies.remove(id)
                }
            }
        }
    }

    private fun clearOneTimeRemoteImageGrantsLocked() {
        if (oneTimeRemoteImageIds.isNotEmpty()) {
            oneTimeRemoteImageIds.clear()
            remoteImageGrantRevision++
        }
    }

    private fun revokeOneTimeRemoteImageGrant(id: String) {
        val removed = synchronized(remoteImageLock) { oneTimeRemoteImageIds.remove(id) }
        if (removed) remoteImageGrantRevision++
    }

    private fun cancelRemoteBodyRequests(exceptId: String? = null) {
        val canceled = synchronized(remoteImageLock) {
            val ids = remoteBodyRequests.keys.filter { it != exceptId }
            ids.mapNotNull { remoteBodyRequests.remove(it) }
        }
        canceled.forEach {
            val cause = CancellationException("Remote image policy changed")
            it.result.cancel(cause)
            it.job?.cancel(cause)
        }
    }

    private fun applyServerPrefsSnapshot(next: JSONObject, reset: Boolean = false, excludeRequestId: String? = null) {
        val previousPolicy = remoteImagePolicy(prefs)
        val nextPolicy = remoteImagePolicy(next)
        prefs = next
        if (reset) {
            cancelRemoteBodyRequests(excludeRequestId)
            prefetchJob?.cancel()
            prefetchJob = null
            synchronized(remoteImageLock) { clearOneTimeRemoteImageGrantsLocked() }
            remoteImageRevision++
        } else {
            reconcileRemoteImagePolicy(previousPolicy, nextPolicy, excludeRequestId)
        }
    }

    internal suspend fun refreshPrefsFromServer(): JSONObject {
        val next = api.request("GET", "/auth/preferences") as JSONObject
        applyServerPrefsSnapshot(next)
        seedAssistantActionsWhenEnabled()
        return next
    }

    internal suspend fun addRemoteImageWhitelist(type: String, value: String): JSONObject {
        api.request("POST", "/auth/preferences/whitelist-add", json("type" to type, "value" to value))
        return refreshPrefsFromServer()
    }

    internal fun applyRemoteImageWhitelist(whitelist: JSONObject) {
        val next = JSONObject(prefs.toString())
        next.put("imageWhitelist", whitelist)
        applyServerPrefsSnapshot(next)
    }

    private fun reconcileRemoteImagePolicy(
        previous: RemoteImagePolicy, next: RemoteImagePolicy, excludeRequestId: String? = null
    ) {
        val delta = remoteImagePolicyDelta(previous, next)
        if (!delta.changed) return
        cancelRemoteBodyRequests(excludeRequestId)
        prefetchJob?.cancel()
        prefetchJob = null
        val swipePrep = swipePreparePrefetch(this, query)
        if (swipePrep.scopeChanged || swipePrep.policyChanged) clearRowPrefetch()
        val kept = LinkedHashMap<String, JSONObject>()
        for ((id, body) in cachedBodies) {
            val blocked = remoteImageResponseBlocked(body)
            val evict = (delta.tightened && !blocked) || (delta.loosened && blocked)
            if (!evict) kept[id] = body
        }
        cachedBodies = kept
        if (delta.tightened) synchronized(remoteImageLock) { clearOneTimeRemoteImageGrantsLocked() }
        remoteImageRevision++
        refreshAfterRemoteImagePolicyChange()
    }

    private fun refreshAfterRemoteImagePolicyChange() {
        current?.let { message ->
            val currentBody = body
            val stale = currentBody != null && remoteImageBodyStale(
                currentBody, prefs, message.str("from_email"), hasOneTimeRemoteImageGrant(message.id)
            )
            if (currentBody == null || stale) {
                if (stale) body = null
                bodyJob?.cancel()
                bodyError = ""
                bodyJob = task({ bodyError = it }) {
                    val loaded = loadReaderBodyForPolicy(message)
                    if (current?.id != message.id) return@task
                    body = loaded
                    prefetchNeighbors(message)
                }
            }
        }
        val active = synchronized(remoteImageLock) { activeReaderBodies.values.map { it.message } }
        active.forEach { message ->
            scope.launch {
                try {
                    val loaded = loadReaderBodyForPolicy(message)
                    if (current?.id == message.id && body == null) body = loaded
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Active readers keep their policy-gated body until a later retry.
                }
            }
        }
    }

    private suspend fun fetchRemoteBodyForPolicy(id: String, once: Boolean): JSONObject {
        val path = "/mail/messages/${encode(id)}/body" + if (once) "?remoteImages=1" else ""
        var attempt = 0
        while (true) {
            try {
                return api.request("GET", path) as JSONObject
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= 2 || !isTransientBodyError(e)) throw e
                delay(500L shl attempt)
                attempt++
            }
        }
    }

    private suspend fun reconcileBodyPrefsDrift(id: String, message: JSONObject, loaded: JSONObject) {
        if (api.demo) return
        val sender = message.str("from_email")
        val blocked = remoteImageResponseBlocked(loaded)
        val unblocked = remoteImageResponseUnblocked(loaded)
        val allowed = readerAllowed(prefs, sender)
        if (!(blocked && allowed) && !(unblocked && !allowed)) return
        try {
            val next = api.request("GET", "/auth/preferences") as JSONObject
            applyServerPrefsSnapshot(next, excludeRequestId = id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Local policy remains authoritative; unblocked drift is rejected below.
        }
    }

    private suspend fun loadReaderBody(message: JSONObject, allowOneTime: Boolean = true): JSONObject {
        val id = message.id
        check(id.isNotBlank()) { tr("본문을 불러올 수 없습니다") }
        val sender = message.str("from_email")
        val oneTime = allowOneTime && hasOneTimeRemoteImageGrant(id)
        val cached = cachedReaderBody(id)
        if (cached != null) {
            if (!remoteImageBodyStale(cached, prefs, sender, oneTime)) return cached
            cachedBodies = cachedBodies - id
        }
        val useOnce = oneTime && !readerAllowed(prefs, sender)
        val request = synchronized(remoteImageLock) {
            val existing = remoteBodyRequests[id]
            if (existing != null && existing.once == useOnce) {
                existing
            } else {
                if (existing != null) {
                    remoteBodyRequests.remove(id)
                    val superseded = CancellationException("Body request superseded")
                    existing.result.cancel(superseded)
                    existing.job?.cancel(superseded)
                }
                val created = RemoteBodyRequest(useOnce)
                remoteBodyRequests[id] = created
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val loaded = fetchRemoteBodyForPolicy(id, useOnce)
                        if (!useOnce) reconcileBodyPrefsDrift(id, message, loaded)
                        val stillCurrent = synchronized(remoteImageLock) { remoteBodyRequests[id] === created }
                        if (!stillCurrent) return@launch
                        if (useOnce) {
                            check(remoteImageResponseUnblocked(loaded)) {
                                tr("서버에서 안전하게 이미지를 표시할 수 없습니다.")
                            }
                        } else {
                            val mismatch = remoteImageBodyStale(loaded, prefs, sender, false)
                            if (mismatch) {
                                if (remoteImageResponseUnblocked(loaded) && !readerAllowed(prefs, sender)) {
                                    throw IllegalStateException(tr("서버에서 안전하게 이미지를 표시할 수 없습니다."))
                                }
                                synchronized(remoteImageLock) {
                                    if (remoteBodyRequests[id] === created) remoteBodyRequests.remove(id)
                                }
                                created.result.complete(loaded)
                                return@launch
                            }
                        }
                        val cacheStale = remoteImageBodyStale(
                            loaded, prefs, sender, useOnce && hasOneTimeRemoteImageGrant(id)
                        )
                        if (!cacheStale) cacheReaderBody(id, loaded)
                        synchronized(remoteImageLock) {
                            if (remoteBodyRequests[id] === created) remoteBodyRequests.remove(id)
                        }
                        created.result.complete(loaded)
                    } catch (e: CancellationException) {
                        created.result.cancel(e)
                    } catch (e: Exception) {
                        synchronized(remoteImageLock) {
                            if (remoteBodyRequests[id] === created) remoteBodyRequests.remove(id)
                        }
                        created.result.completeExceptionally(e)
                    } finally {
                        synchronized(remoteImageLock) {
                            if (remoteBodyRequests[id] === created) remoteBodyRequests.remove(id)
                        }
                    }
                }
                created.job = job
                job.start()
                created
            }
        }
        return request.result.await()
    }

    internal suspend fun loadReaderBodyForPolicy(message: JSONObject): JSONObject =
        loadReaderBody(message, allowOneTime = true)

    internal suspend fun loadRemoteImagesOnce(message: JSONObject): JSONObject {
        val id = message.id
        check(id.isNotBlank()) { tr("본문을 불러올 수 없습니다") }
        val sender = message.str("from_email")
        val added = if (!readerAllowed(prefs, sender)) {
            synchronized(remoteImageLock) {
                if (oneTimeRemoteImageIds.add(id)) {
                    remoteImageGrantRevision++
                    true
                } else false
            }
        } else false
        return try {
            val loaded = loadReaderBody(message, allowOneTime = true)
            check(remoteImageResponseUnblocked(loaded)) {
                tr("서버에서 안전하게 이미지를 표시할 수 없습니다.")
            }
            if (current?.id == id) body = loaded
            loaded
        } catch (e: CancellationException) {
            if (added) revokeOneTimeRemoteImageGrant(id)
            throw e
        } catch (e: Exception) {
            if (added) revokeOneTimeRemoteImageGrant(id)
            throw e
        }
    }

    private fun clearBodyCache() {
        prefetchJob?.cancel()
        prefetchJob = null
        cachedBodies = emptyMap()
    }

    private fun prefetchNeighbors(row: JSONObject) {
        val view = query
        val prep = swipePreparePrefetch(this, view)
        if (prep.policyChanged) clearBodyCache()
        if (prep.scopeChanged || prep.policyChanged) clearRowPrefetch()
        val targets = swipeNeighborTargets(messages, row, accounts)
        prefetchJob?.cancel()
        if (targets.isEmpty()) return
        prefetchJob = scope.launch {
            for (target in targets) {
                if (query != view || messages.none { it.id == target.id }) break
                prefetchSwipeNeighbor(this@Mailbox, view, target)
            }
        }
    }

    // Establish an initial comparison set while there are queued messages.
    // An event arriving during this read must not replace the baseline request.
    internal fun primeScheduledFeed(snapshot: JSONObject) {
        val count = scheduledCountsFromServer(snapshot) ?: return
        if (count.pending <= 0 || scheduledNotices.remembered() != null ||
            scheduledBaseline?.isActive == true || scheduledFeedJob?.isActive == true) return
        scheduledBaseline = task(onError = {}) {
            val data = api.request("GET", "/mail/scheduled") as JSONObject
            val rows = data.getJSONArray("messages").objects()
            if (currentCoroutineContext().isActive && scheduledNotices.remembered() == null)
                scheduledNotices.update(rows)
        }
    }

    internal fun scheduleScheduledFeed() {
        val now = System.currentTimeMillis()
        if (scheduledFeedJob?.isActive != true) scheduledFeedFirstAt = now
        scheduledFeedJob?.cancel()
        scheduledFeedJob = scope.launch {
            scheduledBaseline?.join()
            delay(scheduledFeedDelay(scheduledFeedFirstAt, System.currentTimeMillis()))
            try {
                val response = api.request("GET", "/mail/scheduled") as JSONObject
                val fetched = response.getJSONArray("messages").objects()
                val notices = scheduledNotices.update(fetched)
                val change = notices.lastOrNull { it.kind == ScheduledNoticeKind.ATTENTION }
                    ?: notices.lastOrNull() ?: return@launch
                val toast = scheduledNoticeToast(change)
                val label = listOf(toast.title, toast.body).filter { it.isNotBlank() }.joinToString(" · ")
                val result = if (toast.alert) {
                    snackbar.showSnackbar(label, toast.actionLabel, withDismissAction = true, duration = SnackbarDuration.Indefinite)
                } else withTimeoutOrNull(UNDO_TIMEOUT_MS) {
                    snackbar.showSnackbar(label, toast.actionLabel, duration = SnackbarDuration.Long)
                }
                if (result == SnackbarResult.ActionPerformed) {
                    if (toast.openSentCopy) {
                        launchScheduledSentCopy(this@Mailbox, change.row) {
                            show(tr("보낸 편지함에서 메시지를 찾을 수 없습니다."))
                        }
                    } else openScheduledMessage(this@Mailbox, change.row.str("id"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed scheduled feed refresh retries on the next change event.
            }
        }
    }

    fun inline(row: JSONObject) = threaded && conversationMode == "list" &&
        row.str("thread_id").isNotBlank() && row.optInt("message_count") > 1

    private suspend fun threadMessages(row: JSONObject, unified: Boolean = query.account.isBlank()): List<JSONObject> {
        val thread = encode(row.str("thread_id"))
        val data = api.request("GET", "/mail/thread?id=$thread&unified=$unified") as JSONObject
        return data.getJSONArray("messages").objects().filter { unified || it.str("account_id") == row.str("account_id") }
    }

    fun collapseThread() {
        inlineJob?.cancel()
        expandedId = null
        inlineMessages = emptyList()
        inlineError = ""
    }

    fun expandThread(row: JSONObject) {
        if (row.id != expandedId) collapseThread()
        inlineJob?.cancel()
        inlineError = ""
        expandedId = row.id
        inlineJob = task({ inlineError = it }) {
            inlineMessages = threadMessages(row).ifEmpty { listOf(row) }
            gtdIndex.reload(this@Mailbox)
            refreshTags()
        }
    }

    private fun maybeScheduleAutoReplyDraft(row: JSONObject?, reply: String?) {
        fun cancel() {
            if (autoDraftJob?.isActive == true) {
                autoDraftJob?.cancel()
                autoDraftJob = null
                autoDraftToken++
            }
        }
        if (row == null || reply != null || api.demo) {
            cancel()
            return
        }
        val view = readerQueryFor(row)
        val single = singleReader
        if (current?.id != row.id || !autoOpenReplyDraftAllowed(prefs, view, row, webScope = true)) {
            cancel()
            return
        }
        val existing = composing
        if (existing != null && existing !in automaticReplySeeds) {
            cancel()
            return
        }
        if (manualDraftRequest != 0L || readerDraftStatus(row)?.exists != true) {
            cancel()
            return
        }
        val threadedNow = !single && threaded
        val accountId = view.account
        val revision = replyDraftRevision
        val key = listOf(
            row.id, view.account, view.folder, view.search, threadedNow.toString(),
            prefs.optBoolean("autoOpenReplyDrafts").toString(), revision.toString(),
            current?.id.orEmpty()
        ).joinToString("|")
        if (key == autoDraftHandledKey) return
        if (key == autoDraftKey && autoDraftJob?.isActive == true) return
        autoDraftJob?.cancel()
        autoDraftKey = key
        val token = ++autoDraftToken
        fun valid(): Boolean =
            token == autoDraftToken && single == singleReader && (single || query == view && threaded == threadedNow) &&
                replyDraftRevision == revision && current?.id == row.id &&
                prefs.optBoolean("autoOpenReplyDrafts") &&
                autoOpenReplyDraftAllowed(prefs, view, row, webScope = true) &&
                manualDraftRequest == 0L &&
                (composing == null || composing in automaticReplySeeds) &&
                readerDraftStatus(row)?.exists == true

        autoDraftJob = scope.launch {
            try {
                delay(350)
                if (!valid()) return@launch
                val seed = fetchReplyDraft(api, row, threadedNow, accountId)
                if (!valid()) return@launch
                if (seed == null) {
                    updateReplyDraftStatus(row.id, ReplyDraftStatus(exists = false, source = "live"))
                    autoDraftHandledKey = key
                    return@launch
                }
                val draft = seed.message ?: JSONObject()
                if (single && draft.str("account_id") != accountId) return@launch
                updateReplyDraftStatus(row.id, ReplyDraftStatus(
                    exists = true, accountId = draft.str("account_id"), source = "live"
                ))
                commitReplyDraftSeed(row, seed, automatic = true) { valid() }
                if (valid() || autoDraftToken == token) autoDraftHandledKey = key
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (valid()) {
                    updateReplyDraftStatus(row.id, ReplyDraftStatus(
                        exists = readerDraftStatus(row)?.exists == true,
                        error = e.userMessage(), source = "live"
                    ))
                    autoDraftHandledKey = key
                }
            }
        }
    }

    fun replyDraft(row: JSONObject) {
        openReplyDraftManually(row)
    }

    private fun openReplyDraftManually(row: JSONObject) {
        if (api.demo || row.id.isBlank()) {
            show(tr("저장된 답장을 찾을 수 없습니다."))
            return
        }
        val view = query
        val single = singleReader && current === row
        val scopeThreaded = !single && threaded
        val account = readerQueryFor(row).account
        val scopeCurrent = current?.id
        val scopeComposing = composing
        val sequence = ++draftRequestSequence
        manualDraftRequest = sequence
        autoDraftJob?.cancel()
        autoDraftToken++
        scope.launch {
            try {
                val seed = fetchReplyDraft(api, row, scopeThreaded, account)
                if (draftRequestSequence != sequence) return@launch
                val ownsContext = query == view && (if (single) singleReader else threaded == scopeThreaded) &&
                    current?.id == scopeCurrent && composing === scopeComposing
                if (!ownsContext) {
                    show(tr("선택한 메시지 또는 작성 창이 변경되어 답장 초안 열기가 취소되었습니다. 다시 열어 주세요."))
                    return@launch
                }
                if (seed == null) {
                    updateReplyDraftStatus(row.id, ReplyDraftStatus(exists = false, source = "live"))
                    show(tr("저장된 답장을 찾을 수 없습니다."))
                    return@launch
                }
                val draft = seed.message ?: JSONObject()
                if (single && draft.str("account_id") != account) return@launch
                val opened = commitReplyDraftSeed(row, seed, automatic = false) { true }
                if (opened) {
                    updateReplyDraftStatus(row.id, ReplyDraftStatus(
                        exists = true, accountId = draft.str("account_id"), source = "live"
                    ))
                } else {
                    show(tr("이 초안을 열기 전에 현재 메시지를 저장하고 첨부 파일을 확인하세요."))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (draftRequestSequence == sequence) show(e.userMessage())
            } finally {
                if (manualDraftRequest == sequence) {
                    manualDraftRequest = 0L
                    current?.let { maybeScheduleAutoReplyDraft(it, null) }
                }
            }
        }
    }

    // Opens a validated draft without losing an existing composer: an identical open draft stays
    // untouched; other pending work is parked in the minimized editor shelf before switching.
    private fun commitReplyDraftSeed(
        row: JSONObject, seed: ComposeSeed, automatic: Boolean, canSwitch: () -> Boolean
    ): Boolean {
        if (!canSwitch()) return false
        val draft = seed.message ?: return false
        val active = composing
        if (active != null && replyDraftMatchesSeed(active, draft)) {
            if (!automatic) automaticReplySeeds.remove(active)
            return true
        }
        val targetEditor = editors.firstOrNull { replyDraftMatchesSeed(it, draft) }
        if (active == null && targetEditor != null) {
            editors.remove(targetEditor)
            if (automatic) automaticReplySeeds[targetEditor] = true else automaticReplySeeds.remove(targetEditor)
            composing = targetEditor
            return true
        }
        if (active != null) {
            if (active.mode == "scheduled") return false
            if (active.session?.busy == true) return false
            val autoActive = active in automaticReplySeeds
            if (automatic && !autoActive) return false
            val preserve = if (autoActive) active.session?.dirty == true else composeSeedHasPendingData(active)
            if (preserve) {
                if (editors.none { it === active }) editors.add(active)
            } else if (autoActive) {
                automaticReplySeeds.remove(active)
            }
            composing = null
        }
        val existingEditor = targetEditor?.takeIf { it in editors }
        val opened = if (existingEditor != null) {
            editors.remove(existingEditor)
            existingEditor
        } else seed
        if (automatic) automaticReplySeeds[opened] = true else automaticReplySeeds.remove(opened)
        composing = opened
        return true
    }

    internal fun hasDraftInDraftsFolder(row: JSONObject): Boolean {
        if (query.search.isNotBlank() || !isDraft(row)) return false
        if (query.folder == "role:drafts") return true
        if (query.account.isBlank()) return false
        val draftPath = folders[query.account]?.firstOrNull {
            it.str("path") == query.folder && it.str("special_use").equals("\\Drafts", ignoreCase = true)
        }
        val mapped = accounts.find { it.id == query.account }?.optJSONObject("folder_mappings")?.str("drafts")
        return draftPath != null || mapped == query.folder || query.folder.equals("Drafts", true) ||
            query.folder.equals("Draft", true)
    }

    private suspend fun markConversationReadOnOpen(row: JSONObject, revision: Long) {
        val threadRow = isThreadRow(row)
        val unified = query.account.isBlank()
        val members = try {
            api.threadMembers(row, threadRow, unified, if (unified) null else row.str("account_id"))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { show(e.userMessage()); return }
        if (revision != manualReadRevision || current?.id != row.id) return
        val unread = members.filter { !it.read }
        if (unread.isEmpty()) return
        val unreadIds = unread.map { it.id }.toSet()
        val change = FlagChanges()
        fun patch(message: JSONObject): JSONObject {
            if (message.id == row.id) {
                var next = message.with("unread_count", (message.optInt("unread_count", unread.size) - unread.size).coerceAtLeast(0))
                if (message.id in unreadIds) next = next.with("is_read", true)
                return change.record(message, next)
            }
            return if (message.id in unreadIds) change.record(message, message.with("is_read", true)) else message
        }
        messages = messages.map(::patch)
        conversation = conversation.map(::patch)
        inlineMessages = inlineMessages.map(::patch)
        current = current?.let(::patch)
        windows.forEach { it.message = patch(it.message) }
        try {
            flags.withLock {
                for (batch in unread.chunked(BULK_LIMIT)) {
                    api.request("POST", "/mail/messages/bulk-read",
                        json("ids" to JSONArray(batch.map { it.id }), "read" to true))
                }
            }
            refreshCounts()
            if (change.sameView() && (threaded || query.unread || query.search.isNotEmpty() || query.starredFirst)) refresh()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            change.rollback(e.userMessage())
        }
    }

    fun open(row: JSONObject, inThread: Boolean = false, reply: String? = null) {
        if (!inThread && reply == null && hasDraftInDraftsFolder(row)) {
            openDraftForEdit(row)
            return
        }
        openReader(row, inThread, reply)
    }

    private fun openDraftForEdit(row: JSONObject) {
        val accountId = row.str("account_id")
        if (accounts.none { it.id == accountId && it.optBoolean("enabled", true) }) {
            openReader(row, false, null)
            return
        }
        val activeNow = composing
        if (activeNow?.mode == "draft" && activeNow.message?.id == row.id) return
        if (activeNow == null) {
            editors.firstOrNull { it.mode == "draft" && it.message?.id == row.id }?.let {
                restoreEditor(it)
                return
            }
        }
        val view = query
        val initialComposing = activeNow
        val initialCurrent = current?.id
        val sequence = ++directDraftRequest
        scope.launch {
            val body = try {
                api.request("GET", "/mail/messages/${encode(row.id)}/body?remoteImages=1") as JSONObject
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (directDraftRequest == sequence && query == view) {
                    openReader(row, false, null)
                }
                return@launch
            }
            if (directDraftRequest != sequence || query != view || composing !== initialComposing ||
                !hasDraftInDraftsFolder(row)) return@launch
            val bcc = try {
                when {
                    api.demo -> body.optJSONArray("bccAddresses") ?: JSONArray()
                    row.has("bcc_addresses") && !row.isNull("bcc_addresses") ->
                        row.optJSONArray("bcc_addresses") ?: JSONArray()
                    else -> (api.request("GET", "/mail/messages/${encode(row.id)}/bcc") as JSONObject)
                        .optJSONArray("bcc") ?: error("bcc")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (directDraftRequest == sequence && query == view) {
                    show(tr("임시 보관 메일을 읽기 전용으로 열었습니다") + " " +
                        tr("메일 서버에서 숨은참조 수신자를 불러오지 못했습니다. 이 상태로 저장하면 해당 수신자가 삭제됩니다. 잠시 후 다시 시도하세요."))
                    openReader(row, false, null)
                }
                return@launch
            }
            if (directDraftRequest != sequence || query != view || composing !== initialComposing ||
                current?.id != initialCurrent || !hasDraftInDraftsFolder(row)) return@launch
            val checked = JSONObject(row.toString()).put("bcc_addresses", bcc)
            val existingEditor = editors.firstOrNull { it.mode == "draft" && it.message?.id == row.id }
            if (existingEditor != null && composing == null) {
                restoreEditor(existingEditor)
                cacheReaderBody(row.id, body)
                return@launch
            }
            val active = composing
            if (active != null) {
                if (active.mode == "scheduled" || active.session?.busy == true) return@launch
                val autoActive = active in automaticReplySeeds
                val preserve = if (autoActive) active.session?.dirty == true else composeSeedHasPendingData(active)
                if (preserve && editors.none { it === active }) editors.add(active)
                composing = null
            }
            val reuse = existingEditor?.takeIf { it in editors }
            if (reuse != null) {
                editors.remove(reuse)
                automaticReplySeeds.remove(reuse)
                composing = reuse
            } else {
                val seed = ComposeSeed("draft", checked, body, accountId = accountId,
                    defaultSender = prefs.str("defaultSender"))
                seed.checkedReplyDraft = true
                composing = seed
            }
            cacheReaderBody(row.id, body)
        }
    }

    private fun openReader(
        row: JSONObject, inThread: Boolean, reply: String?,
        single: Boolean = singleReader && (inThread || current === row)
    ) {
        cancelPendingSearch()
        revalidation?.cancel()
        if (reply != null && !inThread && this.composeReplyFromList(row, reply == "replyAll")) return
        linkJob?.cancel()
        val previousId = current?.id
        autoDraftJob?.cancel()
        if (!inThread) closeMessage() else {
            if (previousId != row.id) dropRetainedUnread()
            bodyJob?.cancel()
            body = null
            bodyError = ""
        }
        val item = if (row.has("reply_from_email")) row.with("from_email", row.str("reply_from_email"))
            .put("from_name", row.str("reply_from_name")).put("subject", row.str("reply_subject")) else row
        if (previousId != item.id) {
            autoDraftToken++
            autoDraftKey = ""
            autoDraftHandledKey = ""
        }
        current = item
        singleReader = single
        val thread = row.str("thread_id")
        if (!inThread && thread.isNotBlank() && conversationMode == "pane") {
            threadJob = task {
                val rows = threadMessages(row, unified = !single && query.account.isBlank())
                if (current?.id == row.id) {
                    conversation = rows
                    refreshTags()
                }
            }
        }
        if (messages.none { it.id == row.id }) refreshTags()
        ensureSelectedReplyDraftIndicator(item)
        maybeScheduleAutoReplyDraft(row, reply)
        val threadRow = isThreadRow(row)
        val unreadCount = row.optInt("unread_count", if (row.read) 0 else 1)
        val readRevision = manualReadRevision
        val othersUnread = threadRow && unreadCount > if (row.read) 0 else 1
        bodyJob = task({ bodyError = it }) {
            val loaded = loadReaderBodyForPolicy(row)
            if (current?.id != row.id) return@task
            body = loaded
            prefetchNeighbors(row)
            if (reply != null && current?.id == row.id) compose(reply)
            if ((!row.read || othersUnread) && prefs.str("markReadBehavior") != "manual") {
                if (prefs.str("markReadBehavior") == "delay") delay(prefs.optInt("markReadDelay", 1).coerceIn(1, 10) * 1000L)
                if (current?.id == row.id && readRevision == manualReadRevision) {
                    if (othersUnread) {
                        markConversationReadOnOpen(row, readRevision)
                    } else if (current?.read == false) {
                        flag(listOf(current ?: row), "read", true, automatic = true)
                    }
                }
            }
        }
    }

    fun isDraft(row: JSONObject): Boolean {
        val path = row.str("folder")
        val id = row.str("account_id")
        val mapping = accounts.find { it.id == id }?.optJSONObject("folder_mappings")?.str("drafts")
        return row.optBoolean("is_draft") || folderRoleOf(row, accounts, folders) == "drafts" ||
            query.folder == "role:drafts" && query.search.isEmpty() && messages.any { it.id == row.id } ||
            path == mapping || path.equals("Drafts", true) ||
            folders[id]?.any { it.str("path") == path && it.str("special_use").equals("\\Drafts", ignoreCase = true) } == true
    }

    private fun dropRetainedUnread() {
        val id = retainedUnreadId ?: return
        retainedUnreadId = null
        if (query.unread) {
            messages = messages.filterNot { it.id == id }
            selection = selection - id
            if (expandedId == id) collapseThread()
        }
    }

    fun closeMessage() {
        revalidation?.cancel()
        singleDraftJob?.cancel()
        singleDraftJob = null
        singleDraft = null
        singleReader = false
        dropRetainedUnread()
        showImageConfirm = ""
        autoDraftJob?.cancel()
        autoDraftJob = null
        autoDraftToken++
        autoDraftKey = ""
        autoDraftHandledKey = ""
        bodyJob?.cancel()
        prefetchJob?.cancel()
        threadJob?.cancel()
        conversation = emptyList()
        current = null
        body = null
        bodyError = ""
    }

    fun compose(mode: String = "new", to: String = "", source: JSONObject? = current.takeUnless { mode == "new" },
                content: JSONObject? = body.takeIf { source != null }, openAiReply: Boolean = false) {
        if (accounts.none { it.optBoolean("enabled", true) }) {
            page = Page.ACCOUNTS
            return
        }
        if (source != null) editors.firstOrNull { it.message?.id == source.id && it.mode == mode }?.let {
            it.openAiReply = openAiReply
            restoreEditor(it)
            return
        }
        val account = source?.str("account_id") ?: query.account
        val seed = ComposeSeed(mode, source, content, to, account, prefs.str("defaultSender"))
        seed.checkedReplyDraft = true
        seed.openAiReply = openAiReply
        composing = seed
    }

    fun complete(message: String) {
        if (composing?.mode == "draft") closeMessage()
        val editedSchedule = composing?.mode == "scheduled" && page == Page.SCHEDULED
        composing = null
        if (editedSchedule) scheduleRevision++ else page = Page.MAIL
        show(message)
        refresh()
    }

    fun toggle(id: String) {
        if (selection.size >= 500 && id !in selection) return show(tr("한 번에 최대 500개까지 선택할 수 있습니다."))
        selection = if (id in selection) selection - id else selection + id
    }

    // Only revert objects this request still owns. A newer edit, fetched row, reader
    // or detached window must never be replaced by an old list snapshot.
    private inner class FlagChanges {
        private val view = query
        private val start = pageStart
        private val originals = java.util.IdentityHashMap<JSONObject, JSONObject>()

        fun sameView() = view == query && start == pageStart

        fun record(old: JSONObject, next: JSONObject): JSONObject {
            if (next !== old) originals[next] = originals[old] ?: old
            return next
        }

        fun rollback(message: String) {
            fun restore(row: JSONObject) = originals[row] ?: row
            messages = messages.map(::restore)
            conversation = conversation.map(::restore)
            inlineMessages = inlineMessages.map(::restore)
            current = current?.let(::restore)
            windows.forEach { window -> window.message = restore(window.message) }
            show(message)
            if (sameView() && !loading) refresh()
            refreshCounts()
        }
    }

    fun flag(rows: List<JSONObject>, kind: String, value: Boolean, automatic: Boolean = false,
             preserveSelection: Boolean = false) {
        if (rows.isEmpty()) return
        if (kind != "read" && kind != "star") return
        val visible = rows.distinctBy { it.id }.filter { it.id.isNotBlank() }
        if (visible.isEmpty()) return
        val starred = kind == "star"
        if (!starred && !automatic) {
            visible.forEach(GtdOpenTracker::cancelAutoReadFor)
            val opened = current
            if (opened != null && visible.any { candidate ->
                    candidate.id == opened.id || (candidate.str("thread_id").isNotEmpty() &&
                        candidate.str("thread_id") == opened.str("thread_id") &&
                        candidate.str("account_id") == opened.str("account_id"))
                }) manualReadRevision++
        }
        val field = if (starred) "is_starred" else "is_read"
        val threadFlags = visible.associate { it.id to isThreadRow(it) }
        val effectiveValue = if (starred && visible.size == 1) {
            val row = visible.first()
            if (threadFlags[row.id] == true && value && !row.starred && row.optBoolean("others_starred")) false else value
        } else value
        val unified = query.account.isBlank()
        val change = FlagChanges()
        fun updateVisible(row: JSONObject, current: JSONObject): JSONObject {
            val isThread = threadFlags[row.id] == true
            return if (!starred) {
                if (isThread) {
                    val next = current.with("is_read", effectiveValue)
                    next.put("unread_count", if (effectiveValue) 0 else maxOf(current.optInt("message_count", 1), 1))
                    next
                } else {
                    if (current.optBoolean(field) == effectiveValue) current
                    else {
                        val next = current.with(field, effectiveValue)
                        if (current.has("unread_count")) {
                            val delta = if (effectiveValue) -1 else 1
                            next.put("unread_count", (current.optInt("unread_count") + delta).coerceAtLeast(0))
                        }
                        next
                    }
                }
            } else if (isThread) {
                val next = current.with(field, effectiveValue)
                if (!effectiveValue) next.put("others_starred", false)
                next
            } else current.with(field, effectiveValue)
        }
        fun mapVisible(list: List<JSONObject>): List<JSONObject> = list.map { message ->
            val row = visible.find { it.id == message.id }
            if (row == null) message else change.record(message, updateVisible(row, message))
        }
        messages = mapVisible(messages)
        conversation = mapVisible(conversation)
        inlineMessages = mapVisible(inlineMessages)
        current = current?.let { message ->
            val row = visible.find { it.id == message.id }
            if (row == null) message else change.record(message, updateVisible(row, message))
        }
        windows.forEach { window -> window.message = mapVisible(listOf(window.message)).first() }
        if (!automatic && !preserveSelection) selection = emptySet()
        fun updateThreadCount(rowId: String, count: Int) {
            fun patch(list: List<JSONObject>) = list.map { message ->
                val row = visible.find { it.id == message.id }
                if (message.id == rowId && row != null && threadFlags[rowId] == true) {
                    val next = message.with("is_read", effectiveValue)
                    if (!starred) next.put("unread_count", if (effectiveValue) 0 else count)
                    change.record(message, next)
                } else message
            }
            messages = patch(messages)
            conversation = patch(conversation)
            inlineMessages = patch(inlineMessages)
            current = current?.let { patch(listOf(it)).first() }
            windows.forEach { window -> window.message = patch(listOf(window.message)).first() }
        }
        fun patchMembers(ids: Set<String>) {
            if (ids.isEmpty()) return
            fun patch(list: List<JSONObject>) = list.map { message ->
                if (visible.any { it.id == message.id }) message
                else if (message.id in ids) change.record(message, message.with(field, effectiveValue))
                else message
            }
            messages = patch(messages)
            conversation = patch(conversation)
            inlineMessages = patch(inlineMessages)
            current = current?.let { message ->
                if (visible.any { it.id == message.id }) message
                else if (message.id in ids) change.record(message, message.with(field, effectiveValue))
                else message
            }
            windows.forEach { window -> window.message = patch(listOf(window.message)).first() }
        }
        task(change::rollback) {
            val resolved = LinkedHashMap<String, List<JSONObject>>()
            for (row in visible) {
                resolved[row.id] = if (threadFlags[row.id] == true) {
                    api.threadMembers(row, true, unified, if (unified) null else row.str("account_id"))
                } else listOf(row)
            }
            for ((rowId, members) in resolved) {
                if (threadFlags[rowId] == true && !starred) updateThreadCount(rowId, members.size)
            }
            val ids = resolved.values.flatten().map { it.id }.filter { it.isNotBlank() }.distinct()
            patchMembers(ids.toSet())
            if (ids.isEmpty()) return@task
            flags.withLock {
                for (batch in ids.chunked(BULK_LIMIT)) {
                    val payload = json("ids" to JSONArray(batch), (if (starred) "starred" else "read") to effectiveValue)
                    api.request("POST", "/mail/messages/bulk-$kind", payload)
                }
            }
            if (!starred) refreshCounts()
            if (change.sameView() &&
                (threaded || (query.unread && effectiveValue && !starred) || (query.search.isNotEmpty() && !automatic) || query.starredFirst)) refresh()
        }
    }

    private fun advanceAfterRemoval(ids: Collection<String>) {
        val currentId = current?.id ?: return
        if (currentId !in ids) return
        val next = nextRowAfterRemoval(messages, currentId, ids.toSet(), prefs.str("afterRemove"), isSinglePaneNow())
        if (next != null) open(next) else closeMessage()
    }

    internal suspend fun bulkChange(ids: List<String>, action: String, target: String = "") {
        if (ids.isEmpty()) return
        val result = bulkRequest(api, ids, action, target)
        val changed = result.optJSONArray("ids")?.length() ?: 0
        if (changed < ids.size) throw IllegalStateException(
            if (result.optInt("noArchiveFolder", 0) > 0) tr("계정에 보관함이 없습니다.")
            else tr("선택한 메일 {1}개 중 {2}개를 처리했습니다.", ids.size, changed)
        )
    }

    private fun restoreRemoved(rows: List<JSONObject>, positions: Map<String, Int>) {
        if (rows.isEmpty()) return
        val present = rows.filter { canRestoreRemovedRow(true, positions[it.id] ?: -1) }
        if (present.isEmpty()) return
        val list = messages.toMutableList()
        present.sortedBy { positions.getValue(it.id) }.forEach { row ->
            if (list.none { it.id == row.id }) {
                val index = positions.getValue(row.id).coerceIn(0, list.size)
                list.add(index, row)
            }
        }
        messages = distinctInboxRows(list, threaded)
    }

    private fun threadRemovalKey(row: JSONObject): String? {
        val thread = row.str("thread_id")
        if (thread.isBlank()) return null
        return listOf(thread, row.str("account_id"), row.str("folder")).joinToString("\u0000")
    }

    // Delay irreversible IMAP operations. An IMAP move may replace the source UID entirely.
    internal fun removeWithUndo(rows: List<JSONObject>, action: String, notice: String? = null,
                                guardThreads: Boolean = false, commit: (suspend () -> Unit)? = null) {
        val distinct = rows.distinctBy { it.id }.filter { it.id.isNotBlank() }
        val ids = distinct.map { it.id }.toSet()
        val threadKeys: Set<String> =
            if (guardThreads) distinct.mapNotNull { threadRemovalKey(it) }.toSet() else emptySet()
        if (ids.isEmpty() || ids.any { it in removing } || threadKeys.any { it in removingThreads }) return
        val viewAtAction = query
        val pageAtAction = pageStart
        val positions = distinct.associate { row -> row.id to messages.indexOfFirst { it.id == row.id } }
        val inList = distinct.filter { (positions[it.id] ?: -1) >= 0 }
        fun viewUnchanged() = query == viewAtAction && pageStart == pageAtAction
        removing.addAll(ids)
        removingThreads.addAll(threadKeys)
        advanceAfterRemoval(ids)
        selection = emptySet()
        if (expandedId in ids) collapseThread()
        messages = messages.filterNot { it.id in ids }
        task(onError = {}) {
            var committing = false
            try {
                snackbar.currentSnackbarData?.dismiss()
                val result = withTimeoutOrNull(UNDO_TIMEOUT_MS) {
                    snackbar.showSnackbar(
                        notice ?: when (action) {
                            "archive" -> tr("메일 {1}개 보관", ids.size)
                            "move" -> tr("메일 {1}개 이동", ids.size)
                            "spam" -> tr("메일 {1}개 스팸 신고", ids.size)
                            "ham" -> tr("메일 {1}개 스팸 해제", ids.size)
                            else -> tr("메일 {1}개 삭제", ids.size)
                        },
                        tr("실행 취소"), duration = SnackbarDuration.Short
                    )
                }
                if (result == SnackbarResult.ActionPerformed) {
                    if (viewUnchanged() && inList.isNotEmpty()) restoreRemoved(inList, positions)
                } else {
                    committing = true
                    val failed = mutableSetOf<String>()
                    try {
                        if (commit != null) commit()
                        else {
                            val response = bulkRequest(api, ids.toList(), action)
                            val changed = response.optJSONArray("ids")?.length() ?: 0
                            if (changed < ids.size) {
                                val noArchive = response.optInt("noArchiveFolder", 0)
                                error(if (noArchive > 0) tr("계정에 보관함이 없습니다.")
                                    else tr("선택한 메일 {1}개 중 {2}개를 처리했습니다.", ids.size, changed))
                            }
                        }
                    } catch (e: PartialMutationException) {
                        failed.addAll(e.failedIds)
                        show(e.userMessage())
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        failed.addAll(ids)
                        show(e.userMessage())
                    }
                    if (failed.isNotEmpty() && viewUnchanged()) {
                        val restore = inList.filter { it.id in failed }
                        if (restore.isNotEmpty()) restoreRemoved(restore, positions)
                    }
                    val succeeded = ids - failed
                    windows.removeAll { it.message.id in succeeded }
                }
            } catch (e: CancellationException) {
                if (viewUnchanged() && inList.isNotEmpty()) restoreRemoved(inList, positions)
                throw e
            } catch (e: Exception) {
                if (viewUnchanged() && inList.isNotEmpty()) restoreRemoved(inList, positions)
                show(e.userMessage())
            } finally {
                removing.removeAll(ids)
                removingThreads.removeAll(threadKeys)
                if (scope.isActive && (committing || !viewUnchanged())) {
                    refresh()
                    refreshCounts()
                }
            }
        }
    }

    private fun scheduleRemoval(visible: List<JSONObject>, action: String, target: String) {
        if (action == "move") {
            if (visible.any { it.str("account_id") != visible.first().str("account_id") }) {
                show(tr("같은 계정의 메일만 함께 이동할 수 있습니다."))
                return
            }
            if (target.isBlank()) {
                show(tr("이동할 폴더를 선택하세요."))
                return
            }
        }
        val threadFlags = visible.associate { it.id to isThreadRow(it) }
        val scope = archiveScope()
        val unified = query.account.isBlank()
        val accountsNow = accounts
        val foldersNow = folders
        val single = visible.size == 1 && threadFlags[visible.first().id] != true && selection.isEmpty()
        fun runWithPlan(targets: List<JSONObject>) {
            val targetIds = targets.map { it.id }.filter { it.isNotBlank() }.distinct()
            if (targetIds.isEmpty()) return
            when (action) {
                "archive" -> removeWithUndo(visible, action, tr("메일 {1}개 보관", visible.size)) {
                    val response = bulkRequest(api, targetIds, "archive")
                    val changed = response.optJSONArray("ids")?.length() ?: 0
                    if (changed < targetIds.size) {
                        val noArchive = response.optInt("noArchiveFolder", 0)
                        error(if (noArchive > 0) tr("계정에 보관함이 없습니다.")
                            else tr("선택한 메일 {1}개 중 {2}개를 처리했습니다.", targetIds.size, changed))
                    }
                }
                "delete" -> removeWithUndo(visible, action, tr("메일 {1}개 삭제", visible.size)) {
                    singleOrBulkDelete(api, visible, targets, single)
                }
                "move" -> removeWithUndo(visible, action, tr("메일 {1}개 이동", visible.size)) {
                    val response = bulkRequest(api, targetIds, "move", target)
                    val changed = response.optJSONArray("ids")?.length() ?: 0
                    if (changed < targetIds.size) error(tr("선택한 메일 {1}개 중 {2}개를 처리했습니다.", targetIds.size, changed))
                    targets.map { it.str("account_id") }.filter { it.isNotBlank() }.distinct()
                        .forEach { accountId -> rememberFolder(accountId, target) }
                }
            }
        }
        if (threadFlags.values.none { it }) {
            runWithPlan(visible)
            return
        }
        mutating = true
        task(onError = { mutating = false; show(it) }) {
            try {
                val targets = collectThreadTargets(api, visible, threadFlags, unified, accountsNow, foldersNow, action, scope, target)
                mutating = false
                runWithPlan(targets)
            } catch (e: CancellationException) {
                mutating = false
                throw e
            }
        }
    }

    private fun scheduleSpam(visible: List<JSONObject>, action: String) {
        val state = selectionSpam(visible)
        if (action == "spam") {
            if (state.pending) {
                show(tr("스팸함 정보를 불러오는 중입니다. 잠시 후 다시 시도하세요."))
                return
            }
            if (visible.any { isSpamRow(it) }) {
                show(tr("이미 스팸함에 있는 메일이 포함되어 있습니다."))
                return
            }
            if (!state.enabled) {
                show(tr("계정에 스팸함이 설정되어 있지 않습니다."))
                return
            }
        } else if (state.action != "ham") {
            show(tr("스팸함에 있는 메일만 스팸 해제할 수 있습니다."))
            return
        }
        val notice = if (action == "spam") tr("메일 {1}개 스팸 신고", visible.size) else tr("메일 {1}개 스팸 해제", visible.size)
        removeWithUndo(visible, action, notice) {
            val failed = mutableSetOf<String>()
            var last: Throwable? = null
            for (row in visible) {
                try { api.request("POST", "/mail/messages/${encode(row.id)}/$action") }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { failed.add(row.id); last = e }
            }
            if (failed.isNotEmpty()) throw PartialMutationException(failed, last ?: IllegalStateException())
        }
    }

    private fun scheduleCopy(visible: List<JSONObject>, target: String) {
        if (visible.size != 1) {
            show(tr("폴더 복사는 메일 한 개만 선택할 수 있습니다."))
            return
        }
        val row = visible.first()
        val accountId = row.str("account_id")
        val account = accounts.find { it.id == accountId }
        val folder = folders[accountId]?.find { it.str("path") == target }
        if (folder == null || !canCopyFolder(folder, account, row.str("folder"))) {
            show(tr("이 폴더로는 복사할 수 없습니다."))
            return
        }
        mutating = true
        task({ mutating = false; show(it) }) {
            try {
                val plan = copyTargets(api, row, target)
                if (plan.alreadyThere) error(tr("이미 이 폴더에 있습니다."))
                var copied = 0
                var last: Throwable? = null
                for (targetRow in plan.targets) {
                    try {
                        api.request("POST", "/mail/messages/${encode(targetRow.id)}/copy", json("folder" to target))
                        copied++
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { last = e; break }
                }
                if (last != null) {
                    error(if (copied > 0) tr("메일 {1}개 중 {2}개를 복사했습니다.", plan.targets.size, copied) + " · " + last.userMessage()
                        else last.userMessage())
                }
                rememberFolder(accountId, target)
                selection = emptySet()
                show(tr("메일을 복사했습니다."))
            } finally { mutating = false }
        }
    }

    internal fun snooze(row: JSONObject, target: String, fromReader: Boolean) {
        if (mutating || row.id.isBlank()) return
        val until = try { snoozeTarget(target) } catch (e: Exception) { show(e.userMessage()); return }
        val unified = query.account.isBlank()
        // The reader may still hold the grouped row's message_count. Only the list represents
        // subject-only siblings. An individual snooze lets the server resolve its reply chain.
        val group = !fromReader && isThreadRow(row)
        val accountsNow = accounts
        val foldersNow = folders
        removeWithUndo(listOf(row), "snooze", tr("다시 알림을 설정했습니다."), guardThreads = group) {
            snoozeListRow(api, row, until, unified, accountsNow, foldersNow, group)
        }
    }

    private fun scheduleOther(visible: List<JSONObject>, action: String, target: String) {
        if (visible.size != 1) {
            show(tr("메일 한 개를 선택하세요."))
            return
        }
        val row = visible.first()
        val path = "/mail/messages/${encode(row.id)}"
        mutating = true
        task({ mutating = false; show(it); refresh() }) {
            try {
                var pending = 0
                when (action) {
                    "unsnooze" -> {
                        val response = api.request("POST", "$path/$action")
                        pending = unsnoozePendingCount(response)
                    }
                    "category" -> api.request("PATCH", "$path/category", json("category" to target))
                    "resnooze" -> api.request("PATCH", "$path/snooze", json("until" to snoozeTarget(target).toString()))
                    else -> error(tr("지원하지 않는 메일 작업입니다."))
                }
                if (action != "category") windows.removeAll { it.message.id == row.id }
                if (action == "category" && current?.id == row.id) current = current?.with("category", target)
                else if (action != "category") advanceAfterRemoval(setOf(row.id))
                selection = emptySet()
                refresh()
                refreshCounts()
                if (pending > 0) {
                    val view = query
                    val rounds = pendingUnsnoozeRefreshRounds(pending)
                    scope.launch {
                        repeat(rounds) {
                            delay(UNSNOOZE_PENDING_REFRESH_DELAY_MS)
                            if (!scope.isActive) return@launch
                            if (query == view) refresh()
                            refreshCounts()
                        }
                    }
                }
                show(when (action) {
                    "unsnooze" -> tr("다시 알림을 취소했습니다.")
                    "category" -> tr("분류를 변경했습니다.")
                    "resnooze" -> tr("다시 알림을 변경했습니다.")
                    else -> tr("메일을 처리했습니다.")
                })
            } finally { mutating = false }
        }
    }

    fun change(rows: List<JSONObject>, action: String, target: String = "") {
        if (mutating || rows.isEmpty()) return
        val visible = rows.distinctBy { it.id }.filter { it.id.isNotBlank() }
        if (visible.isEmpty()) return
        when (action) {
            "archive", "delete", "move" -> scheduleRemoval(visible, action, target)
            "spam", "ham" -> scheduleSpam(visible, action)
            "copy" -> scheduleCopy(visible, target)
            "snooze" -> if (visible.size == 1) snooze(visible.single(), target, fromReader = false)
                else show(tr("메일 한 개를 선택하세요."))
            "unsnooze", "resnooze", "category" -> scheduleOther(visible, action, target)
            else -> show(tr("지원하지 않는 메일 작업입니다."))
        }
    }

    internal fun showUnsubscribed(row: JSONObject) {
        unsubscribedLocally = unsubscribedLocally + row.id
        task(onError = {}) {
            snackbar.currentSnackbarData?.dismiss()
            val result = withTimeoutOrNull(UNDO_TIMEOUT_MS) {
                snackbar.showSnackbar(tr("구독 취소가 완료되었습니다."), tr("휴지통으로 이동"),
                    duration = SnackbarDuration.Long)
            }
            if (result == SnackbarResult.ActionPerformed) {
                val copy = JSONObject(row.toString())
                removeWithUndo(listOf(copy), "delete", tr("메일 {1}개 삭제", 1)) {
                    singleOrBulkDelete(api, listOf(copy), listOf(copy), single = true)
                }
            }
        }
    }

    fun pause() {
        cancelPendingSearch()
        revalidation?.cancel()
        categoryJob?.cancel()
        linkJob?.cancel()
        inlineJob?.cancel()
        autoDraftJob?.cancel()
        prefetchJob?.cancel()
        scheduledFeedJob?.cancel()
        scheduledBaseline?.cancel()
        prefsQueue.flush()
        clearRowPrefetch()
        resetReplyDraftState()
        microsoftLogin.stop()
        gtdIndex.clear()
        listJob?.cancel()
        loadJob?.cancel()
        idleRefresh?.cancel()
        tagsJob?.cancel()
        threadJob?.cancel()
        draftJob?.cancel()
        metadataJob?.cancel()
        bodyJob?.cancel()
    }

    fun close() {
        appearanceController?.close()
        appearanceController = null
        pause()
        prefsQueue.cancel()
        scheduledNotices.reset()
        cancelRemoteBodyRequests()
        synchronized(remoteImageLock) {
            activeReaderBodies.clear()
            clearOneTimeRemoteImageGrantsLocked()
        }
        cachedBodies = emptyMap()
        clearRowPrefetch()
        RuleRun.reset(this)
        automaticReplySeeds.clear()
        clearComposerHistory()
        editors.clear()
        windows.clear()
        aiHistory.clear()
        if (pictureCache.isInitialized()) pictures.evictAll()
        scope.cancel()
    }
}
