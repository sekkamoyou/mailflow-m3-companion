package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

internal fun settingBool(settings: JSONObject, key: String): Boolean {
    val value = settings.opt(key)
    return value == true || value is String && value.equals("true", ignoreCase = true)
}

// MFA enforcement is meaningless while password sign-in is off and an SSO provider handles
// authentication; the server-side check mirrors this guard (AdminPanel.jsx SSOTab/SecurityTab).
internal fun ssoOnlyMfaLocked(settings: JSONObject, providers: JSONArray?): Boolean =
    settingBool(settings, "internal_auth_disabled") &&
        providers?.objects()?.any { it.optBoolean("enabled") } == true

internal fun mfaDeviceTrustNote(): String = tr(
    "2단계 인증을 다시 요구하기 전까지 인증된 기기를 신뢰할 기간입니다. 2단계 인증이 필수인지와 관계없이 모든 2단계 인증 로그인에 적용됩니다."
)

internal fun adminAppDisplayName(value: String): String {
    val next = value.trim().ifBlank { "MailFlow M3" }
    require(next.codePointCount(0, next.length) <= 60 && next.none { it.code < 32 || it.code == 127 }) {
        tr("제어 문자 없이 60자 이내의 이름을 입력하세요.")
    }
    return next
}

// Never return the full settings object to the server or expose its unrelated credentials.
internal fun loginRatePatch(attempts: String, minutes: String): JSONObject {
    val max = attempts.toIntOrNull()
    val window = minutes.toIntOrNull()
    require(max != null && max in 1..100) { tr("시도 횟수는 1~100회로 설정하세요.") }
    require(window != null && window in 1..1440) { tr("집계 시간은 1~1440분으로 설정하세요.") }
    return json("auth_max_attempts" to max, "auth_window_minutes" to window)
}

