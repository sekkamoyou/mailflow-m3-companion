package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class M3NoticePriorityStatus { IDLE, LOADING, READY, SAVING, SAVED, LOAD_ERROR, SAVE_ERROR }

// Only the categories changed since the last saved base are sent, matching
// PushPrioritiesSection's partial PATCH and its retry-on-error behaviour.
internal fun m3NoticePriorityChanges(
    base: Map<String, String>,
    draft: Map<String, String>
): Map<String, String> = pushPriorityCategories.mapNotNull { category ->
    val value = draft[category]
    if (value != null && value in pushPriorityValues && base[category] != value) {
        category to value
    } else null
}.toMap()

internal fun m3NoticePriorityEditable(
    status: M3NoticePriorityStatus,
    demo: Boolean = false
): Boolean = !demo && status in setOf(
    M3NoticePriorityStatus.READY,
    M3NoticePriorityStatus.SAVED,
    M3NoticePriorityStatus.SAVE_ERROR
)

internal fun m3NoticePrioritySelect(
    base: Map<String, String>,
    draft: Map<String, String>,
    category: String,
    priority: String,
    status: M3NoticePriorityStatus,
    demo: Boolean = false
): Map<String, String>? {
    if (!m3NoticePriorityEditable(status, demo)) return null
    if (category !in pushPriorityCategories || priority !in pushPriorityValues) return null
    return draft + (category to priority)
}

internal data class M3NoticePriorityLoaded(
    val priorities: Map<String, String>,
    val categorizationEnabled: Boolean?
)

internal fun m3NoticePriorityRead(preferences: JSONObject): M3NoticePriorityLoaded {
    val priorities = normalizedPushPriorities(preferences.optJSONObject("pushPriorities"))
    val categorization = when (val value = preferences.opt("categorizationEnabled")) {
        is Boolean -> value
        else -> null
    }
    return M3NoticePriorityLoaded(priorities, categorization)
}

internal fun m3NoticeLiveEnabled(permitted: Boolean, owner: String?, storedOwner: String?): Boolean =
    permitted && owner != null && storedOwner == owner

internal fun m3NoticeLiveStatus(
    demo: Boolean,
    permitted: Boolean,
    enabled: Boolean,
    connection: String
): String = when {
    demo -> tr("실시간 알림은 서버에 로그인한 뒤 사용할 수 있습니다.")
    !permitted -> tr("알림 권한이 꺼져 있습니다. 시스템 설정에서 MailFlow 알림을 허용하세요.")
    enabled -> connection.ifBlank { tr("메일 서버에 연결하는 중") }
    connection.isNotBlank() -> connection
    else -> tr("앱이 닫혀 있어도 새 메일을 받습니다. 서버에 연결하는 동안 상태 알림이 표시되며 배터리 사용량이 늘 수 있습니다.")
}

internal fun m3NoticeLiveError(connection: String, startError: String): Boolean =
    startError.isNotBlank() || connection in setOf(
        tr("기기 설정에서 알림 권한을 확인하세요."),
        tr("앱을 다시 열어 알림을 연결하세요."),
        tr("알림을 연결할 수 없습니다.")
    )

internal fun m3NoticeShowPrefsError(hasPending: Boolean, updating: Boolean, demo: Boolean): Boolean =
    !demo && hasPending && !updating

// Loads push priorities from GET /auth/preferences like PushPrioritiesSection, keeps
// unsaved edits across save failures, and ignores stale responses after a newer request
// or after the screen closes.
internal class M3NoticePriorityController(
    private val api: MailApi,
    private val scope: CoroutineScope,
    serverPrefs: JSONObject = JSONObject(),
    private val onSaved: () -> Unit = {},
    private val onError: (Throwable) -> Unit = {},
    private val onLoaded: (JSONObject) -> Unit = {}
) {
    var base by mutableStateOf(normalizedPushPriorities(serverPrefs.optJSONObject("pushPriorities")))
        private set
    var draft by mutableStateOf(base)
        private set
    var status by mutableStateOf(
        if (api.demo) M3NoticePriorityStatus.READY else M3NoticePriorityStatus.IDLE
    )
        private set
    var categorizationEnabled by mutableStateOf(serverPrefs.optBoolean("categorizationEnabled", false))
        private set

    private var generation = 0L
    private var closed = false

    val isDemo: Boolean get() = api.demo
    val isLoading: Boolean get() = status == M3NoticePriorityStatus.IDLE ||
        status == M3NoticePriorityStatus.LOADING
    val isSaving: Boolean get() = status == M3NoticePriorityStatus.SAVING

    fun changes(): Map<String, String> = m3NoticePriorityChanges(base, draft)
    val hasChanges: Boolean get() = changes().isNotEmpty()

    fun onServerPrefs(preferences: JSONObject) {
        if (closed) return
        val loaded = m3NoticePriorityRead(preferences)
        loaded.categorizationEnabled?.let { categorizationEnabled = it }
        if (status == M3NoticePriorityStatus.LOADING || status == M3NoticePriorityStatus.SAVING ||
            status == M3NoticePriorityStatus.LOAD_ERROR || hasChanges
        ) return
        base = loaded.priorities
        draft = loaded.priorities
    }

    fun load(): Boolean {
        if (closed || api.demo || status == M3NoticePriorityStatus.SAVING) return false
        val epoch = ++generation
        status = M3NoticePriorityStatus.LOADING
        scope.launch {
            val response: Any? = try {
                api.request("GET", "/auth/preferences")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (closed || epoch != generation) return@launch
            val preferences = response as? JSONObject
            if (preferences == null) {
                status = M3NoticePriorityStatus.LOAD_ERROR
                return@launch
            }
            val loaded = m3NoticePriorityRead(preferences)
            base = loaded.priorities
            draft = loaded.priorities
            loaded.categorizationEnabled?.let { categorizationEnabled = it }
            status = M3NoticePriorityStatus.READY
            runCatching { onLoaded(preferences) }
        }
        return true
    }

    fun select(category: String, priority: String): Boolean {
        if (closed) return false
        val next = m3NoticePrioritySelect(
            base, draft, category, priority, status, api.demo
        ) ?: return false
        draft = next
        status = M3NoticePriorityStatus.READY
        return true
    }

    fun save(): Boolean {
        val pending = changes()
        if (closed || api.demo || pending.isEmpty()) return false
        if (status !in setOf(
                M3NoticePriorityStatus.READY,
                M3NoticePriorityStatus.SAVED,
                M3NoticePriorityStatus.SAVE_ERROR
            )
        ) return false
        val epoch = ++generation
        status = M3NoticePriorityStatus.SAVING
        scope.launch {
            val failure: Throwable? = try {
                val payload = JSONObject().apply {
                    pending.forEach { (category, priority) -> put(category, priority) }
                }
                api.request("PATCH", "/auth/preferences", json("pushPriorities" to payload))
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (closed || epoch != generation) return@launch
            if (failure != null) {
                status = M3NoticePriorityStatus.SAVE_ERROR
                runCatching { onError(failure) }
                return@launch
            }
            base = base + pending
            draft = base
            status = M3NoticePriorityStatus.SAVED
            runCatching { onSaved() }
        }
        return true
    }

    fun close() {
        closed = true
        generation++
    }
}
