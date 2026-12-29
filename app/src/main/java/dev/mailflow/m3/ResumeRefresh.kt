package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

// Mirror utils/resumeRefresh.js. Use monotonic time so setting the clock never
// postpones a refresh. A new session starts with Mailbox.load(), not a resume.
internal class ResumeClock {
    private var hidden: Long? = null
    private var last: Long? = null

    fun stop(now: Long) {
        if (hidden == null) hidden = now
    }

    fun due(now: Long, reconnected: Boolean = false): Boolean {
        val away = hidden?.let { now - it } ?: 0L
        hidden = null
        if (!reconnected && away < 3000L) return false
        if (last?.let { now - it < 1000L } == true) return false
        last = now
        return true
    }
}

private val resumeDelays = longArrayOf(2000L, 5000L, 15000L, 30000L, 30000L, 60000L)

// Each attempt belongs to the visible, unlocked session. Counts are the server
// acknowledgement for a burst of list, folder and count refreshes.
internal suspend fun resumeUntilOnline(
    timeout: Long = 20_000L,
    pause: suspend (Long) -> Unit = { delay(it) },
    refresh: suspend () -> Unit
) {
    var attempt = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            if (withTimeoutOrNull(timeout) { refresh(); true } == true) return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Authentication, lock and policy failures need user action, not a network retry.
            if (e is ApiError && e.status in 400..499 && e.status !in setOf(408, 429)) return
        }
        pause(resumeDelays[attempt])
        attempt = (attempt + 1).coerceAtMost(resumeDelays.lastIndex)
    }
}
