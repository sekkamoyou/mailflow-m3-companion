package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

class CompanionSupportTest {
    private val origin = "https://mail.example.org"

    private class FakeApi(private val handler: (String, String) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return handler(method, path)
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
    }

    @Test fun androidAuthSupportAdvertisesPkceAndClassifiesMissingSupport() = runBlocking {
        val supported = FakeApi { _, _ -> json("pkce" to "S256") }
        assertEquals(AndroidAuthSupport.SUPPORTED, supported.androidAuthSupport(origin))
        assertEquals(listOf("GET /auth/android"), supported.calls)

        val wrongPkce = FakeApi { _, _ -> json("pkce" to "S512") }
        assertEquals(AndroidAuthSupport.UNSUPPORTED, wrongPkce.androidAuthSupport())
        val missingPkce = FakeApi { _, _ -> json() }
        assertEquals(AndroidAuthSupport.UNSUPPORTED, missingPkce.androidAuthSupport())
        val malformed = FakeApi { _, _ -> JSONArray() }
        assertEquals(AndroidAuthSupport.UNSUPPORTED, malformed.androidAuthSupport())
        val missingRoute = FakeApi { _, _ -> throw ApiError(404, JSONObject()) }
        assertEquals(AndroidAuthSupport.UNSUPPORTED, missingRoute.androidAuthSupport(origin))
    }

