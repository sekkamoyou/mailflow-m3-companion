package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

internal fun spamThresholds(spam: Int, move: Int): JSONObject {
    require(spam in 50..99 && move in 70..99) { tr("스팸 판정 기준을 확인하세요.") }
    return json("spamThreshold" to spam / 100.0, "autoMoveThreshold" to move / 100.0)
}

internal fun spamAccountUpdate(account: JSONObject, enabled: Boolean, trusted: String): JSONObject =
    trustedAuthservUpdate(account, enabled, trusted)

@Composable
fun SpamScreen(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    val initialEntry = LocalSettingsEntry.current
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var blocklist by rememberSaveable { mutableStateOf(initialEntry == "spam-blocked") }
    var account by remember { mutableStateOf<JSONObject?>(null) }
    var model by rememberSaveable { mutableStateOf(initialEntry == "spam-learning") }
    var audit by remember { mutableStateOf<List<JSONObject>?>(null) }
    val admin = mail.user.optBoolean("isAdmin")
    suspend fun load() {
        status = mail.api.request("GET", "/spam/status") as JSONObject
        audit = null
    }
    LaunchedEffect(mail) { work.attempt { load() } }
    if (blocklist) {
        BlocklistScreen(mail) { blocklist = false }
        return
    }
    if (model) {
        SpamModelSettings(mail) {
            model = false
            work.run { load() }
        }
        return
    }
    account?.let { selected ->
        SpamAccountScreen(mail, selected) {
            account = null
            work.run { load() }
        }
        return
    }
    RulePanel(tr("스팸 관리"), work, back, actions = {
        IconButton({ work.run { load() } }, enabled = !work.busy) { Icon(Icons.Outlined.Refresh, tr("새로고침")) }
    }) {
        DirectoryAction(tr("차단한 주소"), Icons.Outlined.Block, !work.busy, tr("새 메일을 자동으로 휴지통으로 이동")) {
            blocklist = true
        }
        val info = status ?: return@RulePanel
        val master = info.optBoolean("masterEnabled")
        DirectorySwitch(tr("스팸 필터 사용"), master, !work.busy) { checked ->
            work.run {
                mail.api.request("POST", "/spam/enable", json("enabled" to checked))
                load()
            }
        }
        RuleNote(if (master) tr("스팸 필터가 켜진 계정에만 적용됩니다.") else tr("계정별 설정을 유지하고 모든 계정의 스팸 필터를 중지합니다."))
        if (mail.accounts.isNotEmpty()) DirectorySection(tr("계정별 스팸 필터"))
        mail.accounts.forEach { entry ->
            DirectoryAction(entry.str("email_address"), Icons.Outlined.Mail, !work.busy && !mail.api.demo,
                if (entry.optBoolean("antispam_enabled")) tr("사용 중") else tr("사용 안 함")) { account = entry }
        }
        if (mail.api.demo) RuleNote(tr("계정 설정과 학습 데이터 삭제는 실제 서버에 로그인한 뒤 사용할 수 있습니다."))
        HorizontalDivider()
        DirectorySection(tr("학습 현황"))
        val maturity = when (info.str("maturity")) {
            "mature" -> tr("학습 완료")
            "fresh" -> tr("초기 학습")
            else -> tr("학습 데이터 부족")
        }
        Text(tr("{1}건 · {2}", info.optInt("trainingRecords"), maturity), style = MaterialTheme.typography.titleLarge)
        RuleNote(listOf(
            tr("모델 버전 {1}", info.str("modelVersion").ifBlank { tr("없음") }),
            tr("마지막 학습 {1}", messageDate(info.str("lastTrainedAt"), true).ifBlank { tr("없음") }),
            tr("학습 영향 감소 기준 {1}일", info.optInt("decayThresholdDays", 90))
        ).joinToString("\n"))
        RuleNote(tr("작동 방식: 사용자가 직접 '스팸으로 표시' 또는 '스팸 아님'을 선택하면 모델이 학습됩니다. 자동 분류된 메시지는 다시 학습되지 않습니다. 규칙 기반 차단은 항상 작동하며, 학습 데이터가 50건 이상 쌓이면 머신러닝 모델이 함께 적용됩니다."))
        DirectoryAction(tr("학습 및 판정 기준"), Icons.Outlined.Tune, !work.busy) { model = true }
        if (admin && !mail.api.demo) {
            DirectoryAction(tr("모든 사용자 모델 다시 학습"), Icons.Outlined.Sync, !work.busy) {
                work.ask(tr("서버 전체를 다시 학습할까요?"), tr("모든 사용자의 학습 기록으로 스팸 모델을 다시 만듭니다."), tr("학습 시작")) {
                    try {
                        val result = mail.api.request("POST", "/spam/retrain-now") as JSONObject
                        load()
                        mail.show(tr("재학습 완료 — 사용자 {1}명 처리됨", result.optInt("usersProcessed")))
                    } catch (e: CancellationException) { throw e }
                    catch (e: ApiError) {
                        if (e.status == 409 || e.details.str("error") == "retrain_in_progress") {
                            mail.show(tr("재학습이 이미 진행 중입니다. 잠시 후 자동으로 완료됩니다."))
                        } else throw e
                    }
                }
            }
        }
        if (!mail.api.demo) {
            DirectoryAction(tr("내 학습 데이터 삭제 내역"), Icons.Outlined.History, !work.busy) {
                if (audit == null) work.run { audit = (mail.api.request("GET", "/spam/deletions") as JSONArray).objects() }
                else audit = null
            }
            audit?.let { events ->
                if (events.isEmpty()) RuleNote(tr("삭제 내역이 없습니다."))
                events.forEach { event ->
                    val who = if (event.str("scope") == "all") tr("모든 계정") else
                        mail.ruleAccounts(false)[event.str("account_id")] ?: tr("삭제된 계정")
                    Text(tr("{1} · {2}건", who, event.optInt("records_deleted")))
                    RuleNote(messageDate(event.str("requested_at"), true))
                }
            }
            TextButton({
                work.ask(tr("모든 학습 데이터를 삭제할까요?"),
                    tr("내 모든 계정의 스팸 학습 기록과 모델이 영구 삭제됩니다. 메일은 유지됩니다."), tr("영구 삭제")) {
                    val result = mail.api.request("POST", "/spam/reset-training-all", json("confirm" to true)) as JSONObject
                    load()
                    mail.show(tr("학습 기록 {1}건을 삭제했습니다.", result.optInt("deletedTrainingRecords")))
                }
            }, enabled = !work.busy) { Text(tr("내 모든 학습 데이터 삭제"), color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun SpamAccountScreen(mail: Mailbox, account: JSONObject, close: () -> Unit) {
    val work = rememberRuleWork(mail)
    var enabled by remember { mutableStateOf(account.optBoolean("antispam_enabled")) }
    var trusted by remember { mutableStateOf(account.str("trusted_authserv_id")) }
    var detected by remember { mutableStateOf<JSONObject?>(null) }
    val admin = mail.user.optBoolean("isAdmin")
    val dirty = account.optBoolean("antispam_enabled") != enabled || enabled && trusted.trim() != account.str("trusted_authserv_id")
    val path = "/accounts/${encode(account.id)}"
    val email = account.str("email_address")
    LaunchedEffect(enabled, admin) {
        if (!admin) return@LaunchedEffect
        if (!enabled) {
            detected = null
            return@LaunchedEffect
        }
        try {
            detected = mail.api.request("GET", "/spam/authserv-ids?accountId=${encode(account.id)}") as JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The manual lookup button below reports failures; the hint simply stays hidden here.
        }
    }
    RulePanel(tr("계정별 스팸 필터"), work, close, dirty, actions = {
        TextButton({
            work.ask(tr("스팸 설정을 변경할까요?"), tr("{1} 계정에 적용됩니다. 인증 서버 ID는 메일 제공자가 확인한 값만 사용하세요.", email), tr("저장")) {
                mail.api.request("PUT", path, spamAccountUpdate(account, enabled, trusted))
                mail.load()
                close()
            }
        }, enabled = dirty && !work.busy) { Text(tr("저장")) }
    }) {
        DirectorySwitch(email, enabled, !work.busy) { enabled = it }
        if (enabled) {
            DirectoryField(tr("신뢰할 인증 서버 ID (선택)"), trusted, !work.busy) { trusted = it }
            RuleNote(tr("Authentication-Results 헤더에서 이 서버가 작성한 결과만 신뢰합니다. 확인하지 못했다면 비워 두세요."))
            if (admin) {
                TextButton({
                    work.run {
                        detected = mail.api.request("GET", "/spam/authserv-ids?accountId=${encode(account.id)}") as JSONObject
                    }
                }, enabled = !work.busy) { Text(tr("최근 메일에서 인증 서버 찾기")) }
                detected?.let { found ->
                    val values = found.optJSONArray("detected")?.objects().orEmpty()
                    RuleNote(if (values.isEmpty()) tr("확인한 서버가 없습니다.")
                        else tr("발신자가 헤더를 위조할 수 있습니다. 관측 횟수만으로 신뢰하지 마세요."))
                    values.forEach { entry ->
                        OutlinedButton({ trusted = entry.id }, enabled = !work.busy) {
                            Text("${entry.id} · ${entry.optInt("count")}/${found.optInt("analyzed")}")
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        TextButton({
            work.ask(tr("이 계정의 학습 기록을 삭제할까요?"),
                tr("{1} 계정의 학습 기록과 내 모든 계정이 공유하는 모델이 영구 삭제됩니다. 다른 계정의 학습 기록은 유지됩니다.", email), tr("영구 삭제")) {
                mail.api.request("POST", "$path/spam/reset-training", json("confirm" to true))
                close()
                mail.show(tr("학습 기록을 삭제했습니다."))
            }
        }, enabled = !work.busy && !dirty) { Text(tr("이 계정의 학습 기록 삭제"), color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SpamModelSettings(mail: Mailbox, back: () -> Unit) {
    val work = rememberRuleWork(mail)
    var initialDays by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("") }
    var limits by remember { mutableStateOf<JSONObject?>(null) }
    var spam by remember { mutableIntStateOf(85) }
    var move by remember { mutableIntStateOf(95) }
    val admin = mail.user.optBoolean("isAdmin")
    val thresholdsDirty = limits?.let {
        spam != (it.optDouble("spamThreshold") * 100).roundToInt() ||
            move != (it.optDouble("autoMoveThreshold") * 100).roundToInt()
    } ?: false
    LaunchedEffect(mail) {
        work.attempt {
            val value = mail.api.request("GET", "/spam/decay-threshold") as JSONObject
            days = value.str("decayThresholdDays")
            initialDays = days
            val result = mail.api.request("GET", "/spam/thresholds") as JSONObject
            spam = (result.getDouble("spamThreshold") * 100).roundToInt()
            move = (result.getDouble("autoMoveThreshold") * 100).roundToInt()
            limits = result
        }
    }
    RulePanel(tr("학습 및 판정 기준"), work, back, dirty = days != initialDays || thresholdsDirty) {
        if (initialDays.isNotEmpty()) {
            DirectorySection(tr("학습 기록"))
            RuleNote(tr("이 기간이 지난 기록은 모델에 미치는 영향이 줄어듭니다."))
            DirectoryField(tr("영향 감소 기준 (7~365일)"), days, !work.busy, keyboard = KeyboardType.Number) { days = it }
            FilledTonalButton({
                work.run {
                    val number = days.toIntOrNull()
                    require(number != null && number in 7..365) { tr("7~365 사이의 정수를 입력하세요.") }
                    mail.api.request("PATCH", "/spam/decay-threshold", json("decayThresholdDays" to number))
                    initialDays = days
                    mail.show(tr("기간을 저장했습니다."))
                }
            }, enabled = !work.busy && days != initialDays) { Text(tr("기간 저장")) }
        }
        if (limits != null) {
            HorizontalDivider()
            DirectorySection(tr("스팸 판정 기준"))
            RuleNote(if (admin) tr("기준이 낮을수록 더 많은 메일이 스팸으로 판정됩니다.") else tr("판정 기준은 관리자만 변경할 수 있습니다."))
            Text(tr("스팸 판정 · {1}%", spam))
            Slider(value = spam.toFloat(), onValueChange = { spam = it.roundToInt() },
                enabled = admin && !work.busy, valueRange = 50f..99f, steps = 48,
                modifier = Modifier.semantics { contentDescription = tr("스팸 판정 기준") })
            Text(tr("스팸함으로 자동 이동 · {1}%", move))
            Slider(value = move.toFloat(), onValueChange = { move = it.roundToInt() },
                enabled = admin && !work.busy, valueRange = 70f..99f, steps = 28,
                modifier = Modifier.semantics { contentDescription = tr("스팸 자동 이동 기준") })
            if (admin) FilledTonalButton({
                work.ask(tr("판정 기준을 변경할까요?"), tr("스팸 판정 {1}%, 자동 이동 {2}%로 설정합니다.", spam, move), tr("저장")) {
                    limits = mail.api.request("PATCH", "/spam/thresholds", spamThresholds(spam, move)) as JSONObject
                    mail.show(tr("판정 기준을 저장했습니다."))
                }
            }, enabled = !work.busy && thresholdsDirty) { Text(tr("판정 기준 저장")) }
        }
    }
}

@Composable
fun SpamExplanation(mail: Mailbox, id: String, close: () -> Unit) {
    val work = rememberRuleWork(mail)
    var details by remember(id) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(id) {
        work.attempt { details = mail.api.request("GET", "/spam/explain?messageId=${encode(id)}") as JSONObject }
    }
    AlertDialog(
        onDismissRequest = close, title = { Text(tr("스팸 판정 이유")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (work.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (work.error.isNotBlank()) Text(work.error, color = MaterialTheme.colorScheme.error)
                details?.let { data ->
                    val verdict = spamVerdictText(data.str("verdict"))
                    val confidence = data.optDouble("mlProbability", data.optDouble("confidence", Double.NaN))
                    Text(verdict + if (confidence.isFinite()) " · ${(confidence * 100).roundToInt()}%" else "")
                    Text(if (data.str("method") == "blended") tr("규칙 및 학습 모델") else tr("규칙 기반"))
                    if (!data.optBoolean("replayed")) RuleNote(tr("현재 메일 내용으로 다시 계산한 값입니다."))
                    val rules = data.optJSONArray("rulesFired")?.objects().orEmpty()
                    DirectorySection(tr("일치한 규칙"))
                    if (rules.isEmpty()) RuleNote(tr("일치하는 규칙이 없습니다."))
                    rules.forEach {
                        val weight = it.optDouble("weight", 0.0)
                        val sign = if (weight > 0) "+" else ""
                        Text("✓ ${it.str("name")}  $sign${String.format(Locale.US, "%.1f", weight)}")
                    }
                    val tokens = data.optJSONArray("mlTopTokens")?.objects().orEmpty()
                    DirectorySection(tr("영향을 준 단어"))
                    if (tokens.isEmpty()) RuleNote(tr("ML 토큰 없음"))
                    tokens.forEach {
                        val contribution = it.optDouble("contribution", 0.0)
                        val sign = if (contribution > 0) "+" else ""
                        Text("“${it.str("token")}”  $sign${String.format(Locale.US, "%.2f", contribution)}")
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}

internal fun spamVerdictText(verdict: String): String = when (verdict) {
    "spam" -> tr("스팸")
    "ham" -> tr("정상 메일")
    "unsure", "uncertain" -> tr("불확실")
    "suspect", "suspicious" -> tr("스팸 의심")
    else -> verdict.ifBlank { tr("판정 기록 없음") }
}

internal fun isAutoSpamMessage(row: JSONObject): Boolean =
    row.str("spam_verdict") == "spam" && row.str("spam_user_override").isBlank()

internal fun spamScorePercent(row: JSONObject): Int? {
    if (!row.has("spam_score_ml") || row.isNull("spam_score_ml")) return null
    val score = runCatching { row.getDouble("spam_score_ml") }.getOrNull() ?: return null
    if (!score.isFinite()) return null
    return (score * 100).roundToInt()
}

/** Reusable automatic-spam badge. Call from MessageRow subject row and MessageContent sender card. */
@Composable
fun SpamAutoBadge(message: JSONObject, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    if (isAutoSpamMessage(message)) {
        val percent = spamScorePercent(message)
        val label = tr("스팸 인덱스") + if (percent != null) " $percent%" else ""
        val description = tr("스팸으로 자동 분류됨 - 자세한 내용을 보려면 클릭하세요.")
        val badge: @Composable () -> Unit = {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Outlined.Report, null, Modifier.size(14.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
        val semantics = modifier.semantics { contentDescription = description }
        if (onClick != null) {
            Surface(onClick = onClick, modifier = semantics, shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer) { badge() }
        } else {
            Surface(modifier = semantics, shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer) { badge() }
        }
    }
}
