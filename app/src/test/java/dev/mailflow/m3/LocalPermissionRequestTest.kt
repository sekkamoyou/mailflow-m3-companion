package dev.mailflow.m3

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPermissionRequestTest {
    @Test fun policyAndSignInShareOneDialogAndCanRetryAfterDenial() = runBlocking {
        val access = LocalServerAccess()
        val first = async(start = CoroutineStart.UNDISPATCHED) { access.awaitPermission() }
        assertTrue(access.launchPending)
        access.launched()
        val second = async(start = CoroutineStart.UNDISPATCHED) { access.awaitPermission() }
        assertFalse(access.launchPending)
        access.complete(false)
        assertFalse(first.await())
        assertFalse(second.await())
        assertTrue(access.denied)

        val retry = async(start = CoroutineStart.UNDISPATCHED) { access.awaitPermission() }
        assertTrue(access.launchPending)
        access.launched()
        access.complete(true)
        assertTrue(retry.await())
        assertFalse(access.denied)
    }

    @Test fun changingServerCancelsStaleLookupWithoutLosingAnActiveDialog() = runBlocking {
        val access = LocalServerAccess()
        val stale = async(start = CoroutineStart.UNDISPATCHED) { access.awaitPermission() }
        stale.cancelAndJoin()
        assertFalse(access.launchPending)
        val policy = async(start = CoroutineStart.UNDISPATCHED) { access.awaitPermission() }
        access.launched()
        policy.cancelAndJoin()
        val login = async(start = CoroutineStart.UNDISPATCHED) { access.awaitPermission() }
        assertFalse(access.launchPending)
        access.complete(true)
        assertTrue(login.await())
        assertTrue(policy.isCancelled)
    }
}
