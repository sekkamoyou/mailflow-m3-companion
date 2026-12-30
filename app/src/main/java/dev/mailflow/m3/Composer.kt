@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.ScheduleSend
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

@Composable
fun ComposerScreen(
    api: MailApi, accounts: List<JSONObject>, seed: ComposeSeed,
    onClose: () -> Unit, onComplete: (String) -> Unit,
    workScope: CoroutineScope = rememberCoroutineScope(),
    undoSeconds: Int = 10,
    mail: Mailbox? = null,
    windowed: Boolean = false,
    canWindow: Boolean = false,
    onToggleWindow: (() -> Unit)? = null
) {
    val options = remember(accounts) { senders(accounts) }
    val appContext = LocalContext.current.applicationContext
    val composePrefs = remember(appContext) { appContext.getSharedPreferences("mailflow-compose", Context.MODE_PRIVATE) }
    var loadError by remember(seed) { mutableStateOf("") }
    var retry by remember(seed) { mutableIntStateOf(0) }
    val source = seed.recovered ?: seed
    LaunchedEffect(source, retry, options) {
        if (source.session != null) return@LaunchedEffect
        loadError = ""
        try {
            if (source.restore == null && !seed.checkedReplyDraft && source.mode.startsWith("reply") && seed.text.isEmpty() &&
                mail?.prefs?.optBoolean("autoOpenReplyDrafts") == true && source.message != null) {
                val existing = openReplyDraft(api, source.message)
                seed.checkedReplyDraft = true
                if (existing != null) {
                    seed.recovered = existing
                    return@LaunchedEffect
                }
            }
            // body.bccAddresses can be empty for an unsynced draft. Only /bcc checks the IMAP headers.
            val bcc = when {
                source.mode != "draft" -> JSONArray()
                api.demo -> source.body?.optJSONArray("bccAddresses") ?: JSONArray()
                source.message?.has("bcc_addresses") == true && !source.message.isNull("bcc_addresses") ->
                    source.message.getJSONArray("bcc_addresses")
                else -> {
                    val id = requireNotNull(source.message).getString("id")
                    (api.request("GET", "/mail/messages/${encode(id)}/bcc") as JSONObject).getJSONArray("bcc")
                }
            }
            val lastUsed = source.lastUsedAccountId.ifBlank {
                composePrefs.getString("lastFromAccount", "").orEmpty()
            }
            val working = if (lastUsed.isBlank() || source.lastUsedAccountId == lastUsed) source
                else source.copy(lastUsedAccountId = lastUsed)
            val bodyData = if (working.restore != null) working.body
                else withContext(Dispatchers.IO) { working.forwardBodyForCompose(api) }
            source.session = ComposerSession(withContext(Dispatchers.Default) {
                working.initialForm(options, bcc, bodyData, mail?.folders.orEmpty(),
                    plaintext = mail?.prefs?.optBoolean("plaintextEmail") == true)
            }).also {
                it.deferredNames = needsDeferredNames(it.form)
                if (source.mode == "scheduled") it.schedule(Instant.parse(source.message!!.str("sendAt")))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.userMessage()
        }
    }
    val state = source.session
    if (state == null) {
        fun leave() {
            if (source.mode == "scheduled") workScope.launch { runCatching { releaseSchedule(api, source.message!!) } }
            onClose()
        }
        BackHandler { leave() }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (loadError.isBlank()) CircularProgressIndicator() else {
                Text(loadError, color = MaterialTheme.colorScheme.error)
                TextButton({ retry++ }) { Text(tr("다시 시도")) }
                if (!seed.checkedReplyDraft && source.mode.startsWith("reply")) TextButton({
                    seed.checkedReplyDraft = true
                    retry++
                }) { Text(tr("새 답장 작성")) }
            }
            TextButton(::leave) { Text(tr("닫기")) }
        }
        return
    }
    val resolver = appContext.contentResolver
    val form = state.form
    val plaintext = mail?.prefs?.optBoolean("plaintextEmail") == true
    val sourceState = remember(state) { mutableStateOf(false) }
    val composeAccess by produceState<JSONObject?>(null, api, plaintext) {
        value = null
        if (mail != null && !api.demo && !plaintext) {
            try {
                value = api.request("GET", "/ai/status") as? JSONObject
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { value = null }
        }
    }
    val offerWriting = canOfferWriting(composeAccess, plaintext, sourceState.value)
    val reserveWindowResize = LocalComposeWindowResizeClearance.current
    val scheduled = source.message?.takeIf { source.mode == "scheduled" }
    val enabled = !state.busy && state.completed.isEmpty()
    val cursor = state.cursor
    DisposableEffect(cursor) {
        // The keyboard composition belongs to the current input connection only.
        onDispose {
            cursor.composition = null
            cursor.focusAfterObject = null
        }
    }
    var subjectFocused by remember { mutableStateOf(false) }
    var templateSelection by remember(state) { mutableStateOf<TextRange?>(null) }
    var replyAssistant by remember(source) { mutableStateOf(source.openAiReply) }
    var writing by remember(source) { mutableStateOf(replyAssistant) }
    LaunchedEffect(source) { source.openAiReply = false }
    var signatureEditor by remember { mutableStateOf(false) }
    var quoteEditor by remember { mutableStateOf(false) }
    var aiReplacement by remember { mutableStateOf<String?>(null) }
    var quoteExpanded by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    var confirmCloseAfter by remember { mutableStateOf(true) }
    var pendingSkipScheduledReview by remember { mutableStateOf(false) }
    var copies by remember {
        mutableStateOf(M3ComposeCopies(showCc = form.cc.isNotBlank(), showBcc = form.bcc.isNotBlank()))
    }
    var ccBccMenu by remember { mutableStateOf(false) }
    var focusCopy by remember { mutableStateOf<M3CopyField?>(null) }
    fun updateRecipientField(target: RecipientKind, raw: String, incoming: RecipientCopies) {
        val current = state.form
        if (incoming.bcc.isNotEmpty() || pendingCopies(raw).bcc.isNotEmpty()) state.mailtoBccConfirm = true
        var next = when (target) {
            RecipientKind.TO -> current.copy(to = raw)
            RecipientKind.CC -> current.copy(cc = raw)
            RecipientKind.BCC -> current.copy(bcc = raw)
        }
        if (incoming.cc.isNotEmpty()) next = next.copy(cc = appendNewChips(next.cc, incoming.cc))
        if (incoming.bcc.isNotEmpty()) next = next.copy(bcc = appendNewChips(next.bcc, incoming.bcc))
        if (next != current) state.edit(next)
        if (incoming.cc.isNotEmpty() || incoming.bcc.isNotEmpty()) {
            copies = copies.reveal(incoming.cc.isNotEmpty(), incoming.bcc.isNotEmpty())
        }
    }
    fun preflightRecipients(save: Boolean): Boolean {
        val current = state.form
        if (pendingCopies(current.to, current.cc, current.bcc).bcc.isNotEmpty()) state.mailtoBccConfirm = true
        val routed = current.routePendingMailto()
        if (routed != current) {
            state.edit(routed)
            if (routed.cc.isNotBlank() || routed.bcc.isNotBlank()) {
                copies = copies.reveal(routed.cc.isNotBlank(), routed.bcc.isNotBlank())
            }
        }
        return try {
            state.form.resolvedRecipients(save)
            true
        } catch (e: IllegalArgumentException) {
            state.error = e.message ?: tr("이메일 주소를 확인하세요.")
            false
        }
    }
    var fromMenu by remember { mutableStateOf(false) }
    var replyMenu by remember { mutableStateOf(false) }
    var scheduling by remember { mutableStateOf(false) }
    var timesOnly by remember { mutableStateOf(false) }
    var confirmImmediate by remember { mutableStateOf(false) }
    fun openSchedule(times: Boolean = false) {
        timesOnly = times
        scheduling = true
    }
    var prioritySheet by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    var formatFocus by remember { mutableIntStateOf(0) }
    var savedNotice by remember { mutableStateOf("") }
    var draftAttachConfirm by remember { mutableStateOf(false) }
    var draftSaveCloseAfter by remember { mutableStateOf(false) }
    var scheduledDraftConfirm by remember { mutableStateOf(false) }
    var scheduledDraftCloseAfter by remember { mutableStateOf(false) }
    var deleteDraftConfirm by remember { mutableStateOf(false) }
    var scheduledNotice by remember(state) { mutableStateOf<ScheduledCreationNotice?>(null) }
    var scheduledNoticeBusy by remember(state) { mutableStateOf(false) }
    var scheduledNoticeError by remember(state) { mutableStateOf("") }
    var restoring by remember(state) { mutableStateOf(false) }
    var clockNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sentResult by remember(state) { mutableStateOf<JSONObject?>(null) }
    var holdLost by remember(state) { mutableStateOf(false) }
    var holdReady by remember(state) { mutableStateOf(scheduled == null) }
    var dueClose by remember { mutableStateOf(false) }
    var dueCloseDiscarded by remember { mutableStateOf(false) }
    var dropActive by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val editHold = remember(state, scheduled?.str("id"), scheduled?.str("editToken")) {
        scheduled?.let { row ->
            ScheduledEditHold(
                id = row.str("id"), version = row.optInt("version"),
                initialToken = row.str("editToken").takeIf { it.isNotBlank() }, api = api,
                isDue = { scheduledHoldDue(row) },
                onLost = { error ->
                    holdLost = true
                    holdReady = false
                    state.error = scheduleErrorText(error)
                }
            )
        }
    }
    val canSubmit = enabled && form.sender != null &&
        (scheduled == null || (holdReady && !holdLost && editHold?.isHeld() == true))
    val canSave = canSubmit && !state.autosaving
    val ccFocus = remember { FocusRequester() }
    val bccFocus = remember { FocusRequester() }
    val subjectFocus = remember { FocusRequester() }
    val bodyFocus = remember { FocusRequester() }
    val toFocus = remember { FocusRequester() }
    var initialFocusDone by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (initialFocusDone) return@LaunchedEffect
        val target = if (initialComposeFocus(source) == ComposeFocus.EDITOR) bodyFocus else toFocus
        withFrameNanos { }
        runCatching { target.requestFocus() }
        initialFocusDone = true
    }
    LaunchedEffect(copies.showCc, copies.showBcc, focusCopy) {
        val target = focusCopy ?: return@LaunchedEffect
        val ready = when (target) {
            M3CopyField.CC -> copies.showCc
            M3CopyField.BCC -> copies.showBcc
        }
        if (!ready) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (target == M3CopyField.CC) ccFocus else bccFocus).requestFocus() }
        focusCopy = null
    }
    LaunchedEffect(state) { state.stopMinimizedDeliveryNotice(mail) }
    val dialogOpen by rememberUpdatedState(discard || confirm != null || templateSelection != null || sourceState.value || writing ||
        scheduling || signatureEditor || quoteEditor || aiReplacement != null ||
        scheduledNotice != null || scheduledNoticeBusy || scheduledDraftConfirm || overflow || prioritySheet)
    val firstRecipient = recipientEmail(recipientParts(form.to).first()).orEmpty()
    LaunchedEffect(state.deferredNames, firstRecipient) {
        if (!state.deferredNames || !firstRecipient.matches(directoryAddress)) return@LaunchedEffect
        delay(500)
        val recipient = firstRecipient
        try {
            val contact = lookupTemplateContact(api, state.form.to)
            if (state.busy || recipientEmail(recipientParts(state.form.to).first()).orEmpty() != recipient) {
                return@LaunchedEffect
            }
            if (contact == null) {
                if (!needsDeferredNames(state.form)) state.deferredNames = false
                return@LaunchedEffect
            }
            val current = state.form
            val filled = applyDeferredContactNames(current, contact)
            if (filled != current) {
                val selection = cursor.selection
                cursor.selection = TextRange(
                    selection.start.coerceAtMost(filled.text.length),
                    selection.end.coerceAtMost(filled.text.length)
                )
                state.edit(filled)
            }
            if (!needsDeferredNames(state.form)) state.deferredNames = false
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { state.error = e.userMessage() }
    }
    LaunchedEffect(state, scheduled, editHold) {
        if (scheduled == null || editHold == null) return@LaunchedEffect
        val started = editHold.start(takeover = false)
        holdReady = started.ok
        if (!started.ok) {
            holdLost = true
            state.error = started.error?.let { scheduleErrorText(it) } ?: tr("예약 편집 권한을 확인하지 못했습니다.")
        }
    }
    if (scheduled != null && editHold != null) LaunchedEffect(state, scheduled, editHold) {
        while (isActive) {
            if (!holdLost) {
                if (!editHold.renew()) break
            }
            delay(SCHEDULE_HOLD_RENEW_MS)
        }
    }
    val scheduledId = scheduled?.str("id")
    if (scheduledId != null && editHold != null && mail != null) {
        val hold = editHold
        LaunchedEffect(scheduledId, hold, mail) {
            var handledRevision = mail.scheduleRevision
            var pendingRevision = handledRevision
            snapshotFlow {
                Triple(
                    mail.scheduleRevision,
                    state.busy || state.autosaving,
                    holdReady && !holdLost && hold.isHeld()
                )
            }.collect { (revision, blocked, active) ->
                if (revision != handledRevision) pendingRevision = maxOf(pendingRevision, revision)
                if (pendingRevision == handledRevision || blocked || !active) return@collect
                val target = pendingRevision
                val stillHeld = hold.check()
                handledRevision = target
                if (pendingRevision == target) pendingRevision = handledRevision
                holdReady = if (stillHeld) hold.isHeld() else false
            }
        }
    }
    DisposableEffect(lifecycleOwner, editHold, scheduled) {
        if (scheduled == null || editHold == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    workScope.launch {
                        if (!holdLost) {
                            if (!editHold.check()) holdReady = false else holdReady = editHold.isHeld()
                        }
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }
    DisposableEffect(scheduled, editHold) {
        onDispose {
            if (scheduled != null && editHold != null) {
                workScope.launch { runCatching { editHold.release(unloading = true) } }
            }
        }
    }
    LaunchedEffect(scheduledNotice) {
        if (scheduledNotice == null) return@LaunchedEffect
        while (isActive) {
            clockNow = System.currentTimeMillis()
            if (!scheduledNotice!!.undoAvailable(clockNow)) break
            delay(250)
        }
    }
    val autosave = !api.demo && scheduled == null && mail?.prefs?.optBoolean("autosaveDrafts", true) == true
    fun saveAutomatically(minimizing: Boolean = false): Job? {
        if (!autosave || !state.canAutosaveNow(source, dialogOpen, minimizing = minimizing)) return null
        val snapshot = state.form
        state.autosaving = true
        // A server append may already have happened when the editor is minimized or rotated.
        // Track it in the retained scope and never race it with a second save. Background autosave
        // never uploads unsaved attachments; those stay dirty with their warning until sent or
        // explicitly saved.
        val job = workScope.launch {
            try {
                state.saveDraft(source, api, resolver, snapshot, includeAttachments = false, plaintext = plaintext)
                state.noteAutosaveSuccess()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                state.noteAutosaveFailure(tr("자동 저장 실패 · ") + e.userMessage())
                if (minimizing) mail?.show(state.autosaveError)
            } finally { state.autosaving = false }
        }
        state.autosaveJob = job
        return job
    }
    fun minimizeComposer() {
        val target = mail ?: return
        if (scheduledNoticeBusy) return
        if (state.isDeliveryPending) {
            target.minimizeEditor(seed)
            if (target.editors.any { it === seed }) state.startMinimizedDeliveryNotice(target, workScope)
            return
        }
        if (state.busy) return
        val block = state.minimizeBlockMessage(source)
        if (block != null) {
            state.error = block
            return
        }
        if (state.pendingSubmit != null) {
            state.error = tr("전송을 준비하는 중에는 최소화할 수 없습니다.")
            return
        }
        if (!autosave || !state.dirty) {
            target.minimizeEditor(seed)
            return
        }
        // A switch owns what is on screen: wait for the autosave (or write it now) before
        // minimizing, and keep the composer open if it could not be saved.
        workScope.launch {
            if (state.autosaving) state.autosaveJob?.join()
            else if (state.canAutosaveNow(source, dialogOpen, minimizing = true)) {
                saveAutomatically(minimizing = true)?.join()
            }
            if (target.composing !== seed) return@launch
            if (state.pendingSubmit != null) {
                state.error = tr("전송을 준비하는 중에는 최소화할 수 없습니다.")
                return@launch
            }
            if (state.dirty) {
                val blockNow = state.minimizeBlockMessage(source)
                if (blockNow != null) {
                    state.error = blockNow
                    return@launch
                }
                if (state.autosaveError.isBlank() && state.canAutosaveNow(source, dialogOpen, minimizing = true)) {
                    saveAutomatically(minimizing = true)?.join()
                }
            }
            if (state.dirty || state.autosaveError.isNotBlank()) {
                state.error = state.autosaveError.ifBlank { tr("저장하지 않은 변경 사항이 있습니다. 저장한 뒤 최소화하세요.") }
                return@launch
            }
            if (target.composing === seed) target.minimizeEditor(seed)
        }
    }
    LaunchedEffect(state, autosave) {
        if (!autosave) return@LaunchedEffect
        while (isActive) {
            delay(1000)
            saveAutomatically()
        }
    }
    DisposableEffect(lifecycleOwner, state, autosave) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && autosave) {
                workScope.launch { saveAutomatically(minimizing = true) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun attachUris(uris: List<Uri>) {
        val usable = uris.filter { it.scheme == "content" }.distinct()
        if (usable.isEmpty() || state.busy) return
        workScope.launch {
            state.busy = true
            try {
                val files = withContext(Dispatchers.IO) { usable.map { resolver.mailFile(it) } }
                state.busy = false
                if (files.isNotEmpty()) {
                    state.edit(state.form.copy(files = addMailFiles(state.form.files, files)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.busy = false
                state.error = e.userMessage()
            } finally {
                state.busy = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty() || state.busy) return@rememberLauncherForActivityResult
        attachUris(uris)
    }
    val dropTarget = remember(resolver, state) {
        object : DragAndDropTarget {
            private fun droppedUris(event: DragAndDropEvent): List<Uri> {
                val clip = event.toAndroidDragEvent().clipData ?: return emptyList()
                return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            }
            override fun onEntered(event: DragAndDropEvent) { dropActive = true }
            override fun onExited(event: DragAndDropEvent) { dropActive = false }
            override fun onEnded(event: DragAndDropEvent) { dropActive = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dropActive = false
                val uris = droppedUris(event)
                if (uris.isEmpty()) return false
                attachUris(uris)
                return true
            }
        }
    }
    fun leave(keepPaused: Boolean? = null) {
        if (scheduledNoticeBusy) return
        if (scheduled == null) {
            if (state.savedCopy != null || source.mode == "draft") {
                if (source.mode == "draft") mail?.closeMessage()
                mail?.refresh()
            }
            onClose()
            return
        }
        if (editHold == null) { onClose(); return }
        state.busy = true
        workScope.launch {
            try {
                if (holdLost || !editHold.isHeld()) {
                    editHold.settle()
                    state.busy = false
                    onClose()
                    return@launch
                }
                val paused = keepPaused ?: scheduledHoldDue(scheduled)
                editHold.handBack(keepPaused = paused)
                editHold.settle()
                state.busy = false
                val scheduledId = scheduled.str("id")
                val subject = form.subject
                onClose()
                if (paused) mail?.let { target ->
                    target.scope.launch { showScheduledPausedNotice(target, scheduledId, subject) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = scheduledApiFailure(e)
                state.busy = false
                if (failure != null && failure.status in setOf(404, 409)) {
                    editHold.settle()
                    onClose()
                } else {
                    state.error = scheduleErrorText(e)
                }
            }
        }
    }
    fun revertScheduledChanges() {
        if (scheduled == null) return
        state.form = state.saved
        val original = runCatching { Instant.parse(scheduled.str("sendAt")) }.getOrNull()
        if (original != null && state.sendAt != original) state.schedule(original)
    }
    fun hasSavedDraftPointer(): Boolean {
        if (scheduled != null) return false
        val pointer = state.savedCopy ?: source.message?.takeIf {
            source.mode == "draft" && it.str("account_id").isNotBlank() &&
                it.optLong("uid") > 0 && it.str("folder").isNotBlank()
        }
        return pointer != null
    }
    fun requestDiscard() {
        if (scheduled != null || scheduledNoticeBusy || scheduledNotice != null) return
        if (!enabled || state.busy || state.discarding) return
        val restored = source.restore != null && (
            form.to.isNotBlank() || form.cc.isNotBlank() || form.bcc.isNotBlank() ||
            form.subject.isNotBlank() || form.text.isNotBlank() || form.files.isNotEmpty())
        if (!state.dirty && !hasSavedDraftPointer() && !restored) {
            leave()
            return
        }
        deleteDraftConfirm = true
    }
    fun discardAndClose() {
        discard = false
        if (scheduled != null) {
            if (state.dirty || state.sendAt != Instant.parse(scheduled.str("sendAt"))) {
                revertScheduledChanges()
                if (scheduledHoldDue(scheduled)) {
                    dueCloseDiscarded = true
                    dueClose = true
                } else leave()
            } else if (scheduledHoldDue(scheduled)) {
                dueCloseDiscarded = false
                dueClose = true
            } else leave()
            return
        }
        if (state.busy || state.discarding) return
        state.busy = true
        state.discarding = true
        workScope.launch {
            try {
                // A running autosave would recreate or replace the draft after the delete.
                state.autosaveJob?.join()
                val pointer = state.savedCopy ?: source.message?.takeIf {
                    source.mode == "draft" && it.str("account_id").isNotBlank() &&
                        it.optLong("uid") > 0 && it.str("folder").isNotBlank()
                }?.let {
                    json("uid" to it.optLong("uid"), "folder" to it.str("folder"), "account_id" to it.str("account_id"))
                }
                if (pointer != null) {
                    deleteSavedDraft(api, pointer)
                    state.savedCopy = null
                }
                state.discarding = false
                state.busy = false
                leave()
            } catch (e: CancellationException) {
                state.discarding = false
                state.busy = false
                throw e
            } catch (_: Exception) {
                state.discarding = false
                state.busy = false
                state.error = tr("임시 메일을 삭제하지 못했습니다. 다시 시도하세요.")
            }
        }
    }
    fun sendNowOnClose() {
        dueClose = false
        if (scheduled == null || state.busy) return
        state.busy = true
        state.error = ""
        workScope.launch {
            try {
                val token = editHold?.token() ?: scheduled.str("editToken")
                val payload = scheduledSendNowPayload(confirmed = needsSendConfirmation(scheduled), editToken = token)
                val hold = editHold
                if (hold != null) hold.exclusive {
                    api.request("POST", "${scheduled.schedulePath}/send-now", payload)
                    hold.settle()
                } else api.request("POST", "${scheduled.schedulePath}/send-now", payload)
                state.busy = false
                onClose()
                mail?.refresh()
                mail?.show(tr("지금 보내는 중입니다."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = scheduledApiFailure(e)
                if (failure?.code == "hold_lost") {
                    editHold?.markLost()
                    holdLost = true
                    holdReady = false
                }
                state.busy = false
                state.error = scheduledActionErrorText(e)
            }
        }
    }
    fun close() {
        if (scheduledNoticeBusy || scheduledNotice != null) return
        if (!enabled || state.busy || state.autosaving) return
        if (scheduled != null) {
            val timeChanged = scheduledTimeChanged(source, state)
            if (state.dirty || timeChanged) {
                discard = true
                return
            }
            if (scheduledHoldDue(scheduled)) {
                dueCloseDiscarded = false
                dueClose = true
            } else leave()
            return
        }
        val restoredPossiblyEmpty = source.restore != null && (
            form.to.isNotBlank() || form.cc.isNotBlank() || form.bcc.isNotBlank() ||
            form.subject.isNotBlank() || form.text.isNotBlank() || form.files.isNotEmpty())
        if (!state.dirty && state.savedCopy == null && !restoredPossiblyEmpty &&
            source.files.isEmpty() && source.text.isEmpty() && form.files.isEmpty()) leave()
        else if (!state.dirty && state.savedCopy != null) leave()
        else discard = true
    }
    fun submit(save: Boolean, closeAfter: Boolean = true, includeAttachments: Boolean = true) {
        confirm = null
        discard = false
        if (!canSubmit || state.busy || state.completed.isNotBlank()) return
        if (scheduled != null && (!holdReady || holdLost || editHold?.isHeld() != true)) {
            if (!holdLost) state.error = tr("예약 편집 권한을 확인하는 중입니다.")
            return
        }
        if (state.autosaving) {
            if (save) return
            state.pendingSubmit = PendingComposerSend(
                save = false, closeAfter = closeAfter, includeAttachments = includeAttachments, confirmed = true)
            return
        }
        if (!preflightRecipients(save)) return
        val sendForm = state.form
        val preserveDraftFiles = draftOverwriteBlocked(source, sendForm) ||
            (scheduled == null && state.saved.files.isNotEmpty() && sendForm.files.isNotEmpty())
        if (save && !includeAttachments && preserveDraftFiles) {
            state.error = tr("첨부파일이 있는 기존 임시 메일은 본문만 저장할 수 없습니다. 첨부를 포함해 저장하거나 첨부를 해제하세요.")
            return
        }
        val senderId = sendForm.sender?.id.orEmpty()
        state.pendingSubmit = null
        state.busy = true
        state.error = ""
        if (save) savedNotice = ""
        workScope.launch {
            try {
                if (save) {
                    val token = editHold?.token() ?: scheduled?.str("editToken").orEmpty()
                    val hold = editHold
                    val result = if (scheduled != null && hold != null) {
                        hold.exclusive {
                            val saved = if (state.savedCopy != null && !state.dirty && !state.uncertainSave && includeAttachments)
                                state.savedCopy!!
                            else state.saveDraft(source, api, resolver, sendForm, includeAttachments, token, plaintext)
                            hold.settle()
                            saved
                        }
                    } else {
                        val saved = if (state.savedCopy != null && !state.dirty && !state.uncertainSave && includeAttachments)
                            state.savedCopy!!
                        else state.saveDraft(source, api, resolver, sendForm, includeAttachments, token, plaintext)
                        if (scheduled != null) hold?.settle()
                        saved
                    }
                    state.recordResult(result, true, api.demo)
                    if (closeAfter) {
                        // recordResult marks completion; the completion effect closes the composer.
                    } else {
                        state.completed = ""
                        savedNotice = if (api.demo) tr("데모 임시보관함에 저장됨") else tr("임시 저장됨")
                    }
                    return@launch
                }
                val payload = withContext(Dispatchers.Default) { sendForm.payload(source, false, state.savedCopy, plaintext) }
                sendForm.attach(payload, false, api, resolver, source, state.draftParts)
                if (scheduled != null) {
                    val row = JSONObject(scheduled.toString())
                    val token = editHold?.token() ?: row.str("editToken")
                    if (token.isNotBlank()) row.put("editToken", token)
                    val data = editedSchedulePayload(row, payload, state.sendAt, confirmed = needsSendConfirmation(scheduled))
                    val hold = editHold
                    val result = if (hold != null) hold.exclusive {
                        (api.request("PUT", scheduled.schedulePath, data) as JSONObject).also { hold.settle() }
                    } else (api.request("PUT", scheduled.schedulePath, data) as JSONObject)
                    state.finishScheduledEdit(api, row, result)
                    return@launch
                }
                if (state.sendAt != null) {
                    val sendAt = state.sendAt!!
                    val activeReply = sendForm.reply
                    val scheduledMode = when {
                        activeReply != null -> if (activeReply.all) "replyAll" else "reply"
                        source.mode == "forward" || sendForm.files.any { it.originalId.isNotBlank() } -> "forward"
                        else -> source.mode
                    }
                    val request = state.scheduledPayload(payload, source.mode, source.message)
                    val contextAccount = accounts.firstOrNull { it.str("id") == source.message?.str("account_id") }
                        ?: sendForm.sender?.account
                    val context = scheduledComposeContextFor(
                        scheduledMode, source.message, contextAccount, mail?.folders.orEmpty()
                    )
                    if (context != null) request.put("compose", context) else request.remove("compose")
                    val result = api.request("POST", "/mail/scheduled", request) as JSONObject
                    if (!api.demo && senderId.isNotBlank()) {
                        composePrefs.edit { putString("lastFromAccount", senderId) }
                    }
                    state.recordResult(result, false, api.demo)
                    if (!api.demo && result.str("id").isNotBlank()) {
                        scheduledNotice = scheduledCreationNotice(
                            result.str("id"), sendAt, sendForm.subject,
                            restore = captureComposeRestore(source, sendForm))
                    }
                } else {
                    payload.put("undoSeconds", if (api.demo) 0 else undoSeconds)
                    val response = api.request("POST", "/mail/send", payload, state.key) as JSONObject
                    if (!api.demo && senderId.isNotBlank()) {
                        composePrefs.edit { putString("lastFromAccount", senderId) }
                    }
                    val outcome = state.reconcilePendingSend(api, response)
                    val minimized = mail != null && mail.composing !== seed && mail.editors.any { it === seed }
                    when (outcome.phase) {
                        SendPhase.SENT -> {
                            val result = outcome.result ?: JSONObject()
                            sentResult = result
                            state.recordResult(result, false, api.demo)
                            if (minimized) {
                                val target = mail!!
                                state.stopMinimizedDeliveryNotice(target)
                                state.detachMinimizedSeed(target, seed)
                                val summary = listOf(state.completed, state.deliveryWarning)
                                    .filter { it.isNotBlank() }.joinToString("\n")
                                    .ifBlank { tr("메시지가 전송되었습니다") }
                                notifyMinimizedSendResult(target, summary, result, senderId)
                                if (target.composing == null) target.refresh()
                            }
                        }
                        SendPhase.CANCELLED -> {
                            state.clearSendKey()
                            if (minimized) {
                                state.stopMinimizedDeliveryNotice(mail)
                                notifyMinimizedSendResult(mail!!, tr("보내기를 취소했습니다."), null, senderId)
                            }
                        }
                        SendPhase.FAILED, SendPhase.UNKNOWN -> {
                            if (outcome.resetKey) state.clearSendKey()
                            state.error = outcome.error
                            if (minimized) {
                                state.stopMinimizedDeliveryNotice(mail)
                                notifyMinimizedSendResult(mail!!, outcome.error, null, senderId)
                            }
                        }
                        else -> {}
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (scheduled != null || state.sendAt != null) {
                    val failure = scheduledApiFailure(e)
                    if (scheduled != null && failure?.code == "hold_lost") {
                        editHold?.markLost()
                        holdLost = true
                        holdReady = false
                    }
                    state.error = scheduleErrorText(e)
                } else {
                    state.error = e.userMessage()
                }
            } finally {
                state.busy = false
            }
        }
    }
    val simplified = form.document.needsReview
    val emptyReply = source.mode.startsWith("reply") && form.text.isBlank() && form.files.isEmpty()
    fun requestSubmit(
        save: Boolean, closeAfter: Boolean = true, skipAttachWarning: Boolean = false,
        skipScheduledReview: Boolean = false, immediate: Boolean = false
    ) {
        discard = false
        if (scheduled != null && (!holdReady || holdLost || editHold?.isHeld() != true)) {
            if (!holdLost) state.error = tr("예약 편집 권한을 확인하는 중입니다.")
            return
        }
        if (state.autosaving) {
            if (save) return
            pendingSkipScheduledReview = skipScheduledReview
            state.pendingSubmit = PendingComposerSend(
                save = false, closeAfter = closeAfter, skipAttachWarning = skipAttachWarning, confirmed = false)
            return
        }
        state.pendingSubmit = null
        if (save && source.mode == "draft" && !state.dirty && !state.uncertainSave) {
            if (closeAfter) leave() else savedNotice = tr("임시 저장됨")
            return
        }
        if (!preflightRecipients(save)) return
        if (save && scheduled != null && !skipAttachWarning) {
            if (scheduledDraftSaveWarning(form) != null) {
                scheduledDraftCloseAfter = true
                scheduledDraftConfirm = true
                return
            }
        }
        if (save && scheduled == null && form.files.isNotEmpty() && !skipAttachWarning) {
            draftSaveCloseAfter = closeAfter
            draftAttachConfirm = true
            return
        }
        if ((scheduled != null && !skipScheduledReview) || simplified || state.uncertainSave || !save &&
            (source.externallyShared || source.mailtoLink || state.mailtoBccConfirm || emptyReply ||
                form.subject.isBlank() || attachmentReminderNeeded(form))) {
            confirmCloseAfter = if (save && scheduled != null) true else closeAfter
            confirmImmediate = immediate && scheduled != null && !save
            confirm = save
        } else submit(save, closeAfter)
    }
    LaunchedEffect(state.autosaving, state.pendingSubmit, state.busy, state.completed, state.form) {
        val pending = state.pendingSubmit ?: return@LaunchedEffect
        if (state.completed.isNotEmpty()) {
            state.pendingSubmit = null
            pendingSkipScheduledReview = false
            return@LaunchedEffect
        }
        if (state.autosaving || state.busy) return@LaunchedEffect
        state.pendingSubmit = null
        val skipScheduledReview = pendingSkipScheduledReview
        pendingSkipScheduledReview = false
        if (pending.confirmed) submit(pending.save, pending.closeAfter, pending.includeAttachments)
        else requestSubmit(pending.save, pending.closeAfter, pending.skipAttachWarning, skipScheduledReview)
    }
    BackHandler {
        if (overflow) overflow = false
        else if (prioritySheet) prioritySheet = false
        else if (scheduledNotice == null && !scheduledNoticeBusy) close()
    }
    LaunchedEffect(savedNotice) {
        if (savedNotice.isBlank()) return@LaunchedEffect
        delay(3000)
        savedNotice = ""
    }
    LaunchedEffect(state.completed, state.deliveryWarning, scheduledNotice) {
        if (!restoring && state.completed.isNotEmpty() && state.deliveryWarning.isEmpty() && scheduledNotice == null) {
            val message = state.completed
            val result = sentResult
            val accountId = state.form.sender?.id.orEmpty()
            onComplete(message)
            if (mail != null && result != null && sentCopyOpenable(result) && accountId.isNotBlank()) {
                mail.scope.launch {
                    delay(150)
                    mail.snackbar.currentSnackbarData?.dismiss()
                    val action = mail.snackbar.showSnackbar(message, actionLabel = tr("보기"), duration = SnackbarDuration.Long)
                    if (action == SnackbarResult.ActionPerformed) {
                        launchSentCopy(mail, accountId, result) { mail.show(tr("보낸 편지함에서 메시지를 찾을 수 없습니다.")) }
                    }
                }
            }
        }
    }
    val selection = templateSelection
    if (selection != null) {
        // Use the exact range captured when opening the library.
        TemplatesLibrary(
            api = api,
            back = { cursor.selection = selection; templateSelection = null },
            form = form,
            insert = { snippet ->
                cursor.selection = selection
                cursor.record(form.document)
                val nextForm = form.copy(
                    document = cursor.insert(form.document, snippet.content),
                    subject = form.subject.ifBlank { snippet.subject }
                )
                state.edit(nextForm)
                state.deferredNames = needsDeferredNames(nextForm)
                templateSelection = null
            },
            selection = selection,
            plainText = mail?.prefs?.optBoolean("plaintextEmail") == true
        )
    }
    fun applyAi(text: String) {
        cursor.record(form.document)
        val next = applyAiResult(text, plaintext)
        cursor.place(next.text.length)
        state.edit(form.copy(document = next))
        aiReplacement = null
    }
    if (writing && mail != null) {
        val account = form.sender?.account
        val alias = account?.optJSONArray("aliases")?.objects()?.find { it.str("id") == form.sender?.aliasId }
        val senderName = alias?.str("name").orEmpty().ifBlank {
            account?.str("sender_name").orEmpty().ifBlank { account?.str("name").orEmpty() }
        }
        val replyContext = source.mode == "reply" || source.mode == "replyAll"
        WritingAssist(
            mail = mail,
            original = form.text,
            close = { writing = false; replyAssistant = false },
            context = WritingAssistContext(
                startInReply = replyAssistant,
                subject = form.subject,
                to = form.to,
                senderName = senderName.ifBlank { null },
                signatureHtml = form.editedSignature ?: form.sender?.signatureHtml.orEmpty(),
                signatureEnabled = form.signature,
                plaintextEmail = mail.prefs.optBoolean("plaintextEmail"),
                replyMessage = source.message?.takeIf { replyContext },
                replyBody = source.body?.takeIf { replyContext },
                replyBodyText = form.quote?.text ?: source.body?.str("text")?.takeIf { replyContext }
            )
        ) {
            if (form.document.rich) aiReplacement = it else applyAi(it)
        }
    }
    aiReplacement?.let { response ->
        AlertDialog(onDismissRequest = { aiReplacement = null },
            title = { Text(tr("작성한 본문을 바꿀까요?")) },
            text = { Text(tr("기존 본문의 서식, 표와 이미지가 AI가 작성한 일반 텍스트로 바뀝니다.")) },
            confirmButton = { TextButton({ applyAi(response) }) { Text(tr("바꾸기")) } },
            dismissButton = { TextButton({ aiReplacement = null }) { Text(tr("취소")) } })
    }
    if (signatureEditor) {
        RegionEditor(tr("이 메일의 서명"), form.editedSignature ?: form.sender?.signatureHtml.orEmpty(), { signatureEditor = false }) {
            state.edit(form.copy(editedSignature = it.toHtml(), signature = it.text.isNotBlank()))
            signatureEditor = false
        }
    }
    if (quoteEditor) form.quote?.let { quote ->
        RegionEditor(tr("인용문 편집"), quote.html, { quoteEditor = false }) {
            state.edit(form.copy(quote = if (it.text.isBlank()) null else MailQuote(editedQuoteText(it.text), it.toHtml())))
            quoteEditor = false
        }
    }
    val scheduledMeta = remember(scheduled) { scheduled?.let(::scheduledComposeMeta) }
    val replyMode = form.reply != null || source.mode == "reply" || source.mode == "replyAll"
    val replyAll = form.reply?.all ?: (source.mode == "replyAll")
    val title = when {
        scheduled != null && scheduledMeta?.isForward == true -> tr("전달")
        scheduled != null && replyMode -> if (replyAll) tr("전체 답장") else tr("답장")
        source.mode == "scheduled" -> tr("예약 메일 수정")
        replyMode -> if (replyAll) tr("전체 답장") else tr("답장")
        source.mode == "forward" -> tr("전달")
        source.mode == "draft" -> tr("임시 메일")
        else -> tr("새 메일")
    }
    val sendLabel = when {
        scheduled != null && state.sendAt != null -> tr("예약 저장")
        scheduled != null -> tr("바로 보내기")
        state.sendAt != null -> tr("예약 전송")
        api.demo -> tr("데모 보내기")
        else -> tr("보내기")
    }
    val sendIcon = if (state.sendAt != null) Icons.AutoMirrored.Outlined.ScheduleSend else Icons.AutoMirrored.Outlined.Send
    val rootModifier = Modifier.fillMaxSize()
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || event.nativeKeyEvent.repeatCount > 0) {
                return@onPreviewKeyEvent false
            }
            when (composerShortcut(
                ctrl = event.isCtrlPressed, meta = event.isMetaPressed,
                shift = event.isShiftPressed, alt = event.isAltPressed,
                enter = event.key == Key.Enter, f10 = event.key == Key.F10,
                dialogOpen = dialogOpen
            )) {
                ComposerShortcut.FORMAT_TOOLBAR -> {
                    if (!plaintext) {
                        formatFocus++
                    }
                    !plaintext
                }
                ComposerShortcut.SEND -> if (canSubmit) { requestSubmit(false); true } else false
                ComposerShortcut.SCHEDULE -> if (canSubmit) {
                    if (form.to.isBlank()) requestSubmit(false) else openSchedule()
                    true
                } else false
                null -> false
            }
        }
        .dragAndDropTarget(
            { event ->
                val clip = event.toAndroidDragEvent().clipData ?: return@dragAndDropTarget false
                (0 until clip.itemCount).any { clip.getItemAt(it).uri?.scheme == "content" }
            },
            dropTarget
        )
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val composeWidthDp = maxWidth.value
    val usesReplyTabs = replyMode && m3ComposeUsesReplyTabs(composeWidthDp, windowed)
    val colors = MaterialTheme.colorScheme
    val quickActions = m3ComposeHeaderShowsQuickActions(composeWidthDp)
    val showOverflow = m3ComposeHeaderShowsOverflow(composeWidthDp)
    val showClock = m3ComposeHeaderShowsClock(composeWidthDp)
    val showSendText = m3ComposeHeaderShowsSendText(composeWidthDp)
    val headerPadding = if (windowed) 8.dp else m3ComposeHeaderPaddingDp(composeWidthDp).dp
    val hasDraft = scheduled == null && (source.mode == "draft" || state.savedCopy != null)
    val titleDropdown = replyMode && form.reply != null && !usesReplyTabs
    val hasRecipients = m3ComposeHasRecipients(form.to)
    val canSendNow = canSubmit && hasRecipients
    val fieldLabelStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val inputStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp)
    val visibleSendLabel = when {
        scheduled != null && state.sendAt != null -> tr("예약 저장")
        scheduled != null -> tr("바로 보내기")
        state.sendAt != null -> tr("예약 전송")
        else -> tr("보내기")
    }
    val signatureToggle: (@Composable () -> Unit)? = if (form.sender?.hasSignature == true || form.editedSignature != null) {
        {
            M3ComposeToolButton(
                tr("서명"), enabled = enabled, selected = form.signature,
                onClick = { state.edit(form.copy(signature = !form.signature)) }
            ) { Icon(Icons.Outlined.Draw, null, Modifier.size(24.dp)) }
        }
    } else null
    val compactMoreActions: (@Composable () -> Unit) = {
        M3ComposeToolButton(tr("템플릿 삽입"), enabled = enabled && !state.autosaving,
            onClick = { templateSelection = cursor.selection }) {
            Icon(Icons.Outlined.Description, null, Modifier.size(24.dp))
        }
        if (offerWriting) {
            M3ComposeToolButton(tr("AI 작성 도우미"), enabled = enabled, onClick = { writing = true }) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(24.dp))
            }
        }
        if (form.sender?.hasSignature == true || form.editedSignature != null) {
            M3ComposeToolButton(tr("이 메일의 서명 수정"), enabled = enabled, onClick = { signatureEditor = true }) {
                Icon(Icons.Outlined.Edit, null, Modifier.size(24.dp))
            }
        }
        if (mail != null && scheduled == null && !windowed) {
            M3ComposeToolButton(
                tr("최소화"),
                enabled = (enabled && !state.autosaving) || state.autosaving || state.isDeliveryPending,
                onClick = { minimizeComposer() }
            ) { Icon(Icons.Outlined.Remove, null, Modifier.size(24.dp)) }
        }
        Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
            TextButton({ requestSubmit(true, closeAfter = false) }, enabled = canSave,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Text(tr("임시 저장"), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    Scaffold(
        modifier = rootModifier,
        containerColor = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
        topBar = {
            Column(
                Modifier.fillMaxWidth().background(colors.surfaceContainerHigh)
                    .then(if (windowed) Modifier else Modifier.statusBarsPadding())
            ) {
                Row(
                    Modifier.fillMaxWidth().height(M3_COMPOSE_HEADER_HEIGHT_DP.dp)
                        .then(LocalComposeTitleDrag.current).padding(horizontal = headerPadding),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(::close, enabled = enabled && !state.autosaving) {
                        Icon(Icons.Outlined.Close, tr("닫기"), tint = colors.onSurfaceVariant)
                    }
                    if (titleDropdown) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            TextButton({ replyMenu = true }, enabled = enabled,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                                    color = colors.onSurface)
                                Icon(Icons.Outlined.ArrowDropDown, tr("답장 방식 선택"), tint = colors.onSurfaceVariant)
                            }
                            DropdownMenu(replyMenu, { replyMenu = false }) {
                                for (all in listOf(false, true)) {
                                    DropdownMenuItem(
                                        text = { Text(if (all) tr("전체 답장") else tr("답장")) },
                                        leadingIcon = { Icon(if (all) Icons.AutoMirrored.Outlined.ReplyAll
                                            else Icons.AutoMirrored.Outlined.Reply, null) },
                                        trailingIcon = { if (replyAll == all) Icon(Icons.Outlined.Check, null) },
                                        onClick = {
                                            replyMenu = false
                                            val next = form.toggleReplyType(all)
                                            state.edit(next)
                                            copies = copies.reveal(next.cc.isNotBlank(), next.bcc.isNotBlank())
                                        })
                                }
                            }
                        }
                    } else {
                        Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                            Text(
                                title, Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                                color = colors.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (canWindow && onToggleWindow != null) {
                            if (mail != null && scheduled == null) {
                                IconButton(::minimizeComposer, enabled = enabled || state.isDeliveryPending) {
                                    Icon(Icons.Outlined.Remove, tr("최소화"), tint = colors.onSurfaceVariant)
                                }
                            }
                            IconButton(onToggleWindow) {
                                Icon(
                                    if (reserveWindowResize) Icons.Outlined.Fullscreen else Icons.Outlined.FullscreenExit,
                                    if (reserveWindowResize) tr("최대화") else tr("이전 크기로 복원"),
                                    tint = colors.onSurfaceVariant
                                )
                            }
                        }
                        if (quickActions) {
                            if (scheduled == null) {
                                IconButton(
                                    onClick = { requestDiscard() },
                                    enabled = enabled && !state.discarding
                                ) { Icon(Icons.Outlined.Delete, tr("삭제"), tint = colors.onSurfaceVariant) }
                            }
                            Box {
                                IconButton({ prioritySheet = true }, enabled = enabled) {
                                    val priorityIcon = when (form.priority) {
                                        "high" -> Icons.Outlined.PriorityHigh
                                        "low" -> Icons.Outlined.ArrowDownward
                                        else -> Icons.Outlined.Flag
                                    }
                                    Icon(priorityIcon, tr("중요도"), tint = colors.onSurfaceVariant)
                                }
                                if (prioritySheet && windowed) {
                                    ComposePriorityMenu(form.priority, enabled, { prioritySheet = false }) { key ->
                                        prioritySheet = false
                                        state.edit(form.copy(priority = key))
                                    }
                                }
                            }
                        } else {
                            if (mail != null && scheduled == null) {
                                val canMinimize = (enabled && !state.autosaving) || state.autosaving || state.isDeliveryPending
                                IconButton({ minimizeComposer() }, enabled = canMinimize) {
                                    Icon(Icons.Outlined.Remove, tr("최소화"), tint = colors.onSurfaceVariant)
                                }
                            }
                            if (showOverflow) {
                                IconButton({ overflow = true }, enabled = enabled && !state.busy) {
                                    Icon(Icons.Outlined.MoreVert, tr("더보기"), tint = colors.onSurfaceVariant)
                                }
                            }
                        }
                        // Keep a single picker across window changes so custom dates survive a fold.
                        if (showClock || scheduling) {
                            Box {
                                if (showClock) {
                                    IconButton({ openSchedule() }, enabled = canSendNow) {
                                        Icon(
                                            Icons.Outlined.Schedule, tr("전송 예약"),
                                            tint = if (canSendNow) colors.primary else colors.onSurface.copy(alpha = 0.38f)
                                        )
                                    }
                                }
                                if (scheduling) {
                                    val actions = if (scheduled != null && !timesOnly) ScheduleEditActions(
                                        sendNow = {
                                            scheduling = false
                                            if (canSendNow) requestSubmit(save = false, immediate = true)
                                        },
                                        saveDraft = {
                                            scheduling = false
                                            if (canSave) requestSubmit(save = true)
                                        }
                                    ) else null
                                    ComposeSchedulePicker({ scheduling = false }, anchored = windowed, editActions = actions) {
                                        state.schedule(it)
                                        scheduling = false
                                    }
                                }
                            }
                        }
                        if (showSendText) {
                            Box(
                                Modifier
                                    .widthIn(min = 64.dp).height(48.dp)
                                    .semantics { contentDescription = sendLabel }
                                    .clickable(enabled = canSendNow, role = Role.Button) { if (canSendNow) requestSubmit(false) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (state.busy) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.primary)
                                } else {
                                    Text(
                                        visibleSendLabel,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                                        color = if (canSendNow) colors.primary else colors.onSurface.copy(alpha = 0.38f),
                                        maxLines = 1
                                    )
                                }
                            }
                        } else {
                            IconButton({ requestSubmit(false) }, enabled = canSendNow) {
                                Icon(
                                    if (state.sendAt != null) Icons.AutoMirrored.Outlined.ScheduleSend
                                    else Icons.AutoMirrored.Outlined.Send,
                                    sendLabel,
                                    tint = if (canSendNow) colors.primary else colors.onSurface.copy(alpha = 0.38f)
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (usesReplyTabs) {
                M3ComposeReplyTabs(replyAll, enabled) { all ->
                    val next = form.toggleReplyType(all)
                    if (next != form) {
                        state.edit(next)
                        copies = copies.reveal(next.cc.isNotBlank(), next.bcc.isNotBlank())
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Box {
                    Row(Modifier.fillMaxWidth().height(48.dp)
                        .clickable(enabled = enabled && options.isNotEmpty()) { fromMenu = true }
                        .padding(start = 16.dp, end = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("보낸 사람"), Modifier.width(64.dp), style = fieldLabelStyle,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            form.sender?.label ?: if (options.isEmpty()) tr("메일 계정을 추가하세요") else tr("계정 선택"),
                            Modifier.weight(1f).padding(start = 4.dp),
                            style = inputStyle.copy(letterSpacing = 0.sp), color = colors.onSurface,
                            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 16.sp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Icon(Icons.Outlined.ArrowDropDown, tr("발신 계정 선택"), tint = colors.onSurfaceVariant)
                    }
                    HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
                    M3ComposeSenderMenu(fromMenu, options, form.sender, { fromMenu = false }) { sender ->
                        fromMenu = false
                        val next = form.from(sender)
                        state.edit(next)
                        copies = copies.reveal(next.cc.isNotBlank(), next.bcc.isNotBlank())
                    }
                }
                val toNext = when {
                    copies.showCc -> ccFocus
                    copies.showBcc -> bccFocus
                    else -> subjectFocus
                }
                val copiesAction: (@Composable () -> Unit)? = if (copies.menuItems.isNotEmpty()) {
                    {
                        Box {
                            IconButton({ ccBccMenu = true }, enabled = enabled) {
                                Icon(Icons.Outlined.ExpandMore, tr("참조 및 숨은참조"), tint = colors.onSurfaceVariant)
                            }
                            M3ComposeCcBccMenu(ccBccMenu, copies, { ccBccMenu = false }) { field ->
                                ccBccMenu = false
                                copies = copies.open(field)
                                focusCopy = field
                            }
                        }
                    }
                } else null
                Recipient(api, tr("받는 사람"), form.to, enabled,
                    { raw, incoming -> updateRecipientField(RecipientKind.TO, raw, incoming) },
                    focus = toFocus, next = toNext, trailing = copiesAction,
                    placeholder = tr("수신자@example.com"))
                AnimatedVisibility(copies.showCc) {
                    Recipient(api, tr("참조"), form.cc, enabled,
                        { raw, incoming -> updateRecipientField(RecipientKind.CC, raw, incoming) },
                        ccFocus, if (copies.showBcc) bccFocus else subjectFocus,
                        placeholder = tr("cc@example.com"))
                }
                AnimatedVisibility(copies.showBcc) {
                    Recipient(api, tr("숨은참조"), form.bcc, enabled,
                        { raw, incoming -> updateRecipientField(RecipientKind.BCC, raw, incoming) },
                        bccFocus, subjectFocus, placeholder = tr("bcc@example.com"))
                }
                if ((!copies.showCc && form.cc.isNotBlank()) || (!copies.showBcc && form.bcc.isNotBlank())) {
                    TextButton({ copies = copies.reveal(true, true) }, Modifier.padding(horizontal = 8.dp)) {
                        Text(listOfNotNull(
                            form.cc.takeIf { !copies.showCc && it.isNotBlank() }?.let { tr("참조 {1}명", recipientParts(it).count(String::isNotBlank)) },
                            form.bcc.takeIf { !copies.showBcc && it.isNotBlank() }?.let { tr("숨은참조 {1}명", recipientParts(it).count(String::isNotBlank)) }
                        ).joinToString(" · "))
                    }
                }
                M3ComposeFieldRow(tr("제목"), focused = subjectFocused) {
                    Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        BasicTextField(
                            value = form.subject,
                            onValueChange = { state.edit(form.copy(subject = it)) },
                            enabled = enabled,
                            readOnly = !enabled,
                            singleLine = true,
                            textStyle = inputStyle.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { bodyFocus.requestFocus() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(subjectFocus)
                                .onFocusChanged { subjectFocused = it.isFocused },
                            decorationBox = { inner ->
                                Box(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (form.subject.isEmpty()) {
                                        Text(tr("제목 입력"), style = inputStyle, color = colors.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                }
                if (!plaintext) {
                    FormattingBar(
                        document = form.document,
                        cursor = cursor,
                        enabled = enabled,
                        onChange = { state.edit(form.copy(document = it)) },
                        focusToolbar = formatFocus,
                        plainText = false,
                        applyRememberedStyle = source.mode == "new" && form.reply == null,
                        templatePicker = { insert, dismiss -> TemplateSourcePicker(api, form.to, insert, dismiss) },
                        compactHeader = true,
                        onAttach = { picker.launch(arrayOf("*/*")) },
                        signatureControl = signatureToggle,
                        sourceState = sourceState,
                        composeMoreActions = compactMoreActions
                    )
                } else {
                    Row(
                        Modifier.fillMaxWidth().height(48.dp).horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        M3ComposeToolButton(tr("파일 첨부"),
                            enabled = enabled && (holdReady || scheduled == null) && !holdLost,
                            onClick = { picker.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Outlined.AttachFile, null, Modifier.size(24.dp))
                        }
                        signatureToggle?.invoke()
                        compactMoreActions()
                    }
                    HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
                }
                CompositionLocalProvider(
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp, lineHeight = 22.sp, color = colors.onSurface
                    )
                ) {
                    RichField(form.document, cursor, enabled, entry = bodyFocus) { state.edit(form.copy(document = it)) }
                }
                val signature = form.editedSignature ?: form.sender?.signatureHtml.orEmpty()
                if (form.signature && signature.isNotBlank()) {
                    val display by produceState<MailDocument?>(null, signature) {
                        value = withContext(Dispatchers.Default) { runCatching { MailDocument.fromHtml(signature) }.getOrNull() }
                    }
                    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { signatureEditor = true }
                        .padding(start = 16.dp, end = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(tr("서명"), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                            display?.let {
                                Text(it.visual(colors.primary), maxLines = 5, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            }
                        }
                        Icon(Icons.Outlined.Edit, tr("서명 편집"), tint = colors.onSurfaceVariant)
                    }
                }
                form.quote?.let { quote ->
                    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ quoteExpanded = !quoteExpanded }) {
                            Icon(if (quoteExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.MoreHoriz, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (quoteExpanded) tr("원본 접기") else tr("원본 보기"))
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton({ quoteEditor = true }, enabled = enabled) { Icon(Icons.Outlined.Edit, tr("인용문 편집")) }
                        IconButton({ state.edit(form.copy(quote = null)) }, enabled = enabled) { Icon(Icons.Outlined.Close, tr("인용문 삭제")) }
                    }
                    AnimatedVisibility(quoteExpanded) {
                        Text(quote.text.trim(), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (form.files.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        form.files.forEachIndexed { i, file ->
                            Row(
                                Modifier.height(32.dp).widthIn(max = 240.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceContainerHigh)
                                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp))
                                    .padding(start = 8.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.AttachFile, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                                Spacer(Modifier.width(4.dp))
                                Text(file.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                file.size?.let {
                                    Text(formatBytes(it), Modifier.padding(start = 4.dp),
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                Box(
                                    Modifier.size(28.dp).clickable(enabled = enabled) {
                                        state.edit(form.copy(files = form.files.filterIndexed { j, _ -> j != i }))
                                    }.semantics { contentDescription = tr("첨부 해제 {1}", file.name) },
                                    contentAlignment = Alignment.Center
                                ) { Icon(Icons.Outlined.Close, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant) }
                            }
                        }
                    }
                }
                state.sendAt?.let { sendAt ->
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(messageDate(sendAt.toString(), true), Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        IconButton({ openSchedule(times = true) }, enabled = enabled) { Icon(Icons.Outlined.Edit, tr("예약 시간 변경")) }
                        IconButton({ state.schedule(null) }, enabled = enabled) { Icon(Icons.Outlined.Close, tr("예약 시간 지우기")) }
                    }
                }
                if (state.error.isNotBlank()) Text(
                    state.error, Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    color = colors.error, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4, overflow = TextOverflow.Ellipsis
                )
                if (state.autosaveError.isNotBlank()) Text(
                    state.autosaveError, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    color = colors.error, style = MaterialTheme.typography.bodySmall, maxLines = 3
                )
                if (state.savedCopy != null || state.autosaving || savedNotice.isNotBlank() ||
                    (state.dirty && form.files.isNotEmpty())) Text(
                    if (state.autosaving) tr("임시 저장 중…")
                    else if (savedNotice.isNotBlank()) savedNotice
                    else if (state.dirty) tr("저장하지 않은 변경 사항") else tr("임시 저장됨"),
                    Modifier.padding(16.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                state.unsavedFilesWarning(source)?.let { warning ->
                    Text(warning, Modifier.padding(16.dp, 4.dp), color = colors.error,
                        style = MaterialTheme.typography.labelSmall)
                }
                if (plaintext && form.document.rich)
                    Text(tr("일반 텍스트로 보내기 설정에 따라 서식은 전송되지 않습니다."),
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(if (reserveWindowResize) 48.dp else 16.dp))
            }
            if (state.undoRemaining > 0 || state.isDeliveryPending) {
                Surface(color = colors.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = if (reserveWindowResize) 56.dp else 16.dp)
                        .heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state.undoRemaining > 0) {
                            Text(tr("{1}초 후 전송", state.undoRemaining), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            FilledTonalButton(state::undo) { Text(tr("보내기 취소")) }
                        } else {
                            Text(state.deliveryStatusText() ?: tr("전송 상태를 확인하는 중입니다…"),
                                Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
        if (dropActive) {
            Box(
                Modifier.matchParentSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                    .border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.extraLarge),
                contentAlignment = Alignment.Center
            ) {
                Text(tr("여기에 놓아 첨부"), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        }
    }
    }
    if (overflow) M3ComposeActionSheet(tr("더보기"), { overflow = false }) {
        M3ComposeSheetAction(Icons.Outlined.Flag, tr("중요도"), enabled = enabled) {
            overflow = false
            prioritySheet = true
        }
        M3ComposeSheetAction(Icons.Outlined.Schedule, tr("전송 예약"), enabled = canSubmit && m3ComposeHasRecipients(form.to)) {
            overflow = false
            openSchedule()
        }
        M3ComposeSheetAction(Icons.Outlined.Description, tr("템플릿 삽입"), enabled = enabled && !state.autosaving) {
            overflow = false
            templateSelection = cursor.selection
        }
        if (offerWriting) M3ComposeSheetAction(Icons.Outlined.AutoAwesome, tr("AI 작성 도우미"), enabled = enabled) {
            overflow = false
            writing = true
        }
        if (scheduled == null) {
            M3ComposeSheetAction(Icons.Outlined.Delete, tr("임시 메일 삭제"),
                enabled = enabled && !state.discarding, danger = true) {
                overflow = false
                requestDiscard()
            }
        }
        M3ComposeSheetAction(Icons.Outlined.Save, tr("임시 저장"), enabled = canSave) {
            overflow = false
            requestSubmit(true, closeAfter = false)
        }
        if (mail != null && scheduled == null) {
            val canMinimize = (enabled && !state.autosaving) || state.autosaving || state.isDeliveryPending
            M3ComposeSheetAction(Icons.Outlined.Remove, tr("최소화"), enabled = canMinimize) {
                overflow = false
                minimizeComposer()
            }
        }
        M3ComposeSheetAction(Icons.Outlined.Close, tr("취소")) { overflow = false }
    }
    if (prioritySheet && !windowed) M3ComposePrioritySheet(form.priority, enabled, { prioritySheet = false }) { key ->
        prioritySheet = false
        state.edit(form.copy(priority = key))
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text(if (scheduled == null) tr("작성 중인 메일을 저장할까요?") else tr("예약 변경 사항을 저장할까요?")) },
        text = {
            val savedPointer = state.savedCopy != null || source.mode == "draft"
            if (savedPointer) Text(tr("변경을 버리면 저장한 임시 메일도 삭제됩니다."))
        },
        confirmButton = { TextButton({
            requestSubmit(scheduled == null, closeAfter = true, skipScheduledReview = scheduled != null)
        }, enabled = canSave) {
            Text(if (scheduled == null) tr("임시 저장") else tr("예약 저장"))
        } },
        dismissButton = {
            Row {
                TextButton({ discardAndClose() }) { Text(tr("변경 버리기"), color = MaterialTheme.colorScheme.error) }
                TextButton({ discard = false }) { Text(tr("계속 작성")) }
            }
        }
    )
    if (deleteDraftConfirm) {
        val savedPointer = hasSavedDraftPointer()
        AlertDialog(
            onDismissRequest = { deleteDraftConfirm = false },
            title = { Text(if (savedPointer) tr("임시 메일을 삭제할까요?") else tr("작성 중인 메일을 삭제할까요?")) },
            text = {
                Text(if (savedPointer) tr("저장한 임시 메일과 작성 중인 내용이 삭제됩니다.")
                    else tr("작성 중인 내용을 버리고 닫습니다."))
            },
            confirmButton = { TextButton({
                deleteDraftConfirm = false
                discardAndClose()
            }) { Text(if (savedPointer) tr("삭제") else tr("변경 버리기"), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleteDraftConfirm = false }) { Text(tr("계속 작성")) } }
        )
    }
    if (draftAttachConfirm) {
        val preserveAttachments = draftOverwriteBlocked(source, form) ||
            (scheduled == null && state.saved.files.isNotEmpty() && form.files.isNotEmpty())
        AlertDialog(
            onDismissRequest = { draftAttachConfirm = false },
            title = { Text(tr("첨부파일이 있는 메일을 임시 저장할까요?")) },
            text = {
                Text(if (preserveAttachments) tr("이 임시 메일에 저장된 첨부파일을 보존하려면 첨부를 포함해 저장해야 합니다.")
                    else tr("첨부파일은 임시보관함에 저장하지 않거나, 용량 제한 안에서 함께 저장할 수 있습니다."))
            },
            confirmButton = {
                Row {
                    if (!preserveAttachments) TextButton({
                        draftAttachConfirm = false
                        submit(save = true, closeAfter = draftSaveCloseAfter, includeAttachments = false)
                    }, enabled = canSave) { Text(tr("본문만 저장")) }
                    TextButton({
                        draftAttachConfirm = false
                        submit(save = true, closeAfter = draftSaveCloseAfter, includeAttachments = true)
                    }, enabled = canSave) { Text(tr("첨부 포함 저장")) }
                }
            },
            dismissButton = { TextButton({ draftAttachConfirm = false }) { Text(tr("취소")) } }
        )
    }
    if (dueClose) AlertDialog(
        onDismissRequest = { dueClose = false },
        title = { Text(tr("예약 시각이 지났습니다")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (dueCloseDiscarded) tr("변경 사항을 버렸습니다. 예약 메일을 지금 보낼까요?")
                    else tr("이 예약 메일을 지금 보내거나 새 시각으로 바꿀 수 있습니다."))
                if (scheduled != null && needsSendConfirmation(scheduled)) Text(scheduleWarning(scheduled))
            }
        },
        confirmButton = {
            TextButton({ sendNowOnClose() }) { Text(tr("지금 보내기")) }
        },
        dismissButton = {
            Row {
                if (!dueCloseDiscarded) TextButton({ dueClose = false; openSchedule(times = true) }) { Text(tr("새 시각 선택")) }
                TextButton({ dueClose = false; leave(keepPaused = true) }) { Text(tr("중지 유지")) }
            }
        }
    )
    scheduledNotice?.let { notice ->
        val remaining = notice.secondsLeft(clockNow)
        AlertDialog(
            onDismissRequest = {},
            title = { Text(notice.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(notice.body)
                    if (scheduledNoticeError.isNotBlank()) Text(scheduledNoticeError, color = MaterialTheme.colorScheme.error)
                    if (scheduledNoticeBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({
                    if (!scheduledNoticeBusy) {
                        val message = state.completed.ifBlank { tr("전송을 예약했습니다.") }
                        val id = notice.id
                        scheduledNotice = null
                        scheduledNoticeError = ""
                        onComplete(message)
                        if (mail != null) openScheduledMessage(mail, id)
                    }
                }, enabled = !scheduledNoticeBusy) { Text(tr("보기")) }
            },
            dismissButton = {
                Row {
                    if (remaining > 0) TextButton({
                        if (!scheduledNoticeBusy) {
                            scheduledNoticeBusy = true
                            scheduledNoticeError = ""
                            workScope.launch {
                                try {
                                    val result = undoScheduledCreation(api, notice.id, notice.restore)
                                    if (result.restored && result.seed != null) {
                                        restoring = true
                                        state.completed = ""
                                        state.deliveryWarning = ""
                                        state.error = ""
                                        savedNotice = ""
                                        discard = false
                                        confirm = null
                                        seed.recovered = result.seed
                                        scheduledNotice = null
                                        scheduledNoticeError = ""
                                        scheduledNoticeBusy = false
                                    } else if (result.cancelled) {
                                        // The row stays cancelled. Keep the composer and show why it
                                        // could not reopen; never restore, hold, or offer a resend.
                                        scheduledNoticeBusy = false
                                        scheduledNoticeError = result.message
                                            ?: tr("예약은 취소했지만 다시 열지 못했습니다. 예약됨에서 확인하세요.")
                                        state.completed = scheduledNoticeError
                                    } else {
                                        scheduledNoticeBusy = false
                                        scheduledNoticeError = result.message ?: tr("예약을 취소하지 못했습니다")
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    scheduledNoticeBusy = false
                                    scheduledNoticeError = scheduleErrorText(e)
                                }
                            }
                        }
                    }, enabled = !scheduledNoticeBusy) { Text(tr("실행 취소 ({1})", remaining)) }
                    TextButton({
                        if (!scheduledNoticeBusy) {
                            val message = state.completed.ifBlank { tr("전송을 예약했습니다.") }
                            scheduledNotice = null
                            onComplete(message)
                        }
                    }, enabled = !scheduledNoticeBusy) { Text(tr("닫기")) }
                }
            }
        )
    }
    if (scheduledDraftConfirm) AlertDialog(
        onDismissRequest = { scheduledDraftConfirm = false },
        title = { Text(tr("임시 메일을 저장할까요?")) },
        text = {
            Text(listOfNotNull(
                tr("이 메일은 예약을 취소하고 임시보관함으로 이동합니다."),
                scheduledDraftSaveWarning(form)
            ).joinToString("\n\n"))
        },
        confirmButton = { TextButton({
            scheduledDraftConfirm = false
            submit(save = true, closeAfter = scheduledDraftCloseAfter, includeAttachments = false)
        }) { Text(tr("임시 저장")) } },
        dismissButton = { TextButton({ scheduledDraftConfirm = false }) { Text(tr("계속 작성")) } }
    )
    confirm?.let { save ->
        // Choosing "send now" opens review only. Cancel keeps the previous scheduled instant.
        val reviewedTime = state.sendAt.takeUnless { confirmImmediate }
        val reviewRecipients = !save && (source.externallyShared || source.mailtoLink || state.mailtoBccConfirm)
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (save) tr("임시 메일을 저장할까요?") else if (reviewedTime != null) tr("메일 전송을 예약할까요?") else tr("메일을 보낼까요?")) },
            text = { Text(listOfNotNull(
                if (!save && source.externallyShared) tr("다른 앱에서 공유한 메일입니다. 수신자와 첨부파일을 확인하세요.") else null,
                if (!save && (source.mailtoLink || state.mailtoBccConfirm)) tr("메일 링크로 채운 주소와 숨은참조를 확인하세요.") else null,
                if (reviewRecipients) tr("받는 사람  {1}", form.to) else null,
                if (reviewRecipients && form.cc.isNotBlank()) tr("참조  {1}", form.cc) else null,
                if (reviewRecipients && form.bcc.isNotBlank()) tr("숨은참조  {1}", form.bcc) else null,
                if (reviewRecipients && form.files.isNotEmpty()) tr("첨부파일  ") + form.files.joinToString { it.name } else null,
                if (scheduled != null && save) tr("이 메일은 예약을 취소하고 임시보관함으로 이동합니다.") else null,
                if (scheduled != null && !save && reviewedTime == null) tr("저장된 예약을 변경하고 지금 보냅니다.") else null,
                if (!save && reviewedTime != null) messageDate(reviewedTime.toString(), true) else null,
                if (scheduled != null && needsSendConfirmation(scheduled)) scheduleWarning(scheduled) else null,
                if (simplified) tr("지원하지 않는 서식이나 이미지는 단순화되거나 제외됩니다.") else null,
                if (state.uncertainSave) tr("이전 저장 결과가 불확실합니다. 임시 메일 사본이 남을 수 있습니다.") else null,
                if (!save && form.subject.isBlank()) tr("제목이 없습니다.") else null,
                if (!save && emptyReply) tr("답장 내용이 비어 있습니다.") else null,
                if (!save && attachmentReminderNeeded(form)) tr("본문에 첨부를 언급했지만 첨부된 파일이 없습니다.") else null
            ).joinToString("\n"), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({
                if (confirmImmediate && scheduled != null && !save) state.schedule(null)
                submit(save, confirmCloseAfter, includeAttachments = !(save && scheduled != null))
            }, enabled = if (save) canSave else canSubmit) {
                Text(if (save) tr("임시 저장") else if (reviewedTime != null) tr("예약 전송") else tr("보내기"))
            } },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("취소")) } }
        )
    }
    if (state.deliveryWarning.isNotEmpty()) AlertDialog(
        onDismissRequest = {},
        title = { Text(tr("전송 결과 확인")) },
        text = { Text(state.deliveryWarning, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ state.deliveryWarning = "" }) { Text(tr("확인")) } }
    )
}

@Composable
internal fun editorColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
)

private enum class RecipientKind { TO, CC, BCC }

@Composable
private fun Recipient(api: MailApi, label: String, value: String, enabled: Boolean,
                      change: (String, RecipientCopies) -> Unit, focus: FocusRequester? = null, next: FocusRequester,
                      trailing: (@Composable () -> Unit)? = null, placeholder: String = "") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inputFocus = focus ?: remember { FocusRequester() }
    var chips by remember { mutableStateOf(parseRecipientList(value).parts) }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var emitted by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf(emptyList<JSONObject>()) }
    var selectedSuggestion by remember { mutableIntStateOf(-1) }
    var menuFor by remember { mutableStateOf<Int?>(null) }
    val pending = field.text
    val query = pending.trim()

    LaunchedEffect(value) {
        if (value != emitted) {
            chips = parseRecipientList(value).parts
            field = TextFieldValue("")
            emitted = value
            suggestions = emptyList()
            selectedSuggestion = -1
        }
    }
    fun emit(nextChips: List<String>, nextPending: String, copies: RecipientCopies = RecipientCopies()) {
        val combined = (nextChips + listOfNotNull(nextPending.takeIf { it.isNotBlank() })).joinToString(", ")
        chips = nextChips
        if (field.text != nextPending) {
            field = TextFieldValue(nextPending, selection = TextRange(nextPending.length))
        }
        emitted = combined
        change(combined, copies)
    }
    fun clearSuggestions() {
        suggestions = emptyList()
        selectedSuggestion = -1
    }
    fun commitPending() {
        val raw = pending
        if (raw.isBlank()) {
            emit(chips, "")
            clearSuggestions()
            return
        }
        if (unfinishedMailtoToken(raw.trim()) != null) {
            clearSuggestions()
            return
        }
        val parsed = parseRecipientList(raw)
        emit(chips + parsed.parts, "", RecipientCopies(parsed.cc, parsed.bcc))
        clearSuggestions()
    }
    fun committable(typed: String): Boolean {
        if (typed.isBlank() || unfinishedMailtoToken(typed) != null) return false
        val parsed = parseRecipientList(typed)
        return parsed.parts.size > 1 ||
            (parsed.parts.size == 1 && recipientEmail(parsed.parts[0]) != null) ||
            parsed.cc.isNotEmpty() || parsed.bcc.isNotEmpty()
    }
    fun chooseSuggestion(contact: JSONObject) {
        val formatted = contactRecipient(contact)
        if (formatted.isBlank()) return
        emit(chips + formatted, "")
        clearSuggestions()
    }
    fun removeChip(index: Int) {
        if (index !in chips.indices) return
        if (menuFor == index) menuFor = null
        emit(chips.filterIndexed { i, _ -> i != index }, pending)
    }
    fun startEdit(index: Int) {
        val chip = chips.getOrNull(index) ?: return
        val rest = chips.filterIndexed { i, _ -> i != index }
        val parsed = parseRecipientList(pending)
        val unfinished = unfinishedMailtoToken(pending)
        val merged = rest + parsed.parts + listOfNotNull(unfinished)
        menuFor = null
        clearSuggestions()
        emit(merged, chip, RecipientCopies(parsed.cc, parsed.bcc))
        scope.launch {
            yield()
            runCatching { inputFocus.requestFocus() }
        }
    }
    fun copyAddress(text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("MailFlow", text))
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, tr("복사했습니다."), Toast.LENGTH_SHORT).show()
        }
    }
    fun commitAndNext() {
        if (suggestions.isNotEmpty()) {
            val chosen = suggestions.getOrNull(selectedSuggestion)
            if (chosen != null) {
                chooseSuggestion(chosen)
                return
            }
            val typed = pending.trim()
            if (committable(typed) || unfinishedMailtoToken(typed) != null) {
                commitPending()
            } else {
                suggestions.firstOrNull()?.let { chooseSuggestion(it); return }
            }
        } else commitPending()
        next.requestFocus()
    }
    fun handleValueChange(newField: TextFieldValue) {
        if (!enabled) return
        val oldText = field.text
        val newText = newField.text
        if (newText == oldText) {
            field = newField
            return
        }
        var prefix = 0
        val maxPrefix = minOf(oldText.length, newText.length)
        while (prefix < maxPrefix && oldText[prefix] == newText[prefix]) prefix++
        var suffix = 0
        while (suffix < oldText.length - prefix && suffix < newText.length - prefix &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
        val inserted = newText.substring(prefix, newText.length - suffix)
        val pasted = if (inserted.length > 1) {
            applyRecipientPaste(oldText, prefix, oldText.length - suffix, inserted)
        } else null
        if (pasted != null) {
            when (pasted) {
                is RecipientPasteResult.Chips -> {
                    clearSuggestions()
                    emit(chips + pasted.recipients, "", RecipientCopies(pasted.cc, pasted.bcc))
                }
                is RecipientPasteResult.Value -> {
                    clearSuggestions()
                    if (pasted.value.isEmpty() && pasted.cc.isEmpty() && pasted.bcc.isEmpty() &&
                        isUnfinishedMailto(inserted.trim())) {
                        field = newField
                        emit(chips, newText, RecipientCopies())
                    } else {
                        emit(chips, pasted.value, RecipientCopies(pasted.cc, pasted.bcc))
                        field = TextFieldValue(pasted.value,
                            selection = TextRange(pasted.caret.coerceIn(0, pasted.value.length)))
                    }
                }
            }
            return
        }
        val draft = splitRecipientDraft(newText)
        if (draft.parts.isNotEmpty()) {
            val committed = ArrayList<String>()
            val cc = ArrayList<String>()
            val bcc = ArrayList<String>()
            val kept = ArrayList<String>()
            for (part in draft.parts) {
                if (unfinishedMailtoToken(part) != null) {
                    kept.add(part)
                    continue
                }
                val parsed = parseRecipientList(part)
                committed.addAll(parsed.parts)
                cc.addAll(parsed.cc)
                bcc.addAll(parsed.bcc)
            }
            val nextPending = (kept + listOfNotNull(draft.pending.takeIf { it.isNotBlank() })).joinToString(", ")
            clearSuggestions()
            field = TextFieldValue(nextPending, selection = TextRange(nextPending.length))
            emit(chips + committed, nextPending, RecipientCopies(cc, bcc))
        } else {
            field = newField
            emit(chips, newText, RecipientCopies())
        }
    }
    LaunchedEffect(query, focused, enabled) {
        suggestions = emptyList()
        selectedSuggestion = -1
        if (focused && enabled && query.length in 2..160 && !query.contains("mailto:", ignoreCase = true)) {
            delay(300)
            try {
                val response = api.request("GET", "/search/contacts?q=${encode(query)}") as JSONObject
                suggestions = response.optJSONArray("contacts")?.objects().orEmpty()
                    .filter { it.str("email").matches(directoryAddress) && !it.str("email").equals(query, true) }.take(3)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Contact suggestions are optional. The typed recipient stays editable.
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val inputStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp)
    M3ComposeFieldRow(label, focused = focused, trailing = trailing) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (chips.isNotEmpty()) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                chips.forEachIndexed { index, address ->
                    Box {
                        val email = chipEmail(address)
                        val displayName = if ('<' in address) address.substringBefore('<').trim().trim('"') else ""
                        InputChip(
                            selected = false,
                            onClick = { menuFor = if (menuFor == index) null else index },
                            enabled = enabled,
                            label = {
                                Column(
                                    Modifier.widthIn(max = 180.dp)
                                        .pointerInput(address) {
                                            detectTapGestures(
                                                onDoubleTap = { startEdit(index) },
                                                onLongPress = { menuFor = index }
                                            )
                                        }
                                ) {
                                    if (displayName.isNotEmpty()) {
                                        Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                    Text(email, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { removeChip(index) },
                                    enabled = enabled,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Outlined.Close, tr("주소 제거"), Modifier.size(18.dp))
                                }
                            }
                        )
                        DropdownMenu(expanded = menuFor == index, onDismissRequest = { if (menuFor == index) menuFor = null }) {
                            DropdownMenuItem(text = { Text(tr("편집")) }, onClick = { startEdit(index) })
                            DropdownMenuItem(text = { Text(tr("주소 복사")) }, onClick = {
                                menuFor = null
                                copyAddress(chipEmail(address))
                            })
                            DropdownMenuItem(text = { Text(tr("모든 주소 복사")) }, onClick = {
                                menuFor = null
                                copyAddress(chips.joinToString(", ") { chipEmail(it) })
                            })
                            DropdownMenuItem(text = { Text(tr("삭제")) }, onClick = { removeChip(index) })
                        }
                    }
                }
            }
            BasicTextField(
                value = field,
                onValueChange = { handleValueChange(it) },
                enabled = enabled,
                readOnly = !enabled,
                singleLine = true,
                textStyle = inputStyle.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { commitAndNext() }),
                modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).focusRequester(inputFocus)
                    .onFocusChanged {
                        val was = focused
                        focused = it.isFocused
                        if (was && !it.isFocused && enabled) commitPending()
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || !enabled) return@onPreviewKeyEvent false
                        if (suggestions.isNotEmpty()) {
                            when (event.key) {
                                Key.DirectionDown -> {
                                    selectedSuggestion = (selectedSuggestion + 1).coerceAtMost(suggestions.lastIndex)
                                    return@onPreviewKeyEvent true
                                }
                                Key.DirectionUp -> {
                                    selectedSuggestion = (selectedSuggestion - 1).coerceAtLeast(-1)
                                    return@onPreviewKeyEvent true
                                }
                                Key.Escape -> {
                                    clearSuggestions()
                                    return@onPreviewKeyEvent true
                                }
                                Key.Enter, Key.Tab -> {
                                    val chosen = suggestions.getOrNull(selectedSuggestion)
                                    if (chosen != null) chooseSuggestion(chosen)
                                    else {
                                        val typed = pending.trim()
                                        if (committable(typed) || unfinishedMailtoToken(typed) != null) {
                                            commitPending()
                                            if (event.key == Key.Tab) next.requestFocus()
                                        } else suggestions.firstOrNull()?.let(::chooseSuggestion)
                                    }
                                    return@onPreviewKeyEvent true
                                }
                            }
                        }
                        when {
                            event.key == Key.Backspace && pending.isEmpty() && chips.isNotEmpty() -> {
                                emit(chips.dropLast(1), pending)
                                true
                            }
                            event.key == Key.Tab -> {
                                commitPending()
                                next.requestFocus()
                                true
                            }
                            event.key == Key.Enter -> {
                                commitPending()
                                next.requestFocus()
                                true
                            }
                            else -> false
                        }
                    },
                decorationBox = { inner ->
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (field.text.isEmpty() && chips.isEmpty()) {
                            Text(
                                placeholder, style = inputStyle, color = colors.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        inner()
                    }
                }
            )
        }
    }
    suggestions.forEachIndexed { index, contact ->
        ListItem(
            modifier = Modifier.fillMaxWidth().clickable { chooseSuggestion(contact) },
            colors = ListItemDefaults.colors(
                containerColor = if (index == selectedSuggestion) MaterialTheme.colorScheme.secondaryContainer
                else Color.Transparent),
            content = { Text(contact.str("email")) },
            supportingContent = { if (contact.str("name").isNotBlank()) Text(contact.str("name")) }
        )
    }
}

@Composable
private fun RegionEditor(title: String, initial: String, close: () -> Unit, save: (MailDocument) -> Unit) {
    val cursor = remember { ComposeCursor() }
    var body by remember { mutableStateOf<MailDocument?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(initial) {
        try { body = withContext(Dispatchers.Default) { MailDocument.fromHtml(initial) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.userMessage() }
    }
    AlertDialog(onDismissRequest = close,
        title = { Text(title) },
        text = {
            val current = body
            if (current != null) Column(Modifier.verticalScroll(rememberScrollState())) {
                RichField(current, cursor, true) { body = it }
                FormattingBar(current, cursor, true, onChange = { body = it })
                if (current.needsReview) Text(tr("지원하지 않는 서식이나 이미지는 단순화되거나 제외됩니다."),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } else if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            else LinearProgressIndicator()
        },
        confirmButton = { TextButton({ body?.let(save) }, enabled = body != null) { Text(tr("적용")) } },
        dismissButton = { TextButton(close) { Text(tr("취소")) } })
}


internal fun canOfferWriting(access: JSONObject?, plain: Boolean, sourceEditor: Boolean): Boolean =
    !plain && !sourceEditor && access?.permitsAi("compose") == true
