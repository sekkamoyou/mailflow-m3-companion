package dev.mailflow.m3

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class M3AppearanceSyncTest {
    private val identity = M3AppearanceIdentity("https://mail.example.org", "u1", "mobile")

    @Test fun customColorSurvivesPresetSwitchAndRestores() {
        var config = defaultAppearanceConfig()
        config = appearanceOverlay(
            config,
            json("target" to "shared", "changes" to json("colorPalette" to "#ABCDEF", "customColor" to "#abcdef")),
            "mobile"
        )
        assertEquals("#abcdef", Appearance.parse(config).palette)
        assertEquals("#abcdef", Appearance.parse(config).customColor)

        val preset = appearanceOverlay(
            config,
            json("target" to "shared", "changes" to json("colorPalette" to "teal")),
            "mobile"
        )
        assertEquals("teal", Appearance.parse(preset).palette)
        assertEquals("#abcdef", Appearance.parse(preset).customColor)

        val restored = appearanceOverlay(
            preset,
            json("target" to "shared", "changes" to json("colorPalette" to "#abcdef", "customColor" to "#abcdef")),
            "mobile"
        )
        assertEquals("#abcdef", Appearance.parse(restored).palette)
        assertEquals("#abcdef", Appearance.parse(restored).customColor)

        val legacy = Appearance.parse(json(
            "mode" to "shared",
            "shared" to json("theme" to "dark", "colorPalette" to "#123456")
        ))
        assertEquals("#123456", legacy.customColor)
    }

    @Test fun modeTransitionsKeepProfileBoundaries() {
        val separate = appearanceOverlay(defaultAppearanceConfig(), json("mode" to "separate"), "mobile")
        assertEquals("separate", appearanceMode(separate))
        assertEquals("system", Appearance.parse(separate).theme)
        val mobileDark = appearanceOverlay(
            separate,
            json("target" to "mobile", "changes" to json("theme" to "dark")),
            "mobile"
        )
        assertEquals("dark", Appearance.parse(mobileDark).theme)
        assertEquals("system", mobileDark.getJSONObject("shared").getString("theme"))
        val shared = appearanceOverlay(mobileDark, json("mode" to "shared"), "mobile")
        assertEquals("shared", appearanceMode(shared))
        assertEquals("dark", Appearance.parse(shared).theme)
        assertEquals("dark", shared.getJSONObject("mobile").getString("theme"))
    }

    @Test fun sanitizeRejectsUnknownFieldsAndInvalidValues() {
        assertNull(sanitizeAppearanceChanges(json("theme" to "neon")))
        assertNull(sanitizeAppearanceChanges(json("colorPalette" to "red")))
        assertNull(sanitizeAppearanceChanges(json("customColor" to "#12345")))
        assertNull(sanitizeAppearanceChanges(json("displayName" to "bad\u0007name")))
        assertNull(sanitizeAppearanceChanges(json("unknown" to "x")))
        assertNull(sanitizeAppearanceOperation(json("target" to "desktop", "changes" to json("theme" to "dark"))))
        assertTrue(sanitizeAppearanceOperation(json("target" to "shared", "changes" to json("theme" to "dark"))) != null)
        assertTrue(sanitizeAppearanceOperation(json("mode" to "separate")) != null)
        val payload = appearanceOperationPayload(identity, json("mode" to "separate"))!!
        assertEquals("u1", payload.getString("ownerId"))
        assertEquals("mobile", payload.getString("device"))
        assertEquals("separate", payload.getString("mode"))
    }

    @Test fun displayNameMatchesWebValidation() {
        assertTrue(validAppearanceDisplayName(""))
        assertTrue(validAppearanceDisplayName("가".repeat(60)))
        assertFalse(validAppearanceDisplayName("가".repeat(61)))
        assertTrue(validAppearanceDisplayName("내 메일"))
        assertFalse(validAppearanceDisplayName("line\nbreak"))
        assertFalse(validAppearanceDisplayName("bidi\u202ename"))
        assertFalse(validAppearanceDisplayName("del\u007f"))
    }

    @Test fun storedEnvelopeIsBoundToServerUserAndDevice() {
        val stored = M3AppearanceStored(
            appearanceOverlay(defaultAppearanceConfig(), json("mode" to "separate"), "mobile"),
            listOf(json("mode" to "separate"))
        )
        val encoded = encodeM3AppearanceStored(identity, stored)
        val decoded = decodeM3AppearanceStored(identity, encoded)
        assertNotNull(decoded)
        assertEquals("separate", appearanceMode(decoded!!.config))
        assertEquals(1, decoded.pending.size)
        assertNull(decodeM3AppearanceStored(identity.copy(origin = "https://other.example.org"), encoded))
        assertNull(decodeM3AppearanceStored(identity.copy(userId = "u2"), encoded))
        assertNull(decodeM3AppearanceStored(identity.copy(device = "desktop"), encoded))
        assertNotEquals(
            m3AppearanceStoreKey(identity),
            m3AppearanceStoreKey(identity.copy(origin = "https://other.example.org"))
        )
        assertNotEquals(m3AppearanceStoreKey(identity), m3AppearanceStoreKey(identity.copy(userId = "u2")))
    }

    @Test fun controllerConfirmsResponseAndPersistsSuccess() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        var saved = 0
        val controller = controller(api, store, onSaved = { saved++ })

        assertTrue(controller.setTheme("dark"))
        assertEquals(M3AppearanceSaveStatus.SAVED, controller.status)
        assertFalse(controller.hasPending)
        assertEquals("dark", controller.appearance.theme)
        assertEquals(1, saved)
        assertEquals(1, api.requests.size)
        val payload = api.requests.single().second.getJSONObject("materialAppearance")
        assertEquals("u1", payload.getString("ownerId"))
        assertEquals("mobile", payload.getString("device"))
        assertEquals("shared", payload.getString("target"))
        assertEquals("dark", payload.getJSONObject("changes").getString("theme"))
        assertFalse(store.load(identity)!!.pending.isNotEmpty())
        assertEquals(1, store.load(identity)!!.config.getInt("revision"))
    }

    @Test fun missingResponseConfigKeepsPendingAndRetrySucceeds() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        var saved = 0
        val controller = controller(api, store, onSaved = { saved++ })
        api.omitResponseConfig = true
        assertTrue(controller.setTheme("dark"))
        assertEquals(M3AppearanceSaveStatus.ERROR, controller.status)
        assertTrue(controller.hasPending)
        assertEquals("dark", controller.appearance.theme)
        assertEquals(0, saved)
        assertEquals(1, store.load(identity)!!.pending.size)

        api.omitResponseConfig = false
        controller.retry()
        assertEquals(M3AppearanceSaveStatus.SAVED, controller.status)
        assertFalse(controller.hasPending)
        assertEquals(1, saved)
        assertEquals(2, api.requests.size)
        assertEquals(2, store.load(identity)!!.config.getInt("revision"))
    }

    @Test fun failedOperationRecoversAfterRestartForSameIdentity() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        val first = controller(api, store)
        api.failNext = ApiError(503, json("error" to "offline"))
        assertTrue(first.setTheme("dark"))
        assertEquals(M3AppearanceSaveStatus.ERROR, first.status)
        assertTrue(first.hasPending)
        assertEquals(1, store.load(identity)!!.pending.size)
        assertNull(store.load(identity.copy(userId = "u2")))

        val restartedApi = FakeAppearanceApi()
        val restarted = controller(
            restartedApi, store,
            serverPrefs = { json("materialAppearanceOwnerId" to "u1") }
        )
        assertTrue(restarted.hasPending)
        restarted.resume()
        assertEquals(M3AppearanceSaveStatus.SAVED, restarted.status)
        assertFalse(restarted.hasPending)
        assertEquals("dark", restarted.appearance.theme)
        assertEquals(1, restartedApi.requests.size)
        assertEquals(0, store.load(identity)!!.pending.size)
    }

    @Test fun duplicateRetryAndRapidEditsShareOneInFlightSave() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        var saved = 0
        val controller = controller(api, store, onSaved = { saved++ })

        assertTrue(controller.setTheme("dark"))
        assertEquals(M3AppearanceSaveStatus.SAVING, controller.status)
        assertTrue(controller.isSaving)
        controller.retry()
        controller.retry()
        assertTrue(controller.setPalette("teal"))
        assertTrue(controller.setDisplayName("My Mail"))
        assertEquals(1, api.requests.size)
        assertEquals(0, saved)

        gate.complete(Unit)
        assertEquals(2, api.requests.size)
        assertEquals(M3AppearanceSaveStatus.SAVED, controller.status)
        assertFalse(controller.hasPending)
        assertEquals("dark", controller.appearance.theme)
        assertEquals("teal", controller.appearance.palette)
        assertEquals("My Mail", controller.appearance.name)
        val secondChanges = api.requests[1].second
            .getJSONObject("materialAppearance").getJSONObject("changes")
        assertEquals("teal", secondChanges.getString("colorPalette"))
        assertEquals("My Mail", secondChanges.getString("displayName"))
        assertEquals(1, saved)
    }

    @Test fun lateResponseAfterCloseDoesNotRemoveOrApplyPending() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        var saved = 0
        val controller = controller(api, store, onSaved = { saved++ })

        assertTrue(controller.setTheme("dark"))
        assertTrue(controller.setPalette("teal"))
        assertEquals(1, api.requests.size)
        assertEquals(2, controller.pendingSnapshot().size)
        controller.close()
        gate.complete(Unit)
        assertEquals(1, api.requests.size)
        assertEquals(2, controller.pendingSnapshot().size)
        assertEquals(2, store.load(identity)!!.pending.size)
        assertEquals(0, saved)
    }

    @Test fun responseOwnerMismatchIsRejectedAndKeptForRetry() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        api.patchResponseOwner = "u2"
        val controller = controller(api, store)
        assertTrue(controller.setTheme("dark"))
        assertEquals(M3AppearanceSaveStatus.ERROR, controller.status)
        assertTrue(controller.hasPending)
        assertEquals(1, store.load(identity)!!.pending.size)

        api.patchResponseOwner = null
        controller.retry()
        assertEquals(M3AppearanceSaveStatus.SAVED, controller.status)
        assertFalse(controller.hasPending)
    }

    @Test fun serverSnapshotOwnerAndRevisionBoundariesAreEnforced() {
        val api = FakeAppearanceApi()
        val controller = controller(api, M3AppearanceMemoryStore())
        assertTrue(controller.setTheme("dark"))
        controller.onServerPrefs(json(
            "materialAppearanceOwnerId" to "u2",
            "materialAppearance" to json(
                "mode" to "shared",
                "shared" to json("theme" to "light", "colorPalette" to "purple", "customColor" to "#6750a4"),
                "revision" to 9
            )
        ))
        assertEquals(M3AppearanceSaveStatus.ERROR, controller.status)
        assertEquals("dark", controller.appearance.theme)

        val controller2 = controller(FakeAppearanceApi(), M3AppearanceMemoryStore())
        assertTrue(controller2.setTheme("dark"))
        controller2.onServerPrefs(json(
            "materialAppearanceOwnerId" to "u1",
            "materialAppearance" to json(
                "mode" to "shared",
                "shared" to json("theme" to "light", "colorPalette" to "purple", "customColor" to "#6750a4"),
                "revision" to 0
            )
        ))
        assertEquals("dark", controller2.appearance.theme)
        controller2.onServerPrefs(json(
            "materialAppearanceOwnerId" to "u1",
            "materialAppearance" to json(
                "mode" to "shared",
                "shared" to json("theme" to "light", "colorPalette" to "purple", "customColor" to "#6750a4"),
                "revision" to 2
            )
        ))
        assertEquals("light", controller2.appearance.theme)
    }

    @Test fun customColorSyncsAndPresetSwitchKeepsIt() {
        val store = M3AppearanceMemoryStore()
        val api = FakeAppearanceApi()
        val controller = controller(api, store)

        assertTrue(controller.applyCustom("#ABCDEF", "My Mail"))
        assertEquals("#abcdef", controller.appearance.palette)
        assertEquals("#abcdef", controller.appearance.customColor)
        assertEquals("My Mail", controller.appearance.name)
        val first = api.requests.single().second.getJSONObject("materialAppearance").getJSONObject("changes")
        assertEquals("#abcdef", first.getString("colorPalette"))
        assertEquals("#abcdef", first.getString("customColor"))
        assertEquals("My Mail", first.getString("displayName"))

        assertTrue(controller.setPalette("teal"))
        assertEquals("teal", controller.appearance.palette)
        assertEquals("#abcdef", controller.appearance.customColor)
        assertEquals("teal", store.load(identity)!!.config.getJSONObject("shared").getString("colorPalette"))
        assertEquals("#abcdef", store.load(identity)!!.config.getJSONObject("shared").getString("customColor"))
        val presetPayload = api.requests[1].second.getJSONObject("materialAppearance").getJSONObject("changes")
        assertFalse(presetPayload.has("customColor"))
        assertEquals("teal", presetPayload.getString("colorPalette"))

        val restartedApi = FakeAppearanceApi()
        restartedApi.serverConfig = deepCopyObject(store.load(identity)!!.config)
        val restarted = controller(restartedApi, store)
        assertEquals("teal", restarted.appearance.palette)
        assertEquals("#abcdef", restarted.appearance.customColor)
        assertTrue(restarted.setPalette(restarted.appearance.customColor))
        assertEquals("#abcdef", restarted.appearance.palette)
        assertEquals("#abcdef", restarted.appearance.customColor)
    }

    @Test fun separateModeOnlyWritesMobileProfile() {
        val api = FakeAppearanceApi()
        val controller = controller(api, M3AppearanceMemoryStore())
        assertTrue(controller.setSeparate(true))
        assertEquals(true, controller.appearance.separate)
        assertTrue(controller.setTheme("dark"))
        assertEquals("dark", controller.appearance.theme)
        val config = controller.configSnapshot()
        assertEquals("separate", config.getString("mode"))
        assertEquals("dark", config.getJSONObject("mobile").getString("theme"))
        assertEquals("system", config.getJSONObject("shared").getString("theme"))
        val payload = api.requests[1].second.getJSONObject("materialAppearance")
        assertEquals("mobile", payload.getString("target"))
        assertEquals("dark", payload.getJSONObject("changes").getString("theme"))

        assertTrue(controller.setSeparate(false))
        assertFalse(controller.appearance.separate)
        assertEquals("dark", controller.appearance.theme)
    }

    @Test fun applyCustomRejectsInvalidDisplayNameWithoutWriting() {
        val api = FakeAppearanceApi()
        val controller = controller(api, M3AppearanceMemoryStore())
        assertFalse(controller.applyCustom("#123456", "bad\u0001name"))
        assertFalse(controller.applyCustom("bad", "name"))
        assertTrue(api.requests.isEmpty())
        assertFalse(controller.hasPending)
    }

    @Test fun demoAndUnknownUsersNeverWritePersistentStore() {
        val store = M3AppearanceMemoryStore()
        val demoApi = FakeAppearanceApi(demo = true)
        val demoController = controller(demoApi, store)
        assertTrue(demoController.setTheme("dark"))
        assertEquals("dark", demoController.appearance.theme)
        assertNull(store.load(identity))

        val unknownIdentity = M3AppearanceIdentity("unknown", "u1", "mobile")
        val unknownApi = FakeAppearanceApi()
        val unknownController = M3AppearanceController(
            identity = unknownIdentity,
            api = unknownApi,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            store = store,
            serverPrefs = { JSONObject() },
            ownerValid = { true }
        )
        assertTrue(unknownController.setTheme("dark"))
        assertNull(store.load(unknownIdentity))
    }

    @Test fun resumeWithEmptyPrefsDoesNotResendPending() {
        val store = M3AppearanceMemoryStore()
        val failedApi = FakeAppearanceApi()
        val first = controller(failedApi, store)
        failedApi.failNext = ApiError(503, json("error" to "offline"))
        assertTrue(first.setTheme("dark"))
        assertTrue(first.hasPending)

        val api = FakeAppearanceApi()
        val restarted = controller(api, store)
        restarted.resume()
        assertTrue(api.requests.isEmpty())
        assertEquals(M3AppearanceSaveStatus.PENDING, restarted.status)
        assertTrue(restarted.hasPending)
    }

    private fun controller(
        api: FakeAppearanceApi,
        store: M3AppearanceStore,
        serverPrefs: () -> JSONObject = { JSONObject() },
        onSaved: () -> Unit = {}
    ) = M3AppearanceController(
        identity = identity,
        api = api,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        store = store,
        serverPrefs = serverPrefs,
        ownerValid = { true },
        onSaved = onSaved
    )

    private class FakeAppearanceApi(override val demo: Boolean = false) : MailApi {
        val requests = mutableListOf<Pair<String, JSONObject>>()
        var serverConfig: JSONObject? = null
        var gate: CompletableDeferred<Unit>? = null
        var failNext: Throwable? = null
        var omitResponseConfig = false
        var patchResponseOwner: String? = null
        var ownerOverride = "u1"

        override suspend fun request(
            method: String,
            path: String,
            body: JSONObject?,
            idempotencyKey: String?
        ): Any {
            val copy = body?.let { JSONObject(it.toString()) }
            requests += method to (copy ?: JSONObject())
            if (method == "GET") {
                val prefs = json("materialAppearanceOwnerId" to ownerOverride)
                serverConfig?.let { prefs.put("materialAppearance", deepCopyObject(it)) }
                return prefs
            }
            val waiting = gate
            if (waiting != null) {
                gate = null
                waiting.await()
            }
            failNext?.let { error -> failNext = null; throw error }
            val payload = copy!!.getJSONObject("materialAppearance")
            val next = simulateServer(serverConfig, payload)
            serverConfig = next
            if (omitResponseConfig) return json("ok" to true)
            val result = json("ok" to true, "materialAppearance" to deepCopyObject(next))
            patchResponseOwner?.let { result.put("materialAppearanceOwnerId", it) }
            return result
        }

        override suspend fun download(path: String, output: OutputStream) = error("unused")

        private fun simulateServer(current: JSONObject?, operation: JSONObject): JSONObject {
            val base = current ?: defaultAppearanceConfig()
            val next = appearanceOverlay(base, operation, "mobile")
            next.put("revision", (current?.optInt("revision", 0) ?: 0) + 1)
            return next
        }
    }
}
