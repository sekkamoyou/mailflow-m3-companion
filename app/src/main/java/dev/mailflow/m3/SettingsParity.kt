package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

internal sealed interface SettingsDestination {
    data class Anchor(val key: String) : SettingsDestination
    data class Page(val page: dev.mailflow.m3.Page) : SettingsDestination
}

internal data class SettingsEntry(
    val id: String,
    val label: String,
    val keywords: List<String>,
    val breadcrumb: String,
    val destination: SettingsDestination,
    val adminOnly: Boolean = false,
    val demoHidden: Boolean = false
)

internal fun matchingSettings(entries: List<SettingsEntry>, query: String, isAdmin: Boolean): List<SettingsEntry> {
    val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return emptyList()
    return entries.filter { entry ->
        if (entry.adminOnly && !isAdmin) return@filter false
        val haystack = buildString {
            append(entry.label).append(' ').append(entry.breadcrumb).append(' ')
            entry.keywords.forEach { append(it).append(' ') }
        }.lowercase(Locale.ROOT)
        terms.all { it in haystack }
    }
}

internal val syncIntervalChoices = listOf(15, 30, 60, 120)

internal fun syncIntervalOptions(): Map<String, String> = syncIntervalChoices.associate {
    it.toString() to if (it < 60) tr("{1}초", it) else tr("{1}분", it / 60)
}

internal val pageSizeChoices = listOf(25, 50, 100, 200)

internal fun pageSizeOptions(): Map<String, String> = pageSizeChoices.associate {
    it.toString() to tr("{1}개", it)
}

internal const val DEFAULT_FOLDER_SYNC_INTERVAL = "1800"

internal fun folderSyncIntervalOptions(): Map<String, String> = linkedMapOf(
    "900" to tr("15분"), "1800" to tr("30분"), "3600" to tr("1시간"), "0" to tr("안 함")
)

internal fun folderSyncIntervalValue(prefs: JSONObject): String =
    prefs.str("folderSyncInterval").trim().takeIf { it in folderSyncIntervalOptions() } ?: DEFAULT_FOLDER_SYNC_INTERVAL

internal val uiScaleValues = (80..130 step 5).toList()

internal fun uiScalePercent(value: Int): Int = value.coerceIn(80, 130).let { raw ->
    uiScaleValues.minByOrNull { kotlin.math.abs(it - raw) } ?: 100
}

internal fun settingsSessionDaysValue(prefs: JSONObject): String =
    prefs.str("sessionDays").ifBlank { "0" }

internal fun settingsSessionDayOptions(prefs: JSONObject): Map<String, String> =
    sessionDayOptions(prefs.optInt("sessionDaysDefault", 0))

internal enum class AppearanceSaveStatus { SAVED, SAVING, ERROR }

// Dedicated appearance save queue so the settings screen can show the exact save state and
// offer retry without changing Mailbox's shared preference saving contract.
internal class AppearanceSaveController(
    private val api: MailApi,
    private val scope: CoroutineScope,
    private val onSaved: () -> Unit
) {
    var status by mutableStateOf(AppearanceSaveStatus.SAVED)
        private set
    var error by mutableStateOf("")
        private set
    private var pending: JSONObject? = null

    val hasPending: Boolean get() = pending != null

    fun save(operation: JSONObject) {
        if (status == AppearanceSaveStatus.SAVING) return
        pending = JSONObject(operation.toString())
        submit()
    }

    fun retry() {
        if (status == AppearanceSaveStatus.SAVING || pending == null) return
        submit()
    }

    private fun submit() {
        val changes = pending ?: return
        status = AppearanceSaveStatus.SAVING
        error = ""
        scope.launch {
            try {
                api.request("PATCH", "/auth/preferences", JSONObject(changes.toString()))
                pending = null
                status = AppearanceSaveStatus.SAVED
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = AppearanceSaveStatus.ERROR
                error = e.userMessage()
            }
        }
    }
}

