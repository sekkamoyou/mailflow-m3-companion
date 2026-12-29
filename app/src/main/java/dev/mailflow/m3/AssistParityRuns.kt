package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class AiRunState(
    val messageId: String,
    val actionId: String,
    val label: String,
    val status: String,
    val text: String = "",
    val error: String = "",
    val truncated: AiTruncated? = null
) {
    val key: String get() = keyOf(messageId, actionId)
    val loading: Boolean get() = status == "loading"
    val failed: Boolean get() = status == "error"
}

// Runs are keyed by message AND action, live on the mailbox scope, and supersede an earlier run
// of the same action. Closing the message sheet therefore does not drop a summary; dismissing
// its result cancels the HTTP call and removes the saved copy (frontend aiRunRegistry.js).
internal class AssistRunRegistry {
    var states by mutableStateOf<Map<String, AiRunState>>(emptyMap())
        private set

    private val jobs = mutableMapOf<String, Job>()
    private val tokens = mutableMapOf<String, Long>()
    private var nextToken = 0L

    fun state(messageId: String, actionId: String): AiRunState? = states[keyOf(messageId, actionId)]

    fun launch(
        scope: CoroutineScope,
        state: AiRunState,
        work: suspend ((String) -> Unit) -> String,
        onSuccess: (String) -> Unit
    ) {
        if (!scope.isActive) return
        val key = state.key
        tokens.remove(key)
        jobs.remove(key)?.cancel()
        val token = ++nextToken
        tokens[key] = token
        states = states + (key to state)
        val job = scope.launch {
            try {
                val result = work { partial ->
                    if (tokens[key] == token) states = states + (key to state.copy(text = partial))
                }
                if (tokens[key] == token) {
                    if (result.isNotBlank()) {
                        onSuccess(result)
                        cleanup(key, token)
                    } else {
                        tokens.remove(key)
                        jobs.remove(key)
                        states = states + (key to state.copy(
                            status = "error", text = "", error = tr("빈 응답을 받았습니다.")
                        ))
                    }
                }
            } catch (e: CancellationException) {
                cleanup(key, token)
                throw e
            } catch (e: Exception) {
                if (tokens[key] == token) {
                    tokens.remove(key)
                    jobs.remove(key)
                    states = states + (key to state.copy(status = "error", text = "", error = aiErrorMessage(e)))
                }
            }
        }
        jobs[key] = job
        if (job.isCancelled) cleanup(key, token)
    }

    fun cancel(messageId: String, actionId: String) {
        val key = keyOf(messageId, actionId)
        tokens.remove(key)
        jobs.remove(key)?.cancel()
        states = states - key
    }

    fun cancelAll() {
        tokens.clear()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        states = emptyMap()
    }

    private fun cleanup(key: String, token: Long) {
        if (tokens[key] != token) return
        tokens.remove(key)
        jobs.remove(key)
        states = states - key
    }
}

internal fun Mailbox.aiHistoryOwner(): String? =
    if (api.demo) null else (api as? HttpMailApi)?.let { origin ->
        user.str("id").takeIf { it.isNotBlank() }?.let { "${origin}\n$it" }
    }