@Composable
internal fun AdminPolicy(mail: Mailbox, back: () -> Unit) {
    val api = mail.api
    val actions = rememberAdminActions()
    AdminFrame(tr("서버 설정"), back, actions) {
        AdminLoad(actions, {
            val settings = api.getAdmin("/admin/settings").getJSONObject("settings")
            // A failed provider lookup must block this screen instead of pretending no SSO provider
            // exists and unlocking MFA controls that the SSO-only guard should hide.
            val providers = api.getAdmin("/admin/oidc").optJSONArray("providers") ?: JSONArray()
            json("settings" to settings,
                "mfaLocked" to ssoOnlyMfaLocked(settings, providers),
                "providerEnabled" to providers.objects().any { it.optBoolean("enabled") })
        }) { loaded ->
            val data = loaded.getJSONObject("settings")
            val ready = !actions.busy
            var current by remember { mutableStateOf(data) }
            var mfaLocked by remember { mutableStateOf(loaded.optBoolean("mfaLocked")) }
            val providerEnabled = loaded.optBoolean("providerEnabled")
            fun save(label: String, detail: String, patch: () -> JSONObject) {
                actions.confirm(label, detail) {
                    val changes = patch()
                    api.request("PATCH", "/admin/settings", changes)
                    val result = JSONObject()
                    current.keys().forEach { result.put(it, current.get(it)) }
                    changes.keys().forEach { result.put(it, changes.get(it)) }
                    current = result
                    if (changes.has("internal_auth_disabled")) {
                        mfaLocked = changes.optBoolean("internal_auth_disabled") && providerEnabled
                    }
                    if (changes.has("app_display_name")) mail.applyInstanceName(changes.str("app_display_name"))
                    actions.notice = tr("설정을 저장했습니다.")
                }
            }
            @Composable
            fun policy(key: String, title: String, desc: String, warning: String, inverted: Boolean = false) {
                val checked = settingBool(current, key) != inverted
                AdminSwitch(title, checked, ready, desc) { value ->
                    val action = if (value) tr("사용") else tr("사용 중지")
                    save("$title $action", warning) { json(key to (value != inverted)) }
                }
            }
            AdminHeading(tr("표시 이름"))
            val appName = current.str("app_display_name").ifBlank { "MailFlow M3" }
            var name by remember(appName) { mutableStateOf(appName) }
            AdminField(tr("앱 이름"), name, ready) { name = it }
            Button({
                save(tr("앱 이름 저장"), tr("개인 이름을 설정하지 않은 사용자에게 새 앱 이름이 표시됩니다.")) {
                    json("app_display_name" to adminAppDisplayName(name))
                }
            }, enabled = ready && name.trim() != appName) { Text(tr("이름 저장")) }

            AdminHeading(tr("가입 및 로그인"))
            policy("registration_open", tr("공개 회원가입"), tr("초대장 없이 가입할 수 있습니다."),
                tr("이 서버에 접속하는 모든 사용자의 신규 가입 정책을 변경합니다."))
            policy("internal_auth_disabled", tr("비밀번호 로그인"), tr("끄면 통합 로그인만 사용할 수 있습니다."),
                tr("비밀번호 로그인을 끄면 통합 로그인 계정이 없는 사용자는 로그인할 수 없고 일부 API 토큰이 폐기됩니다. 관리자 계정을 먼저 통합 로그인에 연결하세요."),
                inverted = true)
            policy("api_tokens_enabled", tr("개인 API 토큰"), tr("끄면 기존 토큰도 동작하지 않습니다."),
                tr("이 서버에 등록된 모든 토큰의 사용을 변경합니다. 다시 켜면 유효한 토큰이 활성화됩니다."))

            AdminHeading(tr("로그인 시도 제한"))
            val max = current.optInt("auth_max_attempts", 10)
            val window = current.optInt("auth_window_minutes", 15)
            var attempts by remember(max) { mutableStateOf(max.toString()) }
            var minutes by remember(window) { mutableStateOf(window.toString()) }
            AdminField(tr("최대 시도 횟수 (1~100)"), attempts, ready, KeyboardType.Number) { attempts = it }
            AdminField(tr("집계 시간 (1~1440분)"), minutes, ready, KeyboardType.Number) { minutes = it }
            FilledTonalButton({
                save(tr("시도 제한 저장"), tr("서버 전체의 로그인 시도 제한을 변경합니다.")) { loginRatePatch(attempts, minutes) }
            }, enabled = ready && (attempts.toIntOrNull() != max || minutes.toIntOrNull() != window)) { Text(tr("시도 제한 저장")) }

            AdminHeading(tr("2단계 인증"))
            val required = current.str("mfa_enforcement") == "required"
            val trust = current.str("mfa_device_trust").ifBlank { "30d" }
            var enforce by remember(required) { mutableStateOf(required) }
            var period by remember(trust) { mutableStateOf(trust) }
            if (mfaLocked) {
                AdminNote(tr("비밀번호 로그인이 꺼져 있고 활성화된 통합 로그인 제공자가 있으면 2단계 인증 정책을 적용하지 않습니다. 사용자는 통합 로그인 제공업체가 관리하는 2단계 인증을 사용합니다."))
            } else {
                AdminSwitch(tr("모든 사용자에게 필수"), enforce, ready, tr("다음 로그인 시 인증 앱 또는 복구 이메일을 사용합니다.")) { enforce = it }
                AdminChoice(tr("기기 신뢰 기간"), period,
                    mapOf("never" to tr("신뢰 안 함"), "7d" to tr("7일"), "30d" to tr("30일"), "permanent" to tr("영구")),
                    ready) { period = it }
                AdminNote(mfaDeviceTrustNote())
                FilledTonalButton({
                    save(tr("인증 정책 저장"), tr("필수 인증을 켜면 새 정책을 충족하지 않는 API 토큰이 폐기될 수 있습니다.")) {
                        JSONObject().apply {
                            if (required != enforce) put("mfa_enforcement", if (enforce) "required" else "off")
                            if (trust != period) put("mfa_device_trust", period)
                        }
                    }
                }, enabled = ready && (enforce != required || period != trust)) { Text(tr("인증 정책 저장")) }
            }
            AdminHeading(tr("메일 서버 연결"))
            policy("allow_private_hosts", tr("내부 서버 허용"), tr("사설 IP와 로컬 호스트에 연결할 수 있습니다."),
                tr("사용자가 서버 내부 네트워크에 연결할 수 있는 범위가 달라집니다. 신뢰하는 환경에서만 허용하세요."))
            policy("allow_nonstandard_ports", tr("비표준 포트 허용"), tr("기본 메일 포트 외의 포트를 지정할 수 있습니다."),
                tr("모든 사용자의 메일 서버 연결 정책을 변경합니다."))
            policy("allow_insecure_tls", tr("안전하지 않은 연결 허용"), tr("암호화되지 않은 연결 또는 인증서 검증 생략을 허용합니다."),
                tr("이 정책을 허용하면 사용자의 로그인 정보와 메일이 노출될 수 있습니다."))
            AdminHeading(tr("웹 화면"))
            val original = current.str("custom_css")
            var css by remember(original) { mutableStateOf(original) }
            actions.WatchEdits(name.trim() != appName || attempts.toIntOrNull() != max ||
                minutes.toIntOrNull() != window || enforce != required || period != trust || css != original)
            AdminField(tr("사용자 지정 CSS"), css, ready, minLines = 5) { css = it.take(50000) }
            FilledTonalButton({
                save(tr("CSS 저장"), tr("이 설정은 사용자 CSS를 지원하는 웹 클라이언트에만 적용됩니다. MailFlow M3는 적용하지 않습니다.")) {
                    json("custom_css" to css)
                }
            }, enabled = ready && css != original) { Text(tr("CSS 저장")) }
        }
    }
}
