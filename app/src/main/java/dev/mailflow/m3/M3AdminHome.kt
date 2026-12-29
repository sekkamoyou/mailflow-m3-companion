package dev.mailflow.m3

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Troubleshoot
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.util.Locale

internal enum class AdminHomeGroup(private val key: String) {
    ADMIN("관리"),
    AI_EXTENSIONS("AI 및 확장"),
    ABOUT("정보");

    val label get() = tr(key)
}

internal enum class AdminRoute(
    val id: String,
    val group: AdminHomeGroup,
    private val titleKey: String,
    private val summaryKey: String,
    val keywords: List<String>,
    val icon: ImageVector
) {
    USERS(
        "users", AdminHomeGroup.ADMIN, "사용자", "계정 추가, 권한, 비밀번호, 2단계 인증",
        listOf("user", "users", "admin", "role", "account", "password", "totp", "2fa", "invite", "사용자", "계정", "권한", "비밀번호", "2단계"),
        Icons.Outlined.Group
    ),
    INVITES(
        "invites", AdminHomeGroup.ADMIN, "초대", "초대 메일과 가입 링크 관리",
        listOf("invite", "invites", "link", "register", "email", "초대", "가입", "링크", "메일"),
        Icons.Outlined.PersonAdd
    ),
    EVENTS(
        "events", AdminHomeGroup.ADMIN, "보안 기록", "로그인 시도와 관리자 작업",
        listOf("security", "log", "activity", "event", "events", "audit", "login", "auth", "보안", "기록", "로그", "이벤트", "로그인", "감사"),
        Icons.Outlined.History
    ),
    POLICY(
        "policy", AdminHomeGroup.ADMIN, "서버 설정", "앱 이름, 로그인 정책, 메일 서버 연결",
        listOf("server", "settings", "policy", "registration", "login", "mfa", "api", "tokens", "tls", "ports", "private", "css", "서버", "설정", "정책", "가입", "로그인", "2단계", "토큰", "메일 서버", "앱 이름"),
        Icons.Outlined.AdminPanelSettings
    ),
    OIDC(
        "oidc", AdminHomeGroup.ADMIN, "통합 로그인", "OpenID Connect 제공업체",
        listOf("sso", "oidc", "openid", "oauth", "provider", "identity", "login", "통합 로그인", "제공업체", "공급자", "로그인"),
        Icons.Outlined.Key
    ),
    OAUTH(
        "oauth", AdminHomeGroup.ADMIN, "메일 계정 로그인", "Google과 Microsoft OAuth 앱",
        listOf("oauth", "google", "gmail", "microsoft", "outlook", "hotmail", "azure", "entra", "mail", "signin", "메일 계정", "구글", "마이크로소프트", "로그인"),
        Icons.Outlined.AccountCircle
    ),
    SMTP(
        "smtp", AdminHomeGroup.ADMIN, "시스템 메일", "초대와 계정 복구에 쓰는 SMTP 서버",
        listOf("smtp", "system email", "email", "mail", "relay", "invite", "시스템 메일", "메일", "서버", "초대"),
        Icons.Outlined.Email
    ),
    BACKUP(
        "backup", AdminHomeGroup.ADMIN, "백업 및 복원", "서버 데이터 내보내기와 복원",
        listOf("backup", "restore", "export", "import", "migrate", "download", "백업", "복원", "내보내기", "가져오기"),
        Icons.Outlined.Backup
    ),
    AI(
        "ai", AdminHomeGroup.AI_EXTENSIONS, "AI 제공업체", "연결, 모델, 기능별 사용 권한",
        listOf("ai", "chatgpt", "openai", "api", "key", "model", "llm", "summarize", "translate", "compose", "AI", "제공업체", "모델", "요약", "번역", "작성"),
        Icons.Outlined.AutoAwesome
    ),
    DIAGNOSTICS(
        "diagnostics", AdminHomeGroup.ABOUT, "진단 보고서", "개인정보를 가린 진단 정보 확인",
        listOf("diagnostics", "report", "log", "troubleshoot", "support", "진단", "보고서", "로그"),
        Icons.Outlined.Troubleshoot
    ),
    ABOUT(
        "about", AdminHomeGroup.ABOUT, "앱 정보", "버전, 라이선스, 소스 코드와 후원",
        listOf("about", "version", "license", "agpl", "source", "code", "sponsor", "kofi", "website", "앱 정보", "버전", "라이선스", "소스", "후원", "웹사이트"),
        Icons.Outlined.Info
    );

    val title get() = tr(titleKey)
    val summary get() = tr(summaryKey)
    val breadcrumb get() = "${group.label} › $title"
}

internal fun matchingAdminRoutes(query: String): List<AdminRoute> {
    val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return emptyList()
    return AdminRoute.entries.filter { route ->
        val haystack = buildString {
            append(route.title).append(' ').append(route.summary).append(' ')
            append(route.group.label).append(' ').append(route.id).append(' ')
            route.keywords.forEach { append(it).append(' ') }
        }.lowercase(Locale.ROOT)
        terms.all { it in haystack }
    }
}

@Composable
internal fun AdminHomeSearchField(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        placeholder = { Text(tr("설정 검색…")) },
        leadingIcon = { Icon(Icons.Outlined.Search, tr("설정 검색")) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton({ onChange("") }) { Icon(Icons.Outlined.Close, tr("지우기")) } }
        } else null,
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
    )
}
