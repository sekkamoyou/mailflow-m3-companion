package dev.mailflow.m3

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DeviceParityStage2FlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun customIntentParsingRejectsOtherSchemesAndPaths() {
        val target = "https://mail.example.org/?m=abc"
        val accepted = Intent(Intent.ACTION_VIEW,
            Uri.parse("dev.mailflow.m3:/open?url=" + Uri.encode(target)))
        assertEquals(target, deviceLinkFromIntent(accepted))
        assertEquals(target, deviceLinkFromIntent(Intent(Intent.ACTION_VIEW, Uri.parse(target))))
        assertNull(deviceLinkFromIntent(Intent(Intent.ACTION_VIEW, Uri.parse("http://mail.example.org/?m=abc"))))
        assertNull(deviceLinkFromIntent(Intent(Intent.ACTION_VIEW, Uri.parse("javascript:alert(1)"))))
        assertNull(deviceLinkFromIntent(Intent(Intent.ACTION_VIEW,
            Uri.parse("dev.mailflow.m3:/signin?url=" + Uri.encode(target)))))
        val id = "22222222-2222-4222-8222-222222222222"
        val scheduled = "https://mail.example.org/?scheduled=$id"
        assertEquals(scheduled, deviceLinkFromIntent(Intent(Intent.ACTION_VIEW, Uri.parse(scheduled))))
    }

    @Test fun wallpaperOptInDefaultsOffAndErrorReportRoundTripsSafely() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("device-parity-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            assertFalse(deviceWallpaperOptIn(prefs))
            saveDeviceWallpaperOptIn(prefs, true)
            assertTrue(deviceWallpaperOptIn(prefs))
        } finally {
            prefs.edit().clear().commit()
        }
        clearDeviceError(context)
        try {
            assertNull(storedDeviceError(context))
            storeDeviceError(context, "MailFlow error: legacy message with secret alice@example.org")
            assertNull(storedDeviceError(context))
            val report = deviceErrorReport(IllegalStateException("private message"), "private thread", "0.4.0", 36)
            storeDeviceError(context, report)
            assertEquals(report, storedDeviceError(context))
            assertFalse(report.contains("private message"))
            assertFalse(report.contains("private thread"))
        } finally {
            clearDeviceError(context)
        }
        assertNull(storedDeviceError(context))
    }

    @Test fun errorScreenShowsSanitizedSummaryAndRestarts() {
        val report = deviceErrorReport(IllegalStateException("private detail"), "thread", "0.4.0", 36)
        var restarted = false
        ui.setContent {
            DeviceErrorScreen(report, onRestart = { restarted = true })
        }
        ui.onNodeWithText("MailFlow에 오류가 발생해 중단되었습니다").assertIsDisplayed()
        ui.onNodeWithText("java.lang.IllegalStateException").assertIsDisplayed()
        ui.onNodeWithText("private detail").assertDoesNotExist()
        ui.onNodeWithText("오류 상세 복사").performClick()
        ui.onNodeWithText("복사됨").assertIsDisplayed()
        ui.onNodeWithText("앱 다시 시작").performClick()
        ui.runOnIdle { assertTrue(restarted) }
    }

    @Test fun inlineMailLinkPasteRejectsOtherServersAndQueuesCurrentServerLinks() {
        var opened = 0
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(HttpMailApi("https://mail.example.org"), JSONObject().put("id", "u1"), scope)
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialTheme {
                DeviceLinkOpenSection(mail) { opened++ }
            }
        }
        // The mailbox used by Settings starts in loading state; the inline field must still
        // expose M3 text-input semantics and keyboard focus instead of being disabled.
        val field = ui.onNode(hasSetTextAction()).assertIsEnabled()
        ui.onNodeWithText("붙여넣기").assertHasClickAction()
        ui.onNodeWithText("열기").assertHasClickAction()
        field.performTextInput("https://other.example.org/?m=abc")
        ui.onNodeWithText("열기").performClick()
        ui.onNodeWithText("현재 로그인한 서버의 메일 또는 예약 메일 링크만 열 수 있습니다.").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(0, opened)
            assertNull(DeviceLinkQueue.pending)
        }
        field.performTextReplacement("https://mail.example.org/?m=abc")
        ui.onNodeWithText("열기").performClick()
        ui.runOnIdle {
            assertEquals(1, opened)
            assertEquals("https://mail.example.org/?m=abc", DeviceLinkQueue.pending)
            DeviceLinkQueue.clear()
        }
    }

    @Test fun attachedAiHistoryDoesNotReloadTheSameOwnerAndLogoutClearsMemory() {
        val history = AiHistory()
        var loads = 0
        var saves = 0
        var stored = emptyList<AiRecord>()
        val store = object : AiHistoryStore {
            override fun load(): List<AiRecord> {
                loads++
                return stored
            }
            override fun save(records: List<AiRecord>) {
                saves++
                stored = records
            }
        }
        history.attach(store, "https://mail.example.org\nu1")
        history.attach(store, "https://mail.example.org\nu1")
        assertEquals(1, loads)
        history.rememberResult(AiRecord("m1", "a1", "Title", "Result"))
        assertEquals(1, saves)
        assertEquals(1, history.records.size)
        history.clear()
        assertTrue(history.records.isEmpty())
        history.rememberResult(AiRecord("m1", "a1", "Title", "Result"))
        assertEquals(1, saves)
        history.attach(store, "https://mail.example.org\nu1")
        assertEquals(1, history.records.size)
    }
}
