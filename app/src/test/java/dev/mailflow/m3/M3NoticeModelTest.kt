package dev.mailflow.m3

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class M3NoticeModelTest {
    private class FakeNoticeApi(
        private val demoValue: Boolean = false,
        private val handler: suspend (String, String, JSONObject?) -> Any
    ) : MailApi {
        override val demo get() = demoValue
        val requests = mutableListOf<Triple<String, String, JSONObject?>>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            requests += Triple(method, path, body?.let { JSONObject(it.toString()) })
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("unused")
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun changesArePartialAndSelectionMatchesWebRules() {
        val base = normalizedPushPriorities(null)
        assertTrue(m3NoticePriorityChanges(base, base).isEmpty())
        val selected = requireNotNull(m3NoticePrioritySelect(
            base, base, "newsletter", "very-low", M3NoticePriorityStatus.READY
        ))
        assertEquals(mapOf("newsletter" to "very-low"), m3NoticePriorityChanges(base, selected))

        assertNull(m3NoticePrioritySelect(base, base, "unknown", "low", M3NoticePriorityStatus.READY))
        assertNull(m3NoticePrioritySelect(base, base, "newsletter", "urgent", M3NoticePriorityStatus.READY))
        assertNull(m3NoticePrioritySelect(base, base, "newsletter", "low", M3NoticePriorityStatus.LOADING))
        assertNull(m3NoticePrioritySelect(base, base, "newsletter", "low", M3NoticePriorityStatus.SAVING))
        assertNull(m3NoticePrioritySelect(base, base, "newsletter", "low", M3NoticePriorityStatus.READY, demo = true))

        val restored = requireNotNull(m3NoticePrioritySelect(
            base, selected, "newsletter", "high", M3NoticePriorityStatus.READY
        ))
        assertTrue(m3NoticePriorityChanges(base, restored).isEmpty())
        assertTrue(m3NoticePriorityEditable(M3NoticePriorityStatus.SAVED))
        assertTrue(m3NoticePriorityEditable(M3NoticePriorityStatus.SAVE_ERROR))
        assertFalse(m3NoticePriorityEditable(M3NoticePriorityStatus.LOAD_ERROR))
        assertFalse(m3NoticePriorityEditable(M3NoticePriorityStatus.READY, demo = true))
    }

    @Test fun readAndLiveStatusMatchWebDefaultsAndPrivacyCopy() {
        val loaded = m3NoticePriorityRead(json(
            "pushPriorities" to json("social" to "low", "unknown" to "high"),
            "categorizationEnabled" to true
        ))
        assertEquals("low", loaded.priorities["social"])
        assertEquals("high", loaded.priorities["primary"])
        assertEquals(pushPriorityCategories, loaded.priorities.keys.toList())
        assertEquals(true, loaded.categorizationEnabled)
        assertNull(m3NoticePriorityRead(JSONObject()).categorizationEnabled)
        assertNull(m3NoticePriorityRead(json("categorizationEnabled" to "yes")).categorizationEnabled)
        assertTrue(m3NoticePriorityRead(JSONObject()).priorities.values.all { it == "high" })

        assertTrue(m3NoticeLiveEnabled(true, "origin\nuser", "origin\nuser"))
        assertFalse(m3NoticeLiveEnabled(false, "origin\nuser", "origin\nuser"))
        assertFalse(m3NoticeLiveEnabled(true, null, null))
        assertFalse(m3NoticeLiveEnabled(true, "origin\nuser", "origin\nother"))

        assertEquals(
            tr("실시간 알림은 서버에 로그인한 뒤 사용할 수 있습니다."),
            m3NoticeLiveStatus(true, true, true, "")
        )
        assertEquals(
            tr("알림 권한이 꺼져 있습니다. 시스템 설정에서 MailFlow 알림을 허용하세요."),
            m3NoticeLiveStatus(false, false, false, "")
        )
        assertEquals(
            tr("메일 서버에 연결하는 중"),
            m3NoticeLiveStatus(false, true, true, "")
        )
        assertEquals("연결 오류", m3NoticeLiveStatus(false, true, true, "연결 오류"))
        assertEquals("시작 실패", m3NoticeLiveStatus(false, true, false, "시작 실패"))
        assertEquals(
            tr("앱이 닫혀 있어도 새 메일을 받습니다. 서버에 연결하는 동안 상태 알림이 표시되며 배터리 사용량이 늘 수 있습니다."),
            m3NoticeLiveStatus(false, true, false, "")
        )

        assertTrue(m3NoticeLiveError("", tr("앱을 다시 열어 알림을 연결하세요.")))
        assertTrue(m3NoticeLiveError(tr("기기 설정에서 알림 권한을 확인하세요."), ""))
        assertTrue(m3NoticeLiveError(tr("알림을 연결할 수 없습니다."), ""))
        assertFalse(m3NoticeLiveError(tr("새 메일 알림을 받는 중"), ""))

        assertTrue(m3NoticeShowPrefsError(hasPending = true, updating = false, demo = false))
        assertFalse(m3NoticeShowPrefsError(hasPending = true, updating = true, demo = false))
        assertFalse(m3NoticeShowPrefsError(hasPending = true, updating = false, demo = true))
        assertFalse(m3NoticeShowPrefsError(hasPending = false, updating = false, demo = false))
    }

    @Test fun controllerLoadsPrioritiesAndRetriesAfterLoadError() {
        var fail = true
        val api = FakeNoticeApi { method, path, _ ->
            assertEquals("GET", method)
            assertEquals("/auth/preferences", path)
            if (fail) throw ApiError(503, json("error" to "offline"))
            json(
                "pushPriorities" to json("newsletter" to "very-low"),
                "categorizationEnabled" to true
            )
        }
        val scope = scope()
        val controller = M3NoticePriorityController(api, scope)
        assertEquals(M3NoticePriorityStatus.IDLE, controller.status)
        assertTrue(controller.load())
        assertEquals(M3NoticePriorityStatus.LOAD_ERROR, controller.status)

        fail = false
        assertTrue(controller.load())
        assertEquals(M3NoticePriorityStatus.READY, controller.status)
        assertEquals("very-low", controller.draft["newsletter"])
        assertEquals("high", controller.draft["social"])
        assertTrue(controller.categorizationEnabled)
        assertEquals(2, api.requests.size)
        scope.cancel()
    }

    @Test fun controllerSavesOnlyDirtyPrioritiesAndRetainsChangesOnFailure() {
        var failPatch = true
        val api = FakeNoticeApi { method, _, _ ->
            when (method) {
                "GET" -> json("pushPriorities" to json("primary" to "high"), "categorizationEnabled" to true)
                "PATCH" -> {
                    if (failPatch) throw ApiError(503, json("error" to "offline"))
                    json("ok" to true)
                }
                else -> error("Unexpected $method")
            }
        }
        var saved = 0
        var errors = 0
        val scope = scope()
        val controller = M3NoticePriorityController(
            api, scope,
            onSaved = { saved++ },
            onError = { errors++ }
        )
        assertTrue(controller.load())
        assertTrue(controller.select("newsletter", "low"))
        assertTrue(controller.select("primary", "normal"))
        assertTrue(controller.hasChanges)
        assertTrue(controller.save())
        assertEquals(M3NoticePriorityStatus.SAVE_ERROR, controller.status)
        assertEquals(1, errors)
        assertEquals(0, saved)
        assertEquals(mapOf("primary" to "normal", "newsletter" to "low"), controller.changes())
        val failedPayload = api.requests[1].third!!.getJSONObject("pushPriorities")
        assertEquals(2, failedPayload.length())
        assertEquals("normal", failedPayload.getString("primary"))
        assertEquals("low", failedPayload.getString("newsletter"))
        assertFalse(failedPayload.has("social"))

        failPatch = false
        assertTrue(controller.save())
        assertEquals(M3NoticePriorityStatus.SAVED, controller.status)
        assertTrue(controller.changes().isEmpty())
        assertEquals(1, saved)
        assertEquals("normal", controller.base["primary"])
        assertEquals("low", controller.base["newsletter"])
        assertEquals(3, api.requests.size)
        scope.cancel()
    }

    @Test fun staleLoadsAndDirtyEditsAreNotOverwrittenByServerSnapshots() {
        val gate = CompletableDeferred<Any>()
        var getCount = 0
        val api = FakeNoticeApi { method, _, _ ->
            if (method != "GET") error("Unexpected $method")
            getCount++
            if (getCount == 1) gate.await()
            else json("pushPriorities" to json("primary" to "low"), "categorizationEnabled" to false)
        }
        val scope = scope()
        val controller = M3NoticePriorityController(api, scope)
        assertTrue(controller.load())
        assertEquals(M3NoticePriorityStatus.LOADING, controller.status)
        assertTrue(controller.load())
        assertEquals(M3NoticePriorityStatus.READY, controller.status)
        assertEquals("low", controller.base["primary"])

        gate.complete(json(
            "pushPriorities" to json("primary" to "high"),
            "categorizationEnabled" to true
        ))
        assertEquals("low", controller.base["primary"])
        assertFalse(controller.categorizationEnabled)

        assertTrue(controller.select("social", "very-low"))
        controller.onServerPrefs(json(
            "pushPriorities" to json("primary" to "high", "social" to "low"),
            "categorizationEnabled" to true
        ))
        assertEquals("low", controller.base["primary"])
        assertEquals("very-low", controller.draft["social"])
        assertTrue(controller.categorizationEnabled)
        scope.cancel()
    }

    @Test fun demoAndClosedControllersNeverWriteAndLateResponsesAreIgnored() {
        val demoApi = FakeNoticeApi(demoValue = true) { _, _, _ -> error("demo must not call the API") }
        val demoScope = scope()
        val demo = M3NoticePriorityController(demoApi, demoScope)
        assertEquals(M3NoticePriorityStatus.READY, demo.status)
        assertFalse(demo.load())
        assertFalse(demo.select("newsletter", "low"))
        assertTrue(demoApi.requests.isEmpty())
        demoScope.cancel()

        val gate = CompletableDeferred<Any>()
        val api = FakeNoticeApi { method, _, _ ->
            when (method) {
                "GET" -> json("pushPriorities" to json("primary" to "high"))
                else -> gate.await()
            }
        }
        var saved = 0
        val scope = scope()
        val controller = M3NoticePriorityController(api, scope, onSaved = { saved++ })
        controller.load()
        assertTrue(controller.select("newsletter", "low"))
        assertTrue(controller.save())
        assertEquals(M3NoticePriorityStatus.SAVING, controller.status)
        assertFalse(controller.select("social", "low"))
        assertFalse(controller.load())
        controller.close()
        gate.complete(json("ok" to true))
        assertEquals(0, saved)
        assertEquals(M3NoticePriorityStatus.SAVING, controller.status)
        assertEquals("low", controller.changes()["newsletter"])
        scope.cancel()
    }
}
