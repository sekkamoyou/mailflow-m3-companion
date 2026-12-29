package dev.mailflow.m3

import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject

internal data class MailCommand(
    val name: String,
    val label: String,
    val binding: String = "",
    val group: String = "",
    val description: String = ""
)

internal val commands get() = buildList {
    val composeGroup = tr("작성 및 검색")
    val navigateGroup = tr("탐색")
    val messageGroup = tr("메시지 작업")
    val gtdGroup = tr("GTD")
    fun addKey(name: String, label: String, binding: String = "", group: String = navigateGroup, description: String = "") =
        add(MailCommand(name, label, binding, group, description))
    addKey("compose", tr("편지쓰기"), "c", composeGroup, tr("새 작성 창 열기"))
    addKey("focusSearch", tr("메일 검색"), "/", composeGroup, tr("검색창으로 이동"))
    addKey("showHelp", tr("단축키 목록 표시"), "?", composeGroup, tr("이 키보드 단축키 참조 표시"))
    addKey("nextMessage", tr("다음 메일"), "j", navigateGroup, tr("다음 메시지로 이동"))
    addKey("prevMessage", tr("이전 메일"), "k", navigateGroup, tr("이전 메시지로 이동"))
    addKey("openMessage", tr("메일 열기"), "o", navigateGroup, tr("선택한 항목이 없으면 첫 번째 메시지 열기"))
    addKey("goInbox", tr("모든 받은편지함"), "gi", navigateGroup, tr("통합 받은편지함으로 이동"))
    addKey("toggleLeftSidebar", tr("탐색 메뉴"), "ctrl+\\", navigateGroup, tr("왼쪽 사이드바 숨기기 또는 표시"))
    for (i in 1..9) addKey("goVisibleMailbox$i", tr("편지함 {1}", i), "ctrl+$i", navigateGroup,
        tr("화면에 표시된 {1}번 편지함 열기", i))
    addKey("openLabelPicker", tr("라벨 선택기 열기"), "ctrl+l", navigateGroup, tr("선택한 메시지를 폴더에 복사"))
    addKey("toggleRightSidebar", tr("오른쪽 사이드바 전환"), "ctrl+/", navigateGroup, tr("오른쪽 사이드바 숨기기 또는 표시"))
    addKey("reply", tr("답장"), "r", messageGroup, tr("현재 메시지에 답장하기"))
    addKey("replyAll", tr("전체 답장"), "a", messageGroup, tr("현재 메시지에 전체답장"))
    addKey("replyAllFromSelection", tr("선택한 메일에 전체 답장"), "ctrl+Enter", messageGroup, tr("선택한 메시지에 전체 답장"))
    addKey("forward", tr("전달"), "f", messageGroup, tr("현재 메시지 전달"))
    addKey("markUnread", tr("안 읽음으로 표시"), "u", messageGroup, tr("선택한 메시지를 읽지 않은 상태로 표시"))
    addKey("unsubscribe", tr("구독 취소"), "ctrl+shift+u", messageGroup, tr("선택한 메일링 리스트에서 구독 취소"))
    addKey("loadRemoteImages", tr("이미지 표시"), "i", messageGroup, tr("선택한 메시지의 외부 이미지 불러오기"))
    addKey("archive", tr("보관"), "e", messageGroup, tr("선택한 항목 또는 메시지 보관"))
    addKey("delete", tr("삭제"), "#", messageGroup, tr("선택한 항목 또는 메시지 삭제"))
    addKey("markSpam", tr("스팸 신고"), "!", messageGroup, tr("선택한 항목 또는 메시지를 스팸으로 표시"))
    addKey("moveToFolder", tr("폴더로 이동"), "shift+v", messageGroup, tr("선택한 항목 또는 메시지를 폴더로 이동"))
    addKey("toggleStar", tr("별표 전환"), "s", messageGroup, tr("현재 메시지에 별표 표시를 전환합니다."))
    addKey("toggleRead", tr("읽음 상태 전환"), "m", messageGroup, tr("현재 메시지를 읽음 또는 읽지 않음으로 표시"))
    addKey("selectMessage", tr("메일 선택"), "x", messageGroup, tr("현재 메시지를 선택하거나 선택 취소하세요."))
    addKey("undoAction", tr("실행 취소"), "ctrl+z", messageGroup,
        tr("토스트 알림이 표시되는 동안 최근 보관, 삭제, 이동 또는 스팸 처리 작업을 실행 취소합니다"))
    addKey("printMessage", tr("인쇄 및 PDF 저장"), "ctrl+p", messageGroup, tr("현재 메시지 인쇄"))
    for ((name, key) in mapOf("todo" to "t", "watch" to "w", "delegated" to "d", "reference" to "v", "someday" to "b")) {
        addKey("gtd" + name.replaceFirstChar { it.uppercase() },
            tr("업무 정리 · ") + gtdNames.getValue(name), key, gtdGroup,
            tr("선택한 메시지를 {1}로 분류", gtdNames.getValue(name)))
    }
    addKey("gtdDone", tr("업무 완료"), "shift+e", gtdGroup, tr("선택한 GTD 메시지를 완료로 표시"))
    addKey("editShortcuts", tr("단축키 설정"), "", navigateGroup, tr("키보드 단축키를 다시 지정합니다."))
    addKey("scheduled", tr("예약 메일함"))
    addKey("templates", tr("템플릿"))
    addKey("rules", tr("메일 규칙"))
    addKey("contacts", tr("연락처"))
    addKey("settings", tr("설정"))
}