    @Test fun transientAndCancellationErrorsAreNotReportedAsUnsupported() = runBlocking {
        val serverError = FakeApi { _, _ -> throw ApiError(503, json("error" to "Unavailable")) }
        try {
            serverError.androidAuthSupport(origin)
            fail("transient server error must be preserved")
        } catch (e: ApiError) {
            assertEquals(503, e.status)
        }

        val offline = FakeApi { _, _ -> throw IOException("offline") }
        try {
            offline.androidAuthSupport(origin)
            fail("transient network error must be preserved")
        } catch (e: IOException) {
            assertEquals("offline", e.message)
        }

        val cancelled = FakeApi { _, _ -> throw CancellationException("cancelled") }
        try {
            cancelled.androidAuthSupport(origin)
            fail("cancellation must propagate")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }

    @Test fun supportProbeValidatesStrictOriginBeforeTouchingTheNetwork() = runBlocking {
        val api = FakeApi { _, _ -> json("pkce" to "S256") }
        for (invalid in listOf(
            "$origin/", "$origin/path", "$origin/?x=1", "https://user@mail.example.org",
            "http://mail.example.org", "mail.example.org", ""
        )) {
            val rejected = try {
                api.androidAuthSupport(invalid)
                false
            } catch (_: IllegalArgumentException) { true }
            assertTrue("expected rejection for $invalid", rejected)
        }
        assertTrue(api.calls.isEmpty())
        assertEquals(origin, requireCompanionOrigin(origin))
        assertEquals(AndroidAuthSupport.SUPPORTED, api.androidAuthSupport(origin))
        assertEquals(listOf("GET /auth/android"), api.calls)
    }

    @Test fun browserOAuthMessagesAreActionableAndProvidersAreStrict() {
        assertEquals("google", requireBrowserOAuthProvider("google"))
        assertEquals("microsoft", requireBrowserOAuthProvider("microsoft"))
        for (invalid in listOf("yahoo", "Google", "google/../microsoft", "")) {
            assertThrows(IllegalArgumentException::class.java) { requireBrowserOAuthProvider(invalid) }
        }
        val password = androidPkceUnsupportedMessage(passwordAllowed = true)
        val ssoOnly = androidPkceUnsupportedMessage(passwordAllowed = false)
        assertTrue(password.contains("비밀번호로 로그인"))
        assertTrue(password.contains("Android 연동"))
        assertFalse(password.contains("최신 버전"))
        assertTrue(ssoOnly.contains("비밀번호 로그인이 꺼져"))
        assertTrue(ssoOnly.contains("Android 연동"))
        assertFalse(ssoOnly.contains("비밀번호로 로그인"))
        assertTrue(androidBrowserOAuthUnsupportedMessage("google").contains("Google"))
        assertTrue(androidBrowserOAuthUnsupportedMessage("microsoft").contains("Microsoft"))
        assertTrue(androidBrowserOAuthUnsupportedMessage("google").contains("웹 MailFlow"))
        assertTrue(androidBrowserOAuthUnsupportedMessage("google").contains("Android 연동"))
        assertFalse(androidBrowserOAuthUnsupportedMessage("google").contains("최신 버전"))
        assertThrows(IllegalArgumentException::class.java) { androidBrowserOAuthUnsupportedMessage("yahoo") }
        assertEquals(tr("지원됨"), androidIntegrationStatus(AndroidAuthSupport.SUPPORTED))
        assertEquals(tr("지원하지 않음"), androidIntegrationStatus(AndroidAuthSupport.UNSUPPORTED))
        assertEquals(tr("알 수 없음"), androidIntegrationStatus(null))
    }

    @Test fun ssoMatchGuidanceExplainsPasswordOrAdminWithoutAuthBypass() {
        val provider = AuthProvider("office", "Work SSO")
        assertNull(AuthPolicy(origin, "MailFlow", true, false).ssoMatchGuidance())
        val password = AuthPolicy(origin, "MailFlow", true, false, listOf(provider)).ssoMatchGuidance()
        assertNotNull(password)
        assertTrue(password!!.contains("비밀번호"))
        assertTrue(password.contains("설정의 보안 메뉴"))
        assertTrue(password.contains("관리자"))
        assertTrue(password.contains("자동으로 연결할 수 없습니다"))
        val ssoOnly = AuthPolicy(origin, "MailFlow", false, true, listOf(provider)).ssoMatchGuidance()
        assertTrue(ssoOnly!!.contains("비밀번호 로그인이 꺼져"))
        assertTrue(ssoOnly.contains("관리자"))
        assertFalse(ssoOnly.contains("먼저 비밀번호로 로그인"))
    }

    @Test fun connectionStatusIsExplicitAndDoesNotPromiseAllFeatures() {
        val demo = serverConnectionStatus(demo = true, loading = false, failed = false)
        val loading = serverConnectionStatus(demo = false, loading = true, failed = false)
        val failed = serverConnectionStatus(demo = false, loading = false, failed = true)
        val connected = serverConnectionStatus(demo = false, loading = false, failed = false)
        assertTrue(demo.contains("체험 모드"))
        assertTrue(demo.contains("연결하지 않음"))
        assertTrue(loading.contains("확인 중"))
        assertTrue(failed.contains("서버에 연결하지 못했습니다"))
        assertEquals(tr("서버에 연결됨"), connected)
        assertFalse(connected.contains("실시간"))
        assertEquals(4, setOf(demo, loading, failed, connected).size)
    }

    @Test fun oldResultFallbackRemainsWhileCancellationIsPreserved() = runBlocking {
        val calls = mutableListOf<String>()
        val fallback = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                calls.add("$method $path")
                return when (path) {
                    "/oauth/android/result/consume" -> throw ApiError(404, JSONObject())
                    "/oauth/result" -> json("result" to null)
                    "/accounts" -> JSONArray().put(json("id" to "new-id", "email_address" to "me@gmail.com",
                        "oauth_provider" to "google"))
                    else -> error("unexpected $path")
                }
            }
            override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
        }
        val outcome = settleBrowserSignIn(fallback, "google", null, setOf("old-id"), false,
            reference = "ref_0123456789abcdefghijklmnopqrstuvwxyzABCD", pollDelayMs = 0)
        assertFalse(outcome.notice!!.failed)
        assertTrue(outcome.notice.message.contains("me@gmail.com"))
        assertEquals(listOf("POST /oauth/android/result/consume", "GET /oauth/result", "GET /accounts"), calls)

        val cancelled = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                throw CancellationException("cancelled")
            }
            override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
        }
        try {
            settleBrowserSignIn(cancelled, "google", null, emptySet(), false,
                reference = "ref_0123456789abcdefghijklmnopqrstuvwxyzABCD", pollDelayMs = 0)
            fail("cancellation must propagate")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
        val rejectedProvider = try {
            settleBrowserSignIn(fallback, "yahoo", null, emptySet(), false)
            false
        } catch (_: IllegalArgumentException) { true }
        assertTrue(rejectedProvider)
    }
}
