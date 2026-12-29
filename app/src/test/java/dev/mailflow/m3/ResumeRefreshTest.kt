package dev.mailflow.m3

import java.io.IOException
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResumeRefreshTest {
    @Test fun shortHidesAndReconnectBurstsCoalesce() {
        val clock = ResumeClock()
        assertFalse(clock.due(500))
        clock.stop(600)
        assertFalse(clock.due(3599))
        clock.stop(4000)
        clock.stop(4800)
        assertTrue(clock.due(7000))
        assertFalse(clock.due(7999, reconnected = true))
        assertTrue(clock.due(8000, reconnected = true))
        assertFalse(clock.due(12000))
    }

    @Test fun resumeTimeoutAndOfflineFailuresRetryUntilTheFirstGoodCount() = runBlocking {
        val waits = mutableListOf<Long>()
        var calls = 0
        resumeUntilOnline(timeout = 50, pause = { waits.add(it) }) {
            calls++
            when (calls) {
                1 -> awaitCancellation()
                2 -> throw ApiError(503, JSONObject())
                in 3..7 -> throw IOException()
            }
        }
        assertEquals(8, calls)
        assertEquals(listOf(2000L, 5000L, 15000L, 30000L, 30000L, 60000L, 60000L), waits)
    }

    @Test fun lockedSessionsAndBackgroundCancellationDoNotLoop() = runBlocking {
        for (status in listOf(401, 403, 423)) {
            resumeUntilOnline(pause = { fail("Unexpected retry") }) { throw ApiError(status, JSONObject()) }
        }
        val started = CompletableDeferred<Unit>()
        var attempts = 0
        val job = launch {
            resumeUntilOnline(pause = { fail("Unexpected retry") }) {
                attempts++
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(1, attempts)
    }
}