internal fun MailCommand.binding(overrides: JSONObject?) =
    if (overrides?.has(name) == true) overrides.str(name) else binding

internal class KeySequence {
    private var first = ""
    private var time = 0L

    fun resolve(value: String, now: Long, overrides: JSONObject?): String? {
        val key = value.lowercase()
        val previous = first
        first = ""
        if (key == "escape") return null
        fun name(pressed: String) = commands.lastOrNull {
            pressed.isNotBlank() && it.binding(overrides).equals(pressed, true)
        }?.name
        if (key == "ctrl+k") return "palette"
        if (previous.isNotEmpty() && now - time in 0L..SEQUENCE_TIMEOUT_MS) name(previous + key)?.let { return it }
        name(key)?.let { return it }
        if (key.length == 1 && commands.any {
            val full = it.binding(overrides).lowercase()
            full.length == 2 && full[0].isLetter() && full[1].isLetter() && full.startsWith(key)
        }) {
            first = key
            time = now
            return "pending"
        }
        return null
    }
}

internal fun KeyEvent.shortcutBindingFromEvent(): String? {
    if (action != KeyEvent.ACTION_DOWN || repeatCount > 0 || KeyEvent.isModifierKey(keyCode)) return null
    val bare = when (keyCode) {
        KeyEvent.KEYCODE_ESCAPE -> "Escape"
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "Enter"
        KeyEvent.KEYCODE_DEL -> "Backspace"
        KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
        KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
        KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
        KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
        KeyEvent.KEYCODE_MOVE_HOME -> "Home"
        KeyEvent.KEYCODE_MOVE_END -> "End"
        KeyEvent.KEYCODE_PAGE_UP -> "PageUp"
        KeyEvent.KEYCODE_PAGE_DOWN -> "PageDown"
        KeyEvent.KEYCODE_INSERT -> "Insert"
        KeyEvent.KEYCODE_TAB -> "Tab"
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F" + (keyCode - KeyEvent.KEYCODE_F1 + 1)
        else -> getUnicodeChar(metaState and KeyEvent.META_SHIFT_MASK).takeIf { it > 32 }?.toChar()?.toString() ?: return null
    }
    return shortcutBinding(isCtrlPressed || isMetaPressed, isShiftPressed, isAltPressed, bare)
}

private val WINDOW_MESSAGE_ACTIONS = setOf(
    "reply", "replyAll", "forward", "replyAllFromSelection", "toggleStar", "printMessage",
    "markUnread", "openLabelPicker", "unsubscribe", "loadRemoteImages", "markSpam",
    "moveToFolder", "archive", "delete", "toggleRead"
)

