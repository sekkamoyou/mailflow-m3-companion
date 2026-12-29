package dev.mailflow.m3

import java.io.OutputStream
import java.net.URLDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteImagePrivacyTest {
    private val sender = "sender@example.org"
    private val messageId = "m-0"

    private fun imagePrefs(
        blocked: Boolean = true,
        addresses: List<String> = emptyList(),
        domains: List<String> = emptyList()
    ) = json(
        "pageSize" to "25", "showMessagePreviews" to false, "scrollMode" to "infinite",
        "conversationMode" to "off", "aiActions" to JSONArray(),
        "blockRemoteImages" to blocked,
        "imageWhitelist" to json(
            "addresses" to JSONArray(addresses), "domains" to JSONArray(domains)
        )
    )

    private fun bodyJson(blocked: Boolean) = if (blocked) json(
        "html" to "<p>hello</p>",
        "text" to "hello",
        "snippet" to "hello",
        "attachments" to JSONArray(),
        "hasBlockedRemoteImages" to true,
        "remoteImagesBlocked" to true,
        "remoteImagesProxied" to false,
        "trackersBlocked" to 0
    ) else json(
        "html" to "<p>hello</p><img src=\"/api/mail/messages/$messageId/image?u=https%3A%2F%2Fexample.org%2Fa.png\">",
        "text" to "hello",
        "snippet" to "hello",
        "attachments" to JSONArray(),
        "hasBlockedRemoteImages" to false,
        "remoteImagesBlocked" to false,
        "remoteImagesProxied" to true,
        "trackersBlocked" to 0
    )

    private inner class FakeApi(
        initialPrefs: JSONObject,
        private val bodyGate: CompletableDeferred<Unit>? = null
    ) : MailApi {
        override val demo = false
        var serverPrefs: JSONObject = JSONObject(initialPrefs.toString())
            private set
        val bodyPaths = mutableListOf<String>()
        val bodyCalls get() = bodyPaths.size
        private val accounts = JSONArray().put(
            json("id" to "a", "name" to "Account a", "email_address" to "a@example.org", "enabled" to true)
        )

        fun replacePrefs(next: JSONObject) {
            serverPrefs = JSONObject(next.toString())
        }

        private fun params(path: String): Map<String, String> =
            path.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                    URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }

        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any {
            val route = path.substringBefore('?')
            val query = params(path)
            return when {
                route == "/auth/registration-status" -> json("displayName" to "MailFlow")
                route == "/accounts" && method == "GET" -> JSONArray(accounts.toString())
                route == "/accounts/a/folders" && method == "GET" -> JSONArray()
                route == "/auth/preferences" && method == "GET" -> JSONObject(serverPrefs.toString())
                route == "/auth/preferences" && method == "PATCH" -> {
                    if (body != null) body.keys().forEach { key ->
                        serverPrefs.put(key, cloneValue(body.opt(key)))
                    }
                    JSONObject(serverPrefs.toString())
                }
                route == "/auth/preferences/whitelist-add" && method == "POST" -> {
                    val type = body?.str("type").orEmpty()
                    val value = body?.str("value").orEmpty().trim().lowercase()
                    val key = if (type == "address") "addresses" else "domains"
                    val whitelist = serverPrefs.optJSONObject("imageWhitelist")?.let {
                        JSONObject(it.toString())
                    } ?: json("addresses" to JSONArray(), "domains" to JSONArray())
                    val list = whitelist.optJSONArray(key) ?: JSONArray()
                    val values = (0 until list.length()).mapNotNull { list.optString(it).takeIf(String::isNotBlank) }
                    if (value.isNotBlank() && value !in values) list.put(value)
                    whitelist.put(key, list)
                    serverPrefs.put("imageWhitelist", whitelist)
                    json("ok" to true)
                }
                route == "/mail/unread-counts" -> json(
                    "total" to 0, "byAccount" to JSONObject(), "snapshots" to JSONObject()
                )
                route == "/mail/category-counts" -> json("counts" to JSONObject(), "totals" to JSONObject())
                route == "/tags/messages" -> JSONObject()
                route == "/mail/reply-drafts/indicators" -> json("indicators" to JSONObject())
                route == "/mail/message-metadata" -> json("messages" to JSONArray())
                route == "/mail/thread" -> json("messages" to JSONArray())
                route == "/mail/scheduled" -> json("messages" to JSONArray())
                route == "/mail/sync" || route == "/mail/sync-folder" || route.startsWith("/mail/messages/bulk-") ->
                    json("ok" to true, "ids" to JSONArray())
                route == "/mail/messages" && method == "GET" -> json(
                    "messages" to JSONArray().put(
                        json(
                            "id" to messageId, "account_id" to "a", "folder" to "INBOX",
                            "subject" to "Subject", "from_name" to "Sender", "from_email" to sender,
                            "to_addresses" to JSONArray().put(json("name" to "Me", "email" to "a@example.org")),
                            "date" to "2026-01-02T03:04:05Z", "snippet" to "hello",
                            "is_read" to true, "is_starred" to false, "thread_id" to ""
                        )
                    ), "total" to 1
                )
                route == "/mail/messages/$messageId/body" && method == "GET" -> {
                    bodyPaths.add(path)
                    val remoteImages = query["remoteImages"] == "1"
                    val blocked = !remoteImages && !readerAllowed(serverPrefs, sender)
                    bodyGate?.await()
                    bodyJson(blocked)
                }
                else -> JSONObject()
            }
        }

        override suspend fun download(path: String, output: OutputStream) {
            error("Unexpected download: $path")
        }
    }

    private fun cloneValue(value: Any?): Any? = when (value) {
        is JSONObject -> JSONObject(value.toString())
        is JSONArray -> JSONArray(value.toString())
        else -> value
    }

    private fun user() = json("id" to "user-1", "username" to "user", "isAdmin" to false)
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun policyDeltaClassifiesBlockWhitelistAddRemoveReplaceAndNormalization() {
        val open = imagePrefs(blocked = false)
        val blocked = imagePrefs(blocked = true)
        val blockDelta = remoteImagePolicyDelta(remoteImagePolicy(open), remoteImagePolicy(blocked))
        assertTrue(blockDelta.tightened)
        assertFalse(blockDelta.loosened)
        assertTrue(remoteImagePolicyDelta(remoteImagePolicy(blocked), remoteImagePolicy(open)).loosened)

        val base = imagePrefs(addresses = listOf("a@example.org"), domains = listOf("example.org"))
        val added = imagePrefs(addresses = listOf("a@example.org", "b@example.org"), domains = listOf("example.org"))
        val removed = imagePrefs(addresses = emptyList(), domains = listOf("example.org"))
        val replaced = imagePrefs(addresses = listOf("b@example.org"), domains = listOf("example.org"))
        assertTrue(remoteImagePolicyDelta(remoteImagePolicy(base), remoteImagePolicy(added)).loosened)
        assertTrue(remoteImagePolicyDelta(remoteImagePolicy(base), remoteImagePolicy(removed)).tightened)
        val replaceDelta = remoteImagePolicyDelta(remoteImagePolicy(base), remoteImagePolicy(replaced))
        assertTrue(replaceDelta.tightened && replaceDelta.loosened)

        val normalized = imagePrefs(addresses = listOf(" A@EXAMPLE.ORG "), domains = listOf("EXAMPLE.ORG"))
        val sameDelta = remoteImagePolicyDelta(remoteImagePolicy(base), remoteImagePolicy(normalized))
        assertFalse(sameDelta.changed)
    }

    @Test fun staleBodiesAndProxyAuthorizationFollowCurrentPolicyAndOneTimeGrant() {
        val blocked = bodyJson(true)
        val unblocked = bodyJson(false)
        val allow = imagePrefs(blocked = false)
        val deny = imagePrefs(blocked = true)

        assertTrue(remoteImageBodyStale(blocked, allow, sender, false))
        assertFalse(remoteImageBodyStale(blocked, deny, sender, false))
        assertTrue(remoteImageBodyStale(blocked, deny, sender, true))
        assertTrue(remoteImageBodyStale(unblocked, deny, sender, false))
        assertFalse(remoteImageBodyStale(unblocked, deny, sender, true))
        assertFalse(remoteImageBodyStale(unblocked, allow, sender, false))
        assertFalse(remoteImageBodyStale(json("text" to "plain"), deny, sender, false))

        assertFalse(remoteImageProxyAllowed(deny, sender, false))
        assertTrue(remoteImageProxyAllowed(deny, sender, true))
        assertTrue(remoteImageProxyAllowed(allow, sender, false))
    }

    @Test fun whitelistAddInvalidatesBlockedCacheAndRefreshesActiveReader() = runBlocking {
        val api = FakeApi(imagePrefs(blocked = true))
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        val row = mail.messages.single()
        mail.open(row)
        yield()
        assertTrue(mail.body!!.optBoolean("remoteImagesBlocked"))
        assertTrue(mail.cachedReaderBody(row.id)!!.optBoolean("remoteImagesBlocked"))
        val release = mail.watchReaderBody(row)

        mail.addRemoteImageWhitelist("address", sender)
        yield()

        assertTrue(remoteImageResponseUnblocked(mail.body!!))
        assertTrue(remoteImageResponseUnblocked(mail.cachedReaderBody(row.id)!!))
        assertEquals(1, mail.prefs.optJSONObject("imageWhitelist")!!.getJSONArray("addresses").length())
        assertTrue(api.bodyPaths.last().let { !it.contains("remoteImages=1") })
        release()
        scope.cancel()
    }

    @Test fun externalWhitelistRemovalClearsGrantAndCachedUnblockedReaderBody() = runBlocking {
        val initial = imagePrefs(blocked = true, domains = listOf("other.example"))
        val api = FakeApi(initial)
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        val row = mail.messages.single()
        mail.open(row)
        yield()
        assertTrue(mail.body!!.optBoolean("remoteImagesBlocked"))

        val unblocked = mail.loadRemoteImagesOnce(row)
        yield()
        assertTrue(remoteImageResponseUnblocked(unblocked))
        assertTrue(mail.hasOneTimeRemoteImageGrant(row.id))
        assertEquals(1, api.bodyPaths.count { it.contains("remoteImages=1") })
        assertFalse(mail.cachedReaderBody(row.id)!!.optBoolean("remoteImagesBlocked"))

        val callsBefore = api.bodyCalls
        mail.open(row)
        yield()
        assertEquals(callsBefore, api.bodyCalls)
        assertFalse(mail.body!!.optBoolean("remoteImagesBlocked"))

        api.replacePrefs(imagePrefs(blocked = true))
        mail.reloadPrefs()
        yield()
        yield()

        assertFalse(mail.hasOneTimeRemoteImageGrant(row.id))
        assertTrue(mail.body!!.optBoolean("remoteImagesBlocked"))
        assertTrue(mail.cachedReaderBody(row.id)!!.optBoolean("remoteImagesBlocked"))
        assertEquals(0, api.bodyPaths.drop(callsBefore).count { it.contains("remoteImages=1") })
        scope.cancel()
    }

    @Test fun concurrentBodyRequestsAreCoalesced() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val api = FakeApi(imagePrefs(blocked = false), bodyGate = gate)
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        val row = mail.messages.single()

        val first = async { mail.loadReaderBodyForPolicy(row) }
        val second = async { mail.loadReaderBodyForPolicy(row) }
        yield()
        yield()
        assertEquals(1, api.bodyCalls)

        gate.complete(Unit)
        val a = first.await()
        val b = second.await()
        assertSame(a, b)
        assertEquals(1, api.bodyCalls)
        assertTrue(mail.cachedReaderBody(row.id)!!.optBoolean("remoteImagesProxied"))
        scope.cancel()
    }

    @Test fun inFlightBodyFromOldPolicyIsCanceledAndNeverCached() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val api = FakeApi(imagePrefs(blocked = false), bodyGate = gate)
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        val row = mail.messages.single()

        val pending = async { runCatching { mail.loadReaderBodyForPolicy(row) } }
        yield()
        yield()
        assertEquals(1, api.bodyCalls)

        api.replacePrefs(imagePrefs(blocked = true))
        mail.refreshPrefsFromServer()
        yield()
        gate.complete(Unit)
        val old = pending.await()
        assertTrue(old.isFailure)
        yield()
        assertNull(mail.cachedReaderBody(row.id))

        val fresh = mail.loadReaderBodyForPolicy(row)
        assertTrue(fresh.optBoolean("remoteImagesBlocked"))
        assertTrue(mail.cachedReaderBody(row.id)!!.optBoolean("remoteImagesBlocked"))
        scope.cancel()
    }
}