internal fun settingsIndex(
    isAdmin: Boolean,
    isDemo: Boolean,
    dynamicColorSupported: Boolean = true
): List<SettingsEntry> {
    val settingsCrumb = tr("설정")
    val appearanceCrumb = "$settingsCrumb › ${tr("화면")}"
    val mailboxCrumb = "$settingsCrumb › ${tr("편지함")}"
    val readingCrumb = "$settingsCrumb › ${tr("메일 읽기 및 동작")}"
    val composeCrumb = "$settingsCrumb › ${tr("메일 작성")}"
    val securityCrumb = "$settingsCrumb › ${tr("보안")}"
    val syncCrumb = "$settingsCrumb › ${tr("동기화")}"
    val toolsCrumb = "$settingsCrumb › ${tr("도구 및 연동")}"
    val profileCrumb = "$settingsCrumb › ${tr("프로필과 보안")}"
    val accountsCrumb = "$settingsCrumb › ${tr("이메일 계정")}"
    val notificationsCrumb = "$settingsCrumb › ${tr("알림")}"
    val folderCrumb = "$settingsCrumb › ${tr("폴더 관리 및 정리")}"
    val categoriesCrumb = "$settingsCrumb › ${tr("메일 분류 기준")}"
    val rulesCrumb = "$settingsCrumb › ${tr("메일 규칙과 서버 필터")}"
    val spamCrumb = "$settingsCrumb › ${tr("스팸 및 차단 목록")}"
    val templatesCrumb = "$settingsCrumb › ${tr("메일 템플릿")}"
    val pluginsCrumb = "$settingsCrumb › ${tr("플러그인 및 연동")}"
    val webhooksCrumb = "$settingsCrumb › ${tr("알림 웹훅")}"
    val aiCrumb = "$settingsCrumb › ${tr("AI 도우미")}"
    val adminCrumb = "$settingsCrumb › ${tr("관리자 설정")}"
    val diagnosticsCrumb = "$settingsCrumb › ${tr("진단 보고서")}"
    val appInfoCrumb = "$settingsCrumb › ${tr("앱 정보")}"

    val result = mutableListOf<SettingsEntry>()
    fun add(entry: SettingsEntry) {
        if (entry.adminOnly && !isAdmin) return
        if (entry.demoHidden && isDemo) return
        if (entry.id == "appearance-wallpaper" && !dynamicColorSupported) return
        result += entry
    }
    fun anchor(
        id: String, label: String, keywords: List<String>, crumb: String, key: String,
        adminOnly: Boolean = false, demoHidden: Boolean = false
    ) = add(SettingsEntry(id, label, keywords, crumb, SettingsDestination.Anchor(key), adminOnly, demoHidden))
    fun pageEntry(
        id: String, label: String, keywords: List<String>, crumb: String, page: dev.mailflow.m3.Page,
        adminOnly: Boolean = false, demoHidden: Boolean = false
    ) = add(SettingsEntry(id, label, keywords, crumb, SettingsDestination.Page(page), adminOnly, demoHidden))

    // Direct settings controls.
    anchor("default-sender", tr("기본 발신 주소"),
        listOf("from", "sender", "default sender", "send from", "alias", "identity", "발신", "보내는 사람", "별칭", "기본 발신"),
        "$settingsCrumb › ${tr("기본 발신 주소")}", "default-sender")
    anchor("language", tr("언어"),
        listOf("language", "locale", "french", "english", "spanish", "german", "deutsch", "russian", "chinese",
            "italian", "czech", "portuguese", "brasil", "korean", "한국어", "français", "español", "언어", "번역") +
            languageNames.values.toList(),
        appearanceCrumb, "language")
    anchor("appearance-theme", tr("테마"),
        listOf("theme", "dark", "light", "system", "color", "colour", "dark mode", "light mode", "테마", "다크", "라이트", "시스템", "색상"),
        appearanceCrumb, "theme")
    anchor("appearance-wallpaper", tr("배경화면 색상 사용 (선택)"),
        listOf("wallpaper", "dynamic color", "material you", "android color", "배경화면", "동적 색상", "머티리얼 유", "색상"),
        appearanceCrumb, "wallpaper")
    anchor("appearance-palette", tr("색상 팔레트"),
        listOf("palette", "color", "colour", "purple", "blue", "teal", "green", "orange", "rose",
            "팔레트", "색상", "보라", "파랑", "청록", "초록", "주황", "장미"),
        appearanceCrumb, "palette")
    anchor("appearance-custom", tr("맞춤 색상과 앱 이름"),
        listOf("custom", "color", "colour", "hex", "picker", "seed color", "app name", "branding", "display name",
            "맞춤", "사용자 지정", "색상", "HEX", "앱 이름"),
        appearanceCrumb, "custom-color")
    anchor("appearance-sync", tr("외관 설정 동기화"),
        listOf("appearance", "sync", "separate", "shared", "mobile", "desktop", "theme sync", "device",
            "외관", "동기화", "분리", "공유", "모바일", "데스크톱", "기기"),
        appearanceCrumb, "appearance-sync")
    anchor("appearance-font-size", tr("화면 배율"),
        listOf("font size", "text size", "zoom", "scale", "accessibility", "larger text", "80", "100", "130",
            "글꼴 크기", "글자 크기", "화면 배율", "배율", "확대", "축소"),
        appearanceCrumb, "font-size")
    anchor("appearance-time-format", tr("시간 형식"),
        listOf("time format", "clock", "12-hour", "24-hour", "시간 형식", "시간", "12시간", "24시간"),
        appearanceCrumb, "time-format")

    pageEntry("folders", tr("폴더 관리 및 정리"),
        listOf("folder", "folders", "manage", "favorite", "hidden", "order", "폴더", "정리", "즐겨찾기", "숨긴 폴더", "폴더 순서"),
        folderCrumb, Page.FOLDERS)
    pageEntry("categories", tr("메일 분류 기준"),
        listOf("categories", "categorize", "newsletter", "promotion", "social", "automated", "inbox tabs",
            "sort emails", "classify", "카테고리", "분류", "소셜", "프로모션", "뉴스레터", "자동 알림"),
        categoriesCrumb, Page.CATEGORIES)
    anchor("tags", tr("태그 관리"),
        listOf("tag", "tags", "label", "labels", "태그", "라벨"),
        mailboxCrumb, "settings-tags")
    pageEntry("rules", tr("메일 규칙과 서버 필터"),
        listOf("rule", "rules", "filter", "condition", "action", "move", "auto", "automate", "inbox rule", "sort",
            "sieve", "managesieve", "server filter", "server rule", "script", "vacation", "dovecot",
            "규칙", "필터", "서버 필터", "자동"),
        rulesCrumb, Page.RULES)
    pageEntry("spam", tr("스팸 및 차단 목록"),
        listOf("spam", "block", "blocked", "sender", "blacklist", "domain", "차단", "스팸", "차단 목록", "학습"),
        spamCrumb, Page.SPAM)
    anchor("message-previews", tr("메일 미리보기"),
        listOf("preview", "snippet", "message preview", "미리보기"),
        mailboxCrumb, "message-previews")
    anchor("sender-avatars", tr("보낸 사람 아바타"),
        listOf("avatar", "sender photo", "contact photo", "아바타", "보낸 사람"),
        mailboxCrumb, "sender-avatars")
    anchor("categorization", tr("받은편지함 자동 분류"),
        listOf("categorization", "auto categorize", "inbox tabs", "자동 분류", "분류"),
        mailboxCrumb, "categorization")
    anchor("conversation", tr("대화형 보기"),
        listOf("thread", "conversation", "grouping", "threading", "group", "대화", "스레드", "대화형"),
        mailboxCrumb, "conversation")
    anchor("layout", tr("편지함 배치"),
        listOf("layout", "pane", "split", "preview", "reading pane", "side by side", "stacked",
            "배치", "레이아웃", "분할"),
        mailboxCrumb, "layout")
    anchor("page-size", tr("한 번에 불러올 메일"),
        listOf("per page", "batch", "messages per page", "count", "25", "50", "100", "200", "page size",
            "한 번에", "불러올", "페이지", "개수"),
        mailboxCrumb, "page-size")
    anchor("scroll-mode", tr("자동으로 다음 메일 불러오기"),
        listOf("scroll", "infinite", "paginated", "pagination", "pages", "무한", "스크롤", "자동", "불러오기"),
        mailboxCrumb, "scroll-mode")
    anchor("after-remove", tr("이동 또는 삭제 후"),
        listOf("next message", "auto advance", "after delete", "after archive", "open next", "previous message",
            "이동", "삭제", "다음 메일", "이전 메일"),
        mailboxCrumb, "after-remove")

    anchor("dark-bodies", tr("어두운 테마에서 메일 본문도 어둡게 표시"),
        listOf("dark email", "email body", "dark mode", "dark message", "white background",
            "다크", "어두운", "본문", "이메일 본문"),
        readingCrumb, "dark-bodies")
    anchor("swipe-left", tr("왼쪽으로 밀기"),
        listOf("swipe", "gesture", "mobile", "swipe left", "touch", "스와이프", "밀기", "왼쪽"),
        readingCrumb, "swipe-left")
    anchor("swipe-right", tr("오른쪽으로 밀기"),
        listOf("swipe", "gesture", "mobile", "swipe right", "touch", "스와이프", "밀기", "오른쪽"),
        readingCrumb, "swipe-right")
    anchor("row-list", tr("호버 시 빠른 작업"),
        listOf("hover", "quick actions", "row actions", "pointer", "mouse", "호버", "빠른 작업", "마우스"),
        readingCrumb, "row-list")
    anchor("mark-read", tr("읽음으로 표시"),
        listOf("mark read", "mark as read", "read delay", "auto read", "manual read", "unread",
            "읽음", "읽음 처리", "지연"),
        readingCrumb, "mark-read")
    anchor("message-privacy", tr("외부 이미지 차단"),
        listOf("images", "remote", "block", "privacy", "tracking pixel", "spy pixel", "block images",
            "image whitelist", "whitelist", "allow", "allowed domain",
            "이미지", "원격 이미지", "차단", "개인정보", "추적", "허용 목록"),
        readingCrumb, "message-privacy")
    anchor("sender-favicons", tr("발신자 도메인 아이콘"),
        listOf("sender", "favicon", "avatar", "contact photo", "website icon", "logo",
            "발신자", "도메인", "아이콘"),
        readingCrumb, "sender-favicons", demoHidden = true)
    anchor("gravatar", tr("Gravatar 아바타"),
        listOf("gravatar", "avatar", "sender", "photo", "그라바타", "아바타"),
        readingCrumb, "gravatar", demoHidden = true)

    pageEntry("templates", tr("메일 템플릿"),
        listOf("template", "templates", "snippet", "서식", "템플릿"),
        templatesCrumb, Page.TEMPLATES)
    anchor("reply-default", tr("기본 답장 방식"),
        listOf("reply", "reply all", "default reply", "답장", "전체 답장"),
        composeCrumb, "reply-default")
    anchor("plaintext", tr("일반 텍스트로 보내기"),
        listOf("compose", "format", "rich text", "plain text", "html", "editor",
            "일반 텍스트", "서식", "작성"),
        composeCrumb, "plaintext")
    anchor("autosave", tr("임시 메일 자동 저장"),
        listOf("autosave", "auto save", "save draft", "drafts", "automatic save",
            "임시", "자동 저장", "임시보관함"),
        composeCrumb, "autosave", demoHidden = true)
    anchor("auto-open-reply", tr("작성하던 답장 자동 열기"),
        listOf("auto open", "reply draft", "draft", "답장", "자동 열기", "임시"),
        composeCrumb, "auto-open-reply", demoHidden = true)
    anchor("undo-send", tr("보내기 취소 시간"),
        listOf("undo send", "undo", "unsend", "send delay", "recall sent", "off",
            "보내기 취소", "취소", "전송"),
        "$settingsCrumb › ${tr("보내기 취소 시간")}", "undo-send", demoHidden = true)
    anchor("session-days", tr("미사용 시 로그인 유지"),
        listOf("session", "sign-in length", "login", "session days", "로그인 유지", "세션", "로그인", "유지"),
        securityCrumb, "session-days", demoHidden = true)
    anchor("lock-pin", tr("화면 잠금 PIN"),
        listOf("pin", "lock", "screen lock", "security", "잠금", "PIN", "비밀번호"),
        securityCrumb, "lock-pin", demoHidden = true)
    anchor("auto-lock", tr("자동 잠금"),
        listOf("auto lock", "lock timeout", "auto-lock", "자동 잠금", "잠금"),
        securityCrumb, "auto-lock", demoHidden = true)
    anchor("sync-interval", tr("메일 확인 주기"),
        listOf("sync", "interval", "frequency", "refresh", "poll", "check mail", "15s", "30s", "60s", "120s",
            "동기화", "주기", "메일 확인", "새 메일"),
        syncCrumb, "sync-interval", demoHidden = true)
    anchor("folder-sync-interval", tr("폴더 목록 동기화"),
        listOf("folder", "sync", "structure", "list", "refresh", "mailbox", "15 min", "30 min", "1 hour", "never",
            "폴더", "동기화", "주기", "30분"),
        syncCrumb, "folder-sync-interval", demoHidden = true)

    pageEntry("plugins", tr("플러그인 및 연동"),
        listOf("plugin", "plugins", "extension", "extensions", "add-on", "addon", "gtd", "activate",
            "enable feature", "modules", "플러그인", "연동", "확장"),
        pluginsCrumb, Page.PLUGINS)
    pageEntry("webhooks", tr("알림 웹훅"),
        listOf("webhook", "ntfy", "gotify", "웹훅", "알림"),
        webhooksCrumb, Page.WEBHOOKS)
    pageEntry("ai", tr("AI 도우미"),
        listOf("ai", "artificial intelligence", "chatgpt", "ollama", "llm", "language model", "summarize",
            "draft", "compose assistant", "openai", "local ai", "inference", "gpt", "AI", "도우미", "요약", "번역"),
        aiCrumb, Page.AI, demoHidden = true)
    pageEntry("admin", tr("관리자 설정"),
        listOf("admin", "server", "users", "smtp", "oidc", "sso", "backup", "restore", "policy",
            "관리자", "서버"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("diagnostics", tr("진단 보고서"),
        listOf("diagnostic", "diagnostics", "report", "log", "troubleshoot", "진단", "보고서"),
        diagnosticsCrumb, Page.DIAGNOSTICS, demoHidden = true)
    anchor("open-browser", tr("브라우저에서 MailFlow 열기"),
        listOf("browser", "web", "open", "website", "브라우저", "열기"),
        toolsCrumb, "open-browser", demoHidden = true)
    anchor("device-mail-link", tr("메일 링크 열기"),
        listOf("link", "deep link", "paste", "open link", "scheduled", "mail link", "메일 링크", "링크 열기",
            "붙여넣기", "딥링크", "예약"),
        toolsCrumb, "device-mail-link", demoHidden = true)
    anchor("app-info", tr("앱 정보"),
        listOf("about", "app info", "version", "license", "source code", "sponsor", "website",
            "앱 정보", "버전", "라이선스", "소스", "후원", "웹사이트", "비즈니스 라이선스", "AGPL"),
        appInfoCrumb, "app-info")

    // Nested settings pages.
    pageEntry("profile", tr("프로필"), listOf("profile", "account", "username", "avatar", "display name",
        "프로필", "계정", "사용자 이름", "사진"), profileCrumb, Page.PROFILE, demoHidden = true)
    pageEntry("accounts", tr("이메일 계정"),
        listOf("account", "email", "imap", "smtp", "gmail", "yahoo", "icloud", "password", "add account",
            "connect", "계정", "이메일", "비밀번호"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("oauth", tr("Google 및 Microsoft 계정 연결"),
        listOf("google", "microsoft", "outlook", "oauth", "connect", "link", "계정 연결", "구글", "마이크로소프트"),
        profileCrumb, Page.OAUTH, demoHidden = true)
    pageEntry("notifications", tr("알림"),
        listOf("notification", "push", "sound", "vibrate", "alerts", "알림", "소리", "진동"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)

    pageEntry("profile-edit", tr("프로필 수정"),
        listOf("profile", "name", "avatar", "photo", "display name", "프로필", "이름", "사진", "표시 이름"),
        profileCrumb, Page.PROFILE, demoHidden = true)
    pageEntry("profile-password", tr("비밀번호 변경"),
        listOf("password", "change password", "new password", "reset password", "credentials",
            "비밀번호", "변경", "재설정"),
        profileCrumb, Page.PROFILE, demoHidden = true)
    pageEntry("profile-recovery", tr("복구 이메일"),
        listOf("recovery", "recovery email", "backup email", "reset link", "복구", "이메일", "재설정"),
        profileCrumb, Page.PROFILE, demoHidden = true)
    pageEntry("profile-2fa", tr("2단계 인증"),
        listOf("2fa", "totp", "authenticator", "two factor", "otp", "two-factor", "mfa", "security code",
            "2단계", "인증", "인증 앱", "보안"),
        profileCrumb, Page.PROFILE, demoHidden = true)
    pageEntry("profile-identities", tr("연결된 로그인 계정"),
        listOf("sso", "linked", "identity", "provider", "link", "unlink", "oidc", "connect identity",
            "연결", "로그인", "계정", "통합 로그인"),
        profileCrumb, Page.PROFILE, demoHidden = true)
    pageEntry("profile-tokens", tr("개인 API 토큰"),
        listOf("api", "token", "api token", "access token", "personal access token", "bearer", "mcp",
            "script", "revoke", "토큰", "API"),
        profileCrumb, Page.PROFILE, demoHidden = true)

    pageEntry("accounts-add", tr("계정 추가"),
        listOf("add account", "new account", "connect", "imap", "smtp", "계정 추가", "연결"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-signature", tr("서명"),
        listOf("signature", "sign off", "footer", "alias", "send as", "서명", "별칭"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-alias", tr("발신 별칭"),
        listOf("alias", "send as", "identity", "from", "별칭", "발신"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-auto-cc", tr("자동 참조"),
        listOf("cc", "bcc", "copy", "carbon copy", "blind copy", "always bcc", "automatic", "copy to myself",
            "참조", "숨은참조", "자동"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-auto-bcc", tr("자동 숨은참조"),
        listOf("bcc", "blind copy", "always bcc", "copy to myself", "숨은참조", "자동"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-imap", tr("받는 메일 · IMAP"),
        listOf("imap", "incoming", "server", "port", "tls", "받는 메일", "서버", "포트"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-smtp", tr("보내는 메일 · SMTP"),
        listOf("smtp", "outgoing", "send", "port", "tls", "보내는 메일", "서버", "포트"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-color", tr("계정 색상"),
        listOf("account color", "color", "colour", "hex", "계정 색상", "색상"),
        accountsCrumb, Page.ACCOUNTS)
    pageEntry("accounts-oauth", tr("외부 로그인"),
        listOf("oauth", "google", "microsoft", "reauthenticate", "external login", "외부 로그인", "다시 인증"),
        accountsCrumb, Page.ACCOUNTS, demoHidden = true)

    pageEntry("notifications-realtime", tr("실시간 메일 알림"),
        listOf("realtime", "push", "notification", "live", "실시간", "알림"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-preview", tr("보낸 사람 및 제목 표시"),
        listOf("preview", "sender", "subject", "privacy", "보낸 사람", "제목", "표시"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-avatars", tr("보낸 사람 사진 표시"),
        listOf("avatar", "photo", "sender", "보낸 사람", "사진", "아바타"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-recovery", tr("놓친 메일 알림 복구"),
        listOf("missed", "recovery", "reconnect", "놓친 메일", "복구", "다시 연결"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-android", tr("Android 알림 설정"),
        listOf("android", "permission", "sound", "vibration", "lock screen", "channel", "알림 설정", "소리", "진동"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-accounts", tr("계정별 알림"),
        listOf("account", "per account", "계정별", "알림", "계정"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-priorities", tr("분류별 중요도"),
        listOf("priority", "priorities", "category", "push", "delivery", "importance", "중요도", "분류", "우선순위", "푸시"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)
    pageEntry("notifications-sound", tr("알림음"),
        listOf("sound", "notification sound", "audio", "alert", "beep", "chime", "알림음", "소리"),
        notificationsCrumb, Page.NOTIFICATIONS, demoHidden = true)

    pageEntry("folders-favorites", tr("즐겨찾기"), listOf("favorite", "star", "pin", "즐겨찾기"),
        folderCrumb, Page.FOLDERS)
    pageEntry("folders-hidden", tr("숨긴 폴더"), listOf("hidden", "hide", "visible", "숨긴", "숨기기"),
        folderCrumb, Page.FOLDERS)
    pageEntry("folders-order", tr("폴더 순서"), listOf("order", "sort", "reorder", "순서", "정렬"),
        folderCrumb, Page.FOLDERS)
    pageEntry("folders-create", tr("폴더 만들기"), listOf("create", "new folder", "add folder", "만들기", "새 폴더"),
        folderCrumb, Page.FOLDERS, demoHidden = true)
    pageEntry("folders-rename", tr("폴더 이름 변경"), listOf("rename", "name", "이름 변경", "이름"),
        folderCrumb, Page.FOLDERS, demoHidden = true)
    pageEntry("folders-empty", tr("폴더 비우기"), listOf("empty", "delete messages", "비우기"),
        folderCrumb, Page.FOLDERS, demoHidden = true)
    pageEntry("folders-delete", tr("폴더 삭제"), listOf("delete", "remove folder", "삭제"),
        folderCrumb, Page.FOLDERS, demoHidden = true)
    pageEntry("folders-usage", tr("폴더 사용량"), listOf("usage", "storage", "size", "사용량", "용량"),
        folderCrumb, Page.FOLDERS, demoHidden = true)

    pageEntry("categories-global", tr("모든 계정 자동 분류"),
        listOf("categorization", "auto categorize", "all accounts", "자동 분류", "모든 계정"),
        categoriesCrumb, Page.CATEGORIES)
    pageEntry("categories-accounts", tr("계정별 분류"),
        listOf("account", "per account", "recategorize", "분류", "계정별", "다시 분류"),
        categoriesCrumb, Page.CATEGORIES)
    pageEntry("categories-social", tr("소셜 발신자 목록"),
        listOf("social", "sender list", "source", "url", "소셜", "발신자", "목록", "구독"),
        categoriesCrumb, Page.CATEGORIES)

    pageEntry("rules-inbox", tr("받은편지함 규칙"),
        listOf("rule", "inbox rule", "filter", "condition", "action", "규칙", "받은편지함", "조건", "작업"),
        rulesCrumb, Page.RULES)
    pageEntry("rules-sieve", tr("서버 필터 · Sieve"),
        listOf("sieve", "managesieve", "server filter", "server rule", "script", "vacation", "dovecot",
            "서버 필터", "스크립트", "부재중"),
        rulesCrumb, Page.RULES)
    pageEntry("rules-run", tr("규칙 실행"),
        listOf("run rules", "apply", "existing mail", "실행", "기존 메일", "적용"),
        rulesCrumb, Page.RULES)

    pageEntry("spam-blocked", tr("차단한 주소"),
        listOf("block", "blocked", "sender", "blacklist", "address", "차단", "차단한 주소", "블랙리스트"),
        spamCrumb, Page.SPAM)
    pageEntry("spam-filter", tr("계정별 스팸 필터"),
        listOf("spam filter", "per account", "trusted", "authserv", "스팸 필터", "계정별", "인증 서버"),
        spamCrumb, Page.SPAM)
    pageEntry("spam-learning", tr("학습 및 판정 기준"),
        listOf("spam", "learning", "threshold", "model", "criteria", "학습", "판정 기준", "스팸"),
        spamCrumb, Page.SPAM)

    pageEntry("templates-new", tr("새 템플릿"),
        listOf("new template", "create template", "template", "템플릿", "새 템플릿", "만들기"),
        templatesCrumb, Page.TEMPLATES)

    pageEntry("plugins-gtd", tr("업무 정리 (GTD)"),
        listOf("gtd", "todo", "getting things done", "watch", "delegated", "someday", "reference",
            "next action", "waiting", "inbox zero", "pet", "업무 정리", "할 일"),
        pluginsCrumb, Page.PLUGINS)
    pageEntry("plugins-todoist", "Todoist",
        listOf("todoist", "tasks", "to-do", "할 일", "연동"),
        pluginsCrumb, Page.PLUGINS)
    pageEntry("plugins-templates", tr("메일 템플릿"),
        listOf("template", "templates", "plugin", "템플릿", "플러그인"),
        pluginsCrumb, Page.TEMPLATES)

    pageEntry("webhooks-settings", tr("알림 웹훅"),
        listOf("webhook", "ntfy", "gotify", "url", "token", "웹훅", "알림", "대상 URL"),
        webhooksCrumb, Page.WEBHOOKS)
    pageEntry("webhooks-policy", tr("서버 웹훅 정책"),
        listOf("webhook policy", "server webhook", "allowlist", "origins", "웹훅 정책", "허용 주소"),
        webhooksCrumb, Page.WEBHOOKS, adminOnly = true, demoHidden = true)

    pageEntry("ai-chat", tr("AI에 물어보기"),
        listOf("ai", "chat", "question", "ask ai", "AI", "대화", "질문"),
        aiCrumb, Page.AI, demoHidden = true)
    pageEntry("ai-actions", tr("맞춤 작업"),
        listOf("ai actions", "custom actions", "action", "prompt", "instructions", "맞춤 작업", "작업", "지시문"),
        aiCrumb, Page.AI, demoHidden = true)
    pageEntry("ai-history", tr("대화 기록"),
        listOf("history", "chat history", "conversation", "기록", "대화"),
        aiCrumb, Page.AI, demoHidden = true)

    pageEntry("admin-users", tr("사용자 관리"),
        listOf("user", "users", "invite", "admin", "role", "manage users", "add user", "new user", "create user",
            "사용자", "초대", "권한", "관리자"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-invites", tr("초대"),
        listOf("invite", "invitation", "signup link", "초대", "가입 링크"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-events", tr("보안 기록"),
        listOf("log", "activity", "auth events", "history", "login history", "audit", "보안 기록", "로그", "기록"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-policy", tr("서버 설정"),
        listOf("server", "tls", "insecure", "private ip", "port", "mail server", "ssl", "policy", "app name",
            "서버 설정", "정책", "앱 이름", "보안"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-oidc", tr("통합 로그인"),
        listOf("sso", "oidc", "single sign on", "single sign-on", "oauth", "provider", "identity provider",
            "openid connect", "통합 로그인", "제공업체"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-oauth", tr("메일 계정 로그인"),
        listOf("google", "gmail", "workspace", "microsoft", "outlook", "hotmail", "365", "oauth", "azure",
            "entra", "client id", "tenant", "mail sign-in", "메일 계정 로그인", "이메일 제공업체"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-smtp", tr("시스템 메일"),
        listOf("system email", "smtp", "admin email", "invite email", "outgoing email", "시스템 메일", "초대 메일"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-ai", tr("AI 제공업체"),
        listOf("ai", "provider", "openai", "ollama", "llm", "model", "AI 제공업체", "모델"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-backup", tr("백업 및 복원"),
        listOf("backup", "restore", "export", "import", "migrate", "move server", "transfer",
            "download settings", "백업", "복원", "내보내기", "가져오기"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)
    pageEntry("admin-about", tr("앱 정보"),
        listOf("about", "version", "license", "source code", "sponsor", "앱 정보", "버전", "라이선스", "소스", "후원"),
        adminCrumb, Page.ADMIN, adminOnly = true, demoHidden = true)

    pageEntry("diagnostics-report", tr("진단 보고서"),
        listOf("diagnostic", "diagnostics", "report", "troubleshoot", "redact", "privacy",
            "진단", "보고서", "저장", "복사", "개인정보"),
        diagnosticsCrumb, Page.DIAGNOSTICS, demoHidden = true)

    return result
}