@Composable
internal fun MailCommands(mail: Mailbox, drawer: () -> Unit) {
    val context = LocalContext.current
    var modal by remember { mutableStateOf("") }
    var targets by remember { mutableStateOf(emptyList<JSONObject>()) }
    var windowTarget by remember { mutableStateOf<ReadingWindow?>(null) }
    var represented by remember { mutableStateOf<List<String>?>(null) }
    val sequence = remember { KeySequence() }
    val sidebar = LocalRightSidebar.current
    val hover = LocalGtdHover.current
    fun run(name: String) {
        when (name) {
            "pending" -> return
            "palette" -> { mail.commandMode = "palette"; return }
            "showHelp" -> { mail.commandMode = "help"; return }
            "editShortcuts" -> { mail.commandMode = "edit"; return }
            "compose" -> { mail.compose(); return }
            "focusSearch" -> { mail.selection = emptySet(); mail.closeMessage(); mail.searchRequested = true; return }
            "goInbox" -> { mail.navigate(MailQuery()); return }
            "toggleLeftSidebar" -> { drawer(); return }
            "toggleRightSidebar" -> { sidebar?.toggle(); return }
            "settings" -> { mail.page = Page.SETTINGS; return }
            "templates" -> { mail.page = Page.TEMPLATES; return }
            "rules" -> { mail.page = Page.RULES; return }
            "contacts" -> { mail.page = Page.CONTACTS; return }
            "scheduled" -> { mail.page = Page.SCHEDULED; return }
            "undoAction" -> {
                mail.snackbar.currentSnackbarData?.takeIf { it.visuals.actionLabel == tr("실행 취소") }?.performAction()
                return
            }
        }
        if (name.startsWith("goVisibleMailbox")) {
            val index = name.last().digitToIntOrNull()?.minus(1) ?: return
            val next = mail.visibleMailboxTargets().getOrNull(index) ?: return
            if (next.page != null) { mail.page = next.page; return }
            val query = next.query ?: return
            if (query.account.isNotEmpty()) mail.getFolders(query.account)
            mail.navigate(query)
            return
        }
        val front = mail.windows.lastOrNull { !it.minimized }
        val listRows = if (mail.selection.isEmpty()) listOfNotNull(mail.current)
            else mail.messages.filter { it.id in mail.selection }
        val hoverTarget = if (name.startsWith("gtd") && sidebar?.visible == true) {
            hover?.target?.takeIf { target ->
                mail.pluginActive("gtd") &&
                    mail.accounts.any { it.id == target.message.str("account_id") && it.gtdActive }
            }
        } else null
        val useWindow = hoverTarget == null && front != null && name in WINDOW_MESSAGE_ACTIONS
        val targetRows = when {
            hoverTarget != null -> listOf(hoverTarget.message)
            useWindow -> listOf(front!!.message)
            else -> listRows
        }
        val row = targetRows.firstOrNull()
        val window = if (useWindow) front else null
        val body = if (window != null) window.body else mail.body
        val active = mail.current
        fun choose(action: String) {
            targets = targetRows
            windowTarget = window
            represented = hoverTarget?.states
            modal = action
        }
        if (name == "openLabelPicker") {
            if (targetRows.size > 1) { mail.show(tr("메일 한 개를 선택하세요.")); return }
            if (row == null) return
            choose("label")
            return
        }
        if (name == "selectMessage") {
            active?.let { mail.toggle(it.id) }
            return
        }
        if (name in setOf("nextMessage", "prevMessage")) {
            if (mail.messages.isEmpty()) return
            val currentId = active?.id ?: row?.id
            val index = mail.messages.indexOfFirst { it.id == currentId }
            val step = if (name == "nextMessage") 1 else -1
            val nextIndex = adjacentMessageIndex(mail.messages.size, index, step) ?: return
            mail.messages.getOrNull(nextIndex)?.let {
                mail.selection = emptySet()
                mail.open(it)
            }
            return
        }
        if (name == "openMessage") {
            if (active != null || mail.messages.isEmpty()) return
            val first = mail.messages.first()
            mail.selection = emptySet()
            mail.open(first)
            return
        }
        if (row == null) {
            mail.show(tr("먼저 메일을 열거나 선택하세요."))
            return
        }
        when {
            name == "archive" -> {
                if (window != null) mail.windows.remove(window)
                mail.change(targetRows, "archive")
            }
            name == "delete" -> choose("delete")
            name == "moveToFolder" -> if (targetRows.all { it.str("account_id") == row.str("account_id") }) choose("move")
                else mail.show(tr("같은 계정의 메일만 함께 이동할 수 있습니다."))
            name == "markSpam" -> choose("spam")
            name == "toggleStar" -> mail.flag(targetRows, "star", targetRows.any { !it.starred })
            name == "toggleRead" || name == "markUnread" -> {
                val mark = name != "markUnread" && targetRows.any { !it.read }
                mail.flag(targetRows, "read", mark)
                if (!mark && window == null) mail.closeMessage()
            }
            targetRows.size > 1 -> mail.show(tr("메일 한 개를 선택하세요."))
            name == "unsubscribe" && row.str("list_unsubscribe").isNotEmpty() -> choose("unsubscribe")
            name == "loadRemoteImages" && body?.optBoolean("hasBlockedRemoteImages") == true ->
                mail.showImageConfirm = row.id
            name == "printMessage" && body != null ->
                runCatching { printMail(context, row, requireNotNull(body), mail.api) }
                    .onFailure { mail.show(tr("인쇄 서비스를 열 수 없습니다.")) }
            name.startsWith("gtd") && mail.pluginActive("gtd") &&
                mail.accounts.any { it.id == row.str("account_id") && it.gtdActive } -> choose(name)
            name in setOf("reply", "replyAll", "replyAllFromSelection", "forward") -> {
                val mode = if (name == "replyAllFromSelection") "replyAll" else name
                mail.selection = emptySet()
                if (window != null) mail.compose(mode, source = row, content = window.body)
                else if (row.id == active?.id && mail.body != null) mail.compose(mode)
                else mail.open(row, reply = mode)
            }
            else -> mail.show(tr("이 메일에서 사용할 수 없는 작업입니다."))
        }
    }
    DisposableEffect(mail) {
        mail.keyHandler = { event ->
            if (mail.searchFieldFocused || mail.commandMode.isNotEmpty() || modal.isNotEmpty() || mail.composing != null) false
            else {
                val key = event.shortcutBindingFromEvent()
                val name = key?.let { sequence.resolve(it, event.eventTime, mail.prefs.optJSONObject("shortcuts")) }
                if (name != null) run(name)
                name != null
            }
        }
        onDispose { mail.keyHandler = null }
    }
    if (mail.commandMode.isNotEmpty()) CommandDialog(mail, ::run)
    if (modal.isNotEmpty()) {
        val close = {
            if (modal.startsWith("gtd")) hover?.let { it.revision = it.revision + 1 }
            modal = ""
            targets = emptyList()
            windowTarget = null
            represented = null
        }
        val rows = targets
        val savedWindow = windowTarget
        when {
            modal == "label" && rows.firstOrNull() != null ->
                LabelPickerDialog(mail, rows.first(), close)
            modal.startsWith("gtd") && rows.firstOrNull() != null ->
                GtdActions(mail, rows.first(), represented, shortcut = modal.drop(3).lowercase(), close = close)
            savedWindow != null && modal in setOf("delete", "spam", "ham") ->
                WindowActionConfirm(mail, savedWindow, rows, modal, close)
            savedWindow != null && modal == "move" && rows.firstOrNull() != null ->
                MailFolderDialog(mail, rows, "move", close) { path ->
                    mail.windows.remove(savedWindow)
                    mail.change(rows, "move", path)
                    close()
                }
            rows.firstOrNull() != null -> MailActionDialog(mail, rows, modal, close = close)
        }
    }
}
