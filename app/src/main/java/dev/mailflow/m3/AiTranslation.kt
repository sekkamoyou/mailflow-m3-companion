package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class AiTranslationState(
    private val api: MailApi,
    private val message: JSONObject,
    private val source: JSONObject,
    private val plain: Boolean,
    val task: ToolTask
) {
    private var prepared: PreparedTranslation? = null
    private val language = AppLanguage.locale
    private var savedKey: String? = null
    private var pending: List<String>? = null
    private var pendingKey: String? = null
    private var rendered by mutableStateOf<RenderedTranslation?>(null)
    private var preview by mutableStateOf<RenderedTranslation?>(null)
    var progress by mutableStateOf("")
        private set
    var loaded by mutableStateOf(false)
        private set
    var access by mutableStateOf<JSONObject?>(null)
        private set
    var available by mutableStateOf(false)
        private set
    var permissionsKnown by mutableStateOf(false)
        private set
    var saved by mutableStateOf(false)
        private set
    var retry by mutableStateOf(false)
        private set
    var generating by mutableStateOf(false)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var generationFailed by mutableStateOf(false)
        private set
    var syncFailed by mutableStateOf(false)
        private set
    val translated get() = rendered != null
    val requestable get() = prepared?.segments?.isNotEmpty() == true
    val subject get() = preview?.subject ?: rendered?.subject
    val body get() = preview?.body ?: rendered?.body ?: source

    private suspend fun request(method: String, key: String, payload: JSONObject? = null): JSONObject? =
        (api.request(method, "/mail/messages/${encode(message.id)}/translation?language=${language.toLanguageTag()}&source=$key",
            payload) as JSONObject).optJSONObject("translation")

    private suspend fun accept(key: String, translation: JSONObject) {
        val display = withContext(Dispatchers.Default) {
            val segments = checkedTranslation(translation.getJSONArray("segments"))
            checkNotNull(prepared).render(key, segments).takeIf { translation.getBoolean("translated") }
        }
        savedKey = key
        saved = true
        rendered = display
        preview = null
        pending = null
        pendingKey = null
        retry = false
        syncFailed = false
        generationFailed = false
        loadFailed = false
    }

    fun lookup() {
        if (api.demo || message.id.isBlank() ||
            plain && source.str("html").isNotEmpty() || source.str("html").isEmpty() && source.str("text").isEmpty()) return
        task.run {
            loadFailed = false
            try {
                val model = withContext(Dispatchers.Default) { PreparedTranslation(message.str("subject"), source) }
                if (model.segments.isNotEmpty()) {
                    prepared = model
                    var key = model.fullKey
                    var translation = request("GET", key)
                    if (translation == null && model.legacyKey != null) {
                        key = model.legacyKey
                        translation = request("GET", key)
                    }
                    if (translation != null) accept(key, translation)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadFailed = true
            }
            try {
                access = api.request("GET", "/ai/status") as JSONObject
                available = access?.permitsAi("translate") == true
                permissionsKnown = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadFailed = true
            }
            loaded = true
        }
    }

    fun toggle() = task.run {
        val key = checkNotNull(savedKey)
        try {
            val result = request("PATCH", key, json("translated" to !translated))
            accept(key, checkNotNull(result))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            syncFailed = true
        }
    }

    fun generate() = task.run {
        val model = prepared ?: return@run
        if (!available) {
            generationFailed = permissionsKnown
            return@run
        }
        val result = mutableListOf<String>()
        generationFailed = false
        syncFailed = false
        retry = false
        preview = null
        pending = null
        generating = true
        try {
            val batches = withContext(Dispatchers.Default) { translationBatches(model.segments) }
            for (batch in batches) {
                progress = tr("본문 번역 중 · {1} / {2}", result.size, model.segments.size)
                val cursor = TranslationStreamCursor()
                val partial = mutableListOf<String>()
                val reply = api.chat(translationRequest(batch, language)) { chunk ->
                    val items = streamTranslationItems(chunk, batch, cursor)
                    if (items.isNotEmpty()) {
                        var changed = false
                        for ((index, value) in items) {
                            if (index == partial.size) {
                                partial += value
                                changed = true
                            }
                        }
                        if (changed) preview = model.renderPartial(result + partial)
                    }
                }
                val values = withContext(Dispatchers.Default) { readTranslationReply(reply, batch) }
                result += values
                preview = model.renderPartial(result.toList())
            }
            pending = result.toList()
            pendingKey = model.fullKey
            preview = model.renderPartial(result.toList())
        } catch (e: CancellationException) {
            preview = null
            pending = null
            pendingKey = null
            generationFailed = false
            throw e
        } catch (_: Exception) {
            preview = null
            pending = null
            pendingKey = null
            generationFailed = true
        } finally {
            progress = ""
            generating = false
        }
        if (!generationFailed) save(model)
    }

    private suspend fun save(model: PreparedTranslation) {
        val values = pending ?: return
        val key = pendingKey ?: model.fullKey
        retry = false
        try {
            val result = request("PUT", key, json("segments" to JSONArray(values)))
            accept(key, checkNotNull(result))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            retry = true
            syncFailed = true
        }
    }

    fun retrySave() = task.run {
        if (generating) return@run
        val model = prepared ?: return@run
        save(model)
    }
}

@Composable
internal fun rememberAiTranslation(
    api: MailApi, message: JSONObject, source: JSONObject, plain: Boolean
): AiTranslationState = key(api, message.id, message.str("subject"), source, plain, AppLanguage.code) {
    val task = rememberToolTask()
    val state = remember { AiTranslationState(api, message, source, plain, task) }
    LaunchedEffect(state) { if (api.supportsReaderAi) state.lookup() }
    state
}

@Composable
internal fun AiTranslationControls(state: AiTranslationState) = key(state) {
    var confirm by remember { mutableStateOf(false) }
    val task = state.task
    val show = state.saved || task.busy || state.loadFailed || state.generationFailed ||
        state.syncFailed || state.generating ||
        (state.permissionsKnown && (!state.available || state.requestable))
    if (show) {
        FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.saved) TextButton(state::toggle, enabled = !task.busy && !state.retry) {
                Text(if (state.translated) tr("원문 보기") else tr("번역문 보기"))
            }
            if (state.generating) {
                Text(state.progress, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelMedium)
                TextButton({ task.cancel() }) { Text(tr("중지")) }
            } else if (state.retry) {
                TextButton(state::retrySave, enabled = !task.busy) { Text(tr("번역 저장 다시 시도")) }
            } else if (state.available && state.requestable) {
                TextButton({ confirm = true }, enabled = !task.busy) {
                    Icon(Icons.Outlined.Translate, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (state.saved) tr("다시 번역") else tr("한국어로 번역"))
                }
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
                if (!state.retry) {
                    TextButton(state::toggle, enabled = !task.busy) { Text(tr("다시 시도")) }
                }
            }
            if (state.permissionsKnown && !state.available) {
                Text(tr("새 번역을 요청하려면 AI 연결과 사용 권한을 확인하세요."),
                    Modifier.align(Alignment.CenterVertically),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        ToolProgress(task)
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(tr("메일을 한국어로 번역할까요?")) },
        text = { Text(tr("제목과 이전 대화를 포함한 본문 텍스트가 AI 제공업체에 전달됩니다. 번역 결과와 원문 표시 설정은 MailFlow 서버에 저장됩니다.")) },
        confirmButton = {
            TextButton({ confirm = false; state.generate() }) { Text(if (state.saved) tr("다시 번역") else tr("번역")) }
        },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("취소")) } })
}
