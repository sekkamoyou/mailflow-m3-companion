package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PushSettingsTest {
    @Test fun externalProviderOptionOnlyShowsWhenAnotherDistributorExists() {
        val embedded = "dev.mailflow.m3"
        assertFalse(m3PushHasExternalProvider(emptyMap(), embedded))
        assertFalse(m3PushHasExternalProvider(mapOf(embedded to "Google Play services"), embedded))
        assertFalse(m3PushHasExternalProvider(mapOf("" to "Blank"), embedded))
        assertTrue(m3PushHasExternalProvider(
            mapOf(embedded to "Google Play services", "org.unifiedpush.distributor" to "Distributor"),
            embedded
        ))
        assertTrue(m3PushHasExternalProvider(mapOf("org.unifiedpush.distributor" to "Distributor"), embedded))

        val providers = mapOf(
            embedded to "Google Play services",
            "org.unifiedpush.distributor" to "Distributor"
        )
        assertTrue(m3PushProviderChoiceVisible(PushMode.AUTO, providers, embedded))
        assertTrue(m3PushProviderChoiceVisible(PushMode.PUSH, providers, embedded))
        assertFalse(m3PushProviderChoiceVisible(PushMode.DIRECT, providers, embedded))
        assertFalse(m3PushProviderChoiceVisible(PushMode.AUTO, mapOf(embedded to "Google Play services"), embedded))
    }

    @Test fun directConnectionStatusAndRetryOnlyApplyToRelevantStates() {
        for (state in PushState.entries) {
            val direct = state == PushState.FALLBACK || state == PushState.DIRECT
            assertEquals(state.name, direct, m3PushShowsDirectConnection(state))
        }
        assertTrue(m3PushShowRetry(PushState.ERROR, ""))
        assertTrue(m3PushShowRetry(PushState.FALLBACK, ""))
        assertTrue(m3PushShowRetry(PushState.READY, tr("푸시 구독을 갱신하지 못했습니다.")))
        assertFalse(m3PushShowRetry(PushState.READY, ""))
        assertFalse(m3PushShowRetry(PushState.REGISTERING, "error"))
        assertFalse(m3PushShowRetry(PushState.DIRECT, "error"))
        assertFalse(m3PushShowRetry(PushState.OFF, "error"))
    }

    @Test fun statusTextNeverClaimsPushSuccessOrShowsDirectConnectionDuringPush() {
        assertEquals(tr("푸시 알림을 수신할 준비가 됐습니다."), m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "직접 연결 중",
            state = PushState.READY, pushError = ""
        ))
        assertEquals(tr("푸시 서비스에 등록하는 중…"), m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "직접 연결 중",
            state = PushState.REGISTERING, pushError = ""
        ))
        assertEquals(tr("서버가 웹 푸시를 지원하지 않습니다."), m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "직접 연결 중",
            state = PushState.ERROR, pushError = tr("서버가 웹 푸시를 지원하지 않습니다.")
        ))
        assertEquals(tr("푸시 알림을 설정하지 못했습니다."), m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "직접 연결 중",
            state = PushState.ERROR, pushError = ""
        ))
        assertEquals(tr("푸시를 사용할 수 없어 직접 연결로 전환했습니다."), m3PushStatusText(
            PushState.FALLBACK, tr("이 기기에서 사용할 수 있는 푸시 서비스가 없습니다.")
        ))
        assertEquals(tr("직접 WebSocket 연결을 사용 중입니다."), m3PushStatusText(PushState.DIRECT, ""))
        assertEquals(tr("푸시 알림을 준비하는 중…"), m3PushStatusText(PushState.OFF, ""))
    }

    @Test fun directConnectionTextOnlyShowsInFallbackAndDirect() {
        assertEquals("연결 오류", m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "연결 오류",
            state = PushState.FALLBACK, pushError = ""
        ))
        assertEquals("직접 연결 중", m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "직접 연결 중",
            state = PushState.DIRECT, pushError = ""
        ))
        assertEquals(tr("메일 서버에 연결하는 중"), m3NotificationStatusText(
            demo = false, permitted = true, enabled = true, connection = "",
            state = PushState.FALLBACK, pushError = ""
        ))
        assertEquals(tr("실시간 알림은 서버에 로그인한 뒤 사용할 수 있습니다."), m3NotificationStatusText(
            demo = true, permitted = true, enabled = true, connection = "직접 연결 중",
            state = PushState.DIRECT, pushError = ""
        ))
        assertEquals(tr("알림 권한이 꺼져 있습니다. 시스템 설정에서 MailFlow 알림을 허용하세요."), m3NotificationStatusText(
            demo = false, permitted = false, enabled = false, connection = "",
            state = PushState.OFF, pushError = ""
        ))
    }

    @Test fun pushErrorIsShownWhenUsefulAndNeverAsDuplicate() {
        assertEquals("", m3PushDetailError(PushState.DIRECT, "이전 오류", "상태"))
        assertEquals("", m3PushDetailError(PushState.ERROR, "같은 오류", "같은 오류"))
        assertEquals("푸시 구독을 갱신하지 못했습니다.", m3PushDetailError(
            PushState.READY, "푸시 구독을 갱신하지 못했습니다.", tr("푸시 알림을 수신할 준비가 됐습니다.")
        ))
        assertEquals("이유", m3PushDetailError(PushState.FALLBACK, "이유", "상태"))
    }

    @Test fun testStatusClassificationOnlyMarksKnownOutcomes() {
        assertTrue(m3PushTestIsSuccess(tr("테스트 알림을 받았습니다.")))
        assertFalse(m3PushTestIsSuccess(tr("테스트 알림을 받지 못했습니다.")))
        assertTrue(m3PushTestIsError(tr("테스트 알림을 받지 못했습니다.")))
        assertTrue(m3PushTestIsError(tr("테스트 알림은 최신 컴패니언 서버에서 지원됩니다.")))
        assertFalse(m3PushTestIsError(tr("테스트 알림을 기다리는 중")))
        assertFalse(m3PushTestIsSuccess(tr("테스트 알림을 기다리는 중")))
    }

    @Test fun allLocalesCoverPushSettingsAndParentKeys() {
        val keys = listOf(
            "이 기기에서 사용할 수 있는 푸시 서비스가 없습니다.",
            "서버가 웹 푸시를 지원하지 않습니다.",
            "푸시 서비스에 등록하지 못했습니다.",
            "서버에 푸시 구독을 저장하지 못했습니다.",
            "푸시 알림을 수신할 준비가 됐습니다.",
            "테스트 알림을 기다리는 중",
            "테스트 알림을 받았습니다.",
            "테스트 알림을 받지 못했습니다.",
            "테스트 알림은 최신 컴패니언 서버에서 지원됩니다.",
            "예약 메일의 발송 상태를 확인하세요.",
            "푸시 구독을 갱신하지 못했습니다.",
            "이 서버는 기존 웹 푸시 형식을 사용합니다.",
            "알림 전달 방식",
            "자동 (권장)",
            "가능하면 푸시를 사용합니다. Google Play 서비스가 있으면 Web Push로 받고, 설치된 UnifiedPush 배포자를 선택할 수 있습니다. 푸시를 사용할 수 없거나 등록에 실패하면 직접 WebSocket 연결로 전환합니다.",
            "푸시만 사용",
            "푸시로만 메일을 받습니다. Google Play 서비스가 있으면 Web Push를 사용하고, 설치된 UnifiedPush 배포자를 선택할 수 있습니다. 푸시를 사용할 수 없으면 알림을 받지 못합니다.",
            "직접 WebSocket 연결",
            "MailFlow 서버에 직접 WebSocket으로 연결합니다. 앱이 닫혀 있어도 연결을 유지하도록 상태 알림이 표시되며 배터리 사용량이 늘 수 있습니다.",
            "푸시 구독 정보가 MailFlow 서버에 저장되고, 새 메일 알림은 선택한 푸시 서비스(Google Play 서비스의 Web Push 또는 설치된 UnifiedPush 배포자)를 통해 전달됩니다. 알림 표시에는 Android 알림 권한이 필요합니다.",
            "자동 모드는 푸시를 사용할 수 없거나 등록에 실패하면 직접 WebSocket 연결로 전환합니다. 직접 연결은 앱이 닫혀 있어도 상태 알림을 표시하며 배터리를 더 사용할 수 있습니다.",
            "푸시 서비스 제공자",
            "푸시 서비스: {1}",
            "푸시 알림을 준비하는 중…",
            "푸시 서비스에 등록하는 중…",
            "푸시를 사용할 수 없어 직접 연결로 전환했습니다.",
            "직접 WebSocket 연결을 사용 중입니다.",
            "푸시 알림을 설정하지 못했습니다."
        )
        val root = File("src/main/assets/i18n")
        val files = root.listFiles { file -> file.extension == "json" }.orEmpty()
        assertEquals(languageNames.keys - "ko", files.map { it.nameWithoutExtension }.toSet())
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val words = JSONObject(file.readText())
            for (key in keys) {
                assertTrue("${file.name}: $key", words.has(key))
                assertTrue("${file.name}: $key", words.optString(key).isNotBlank())
            }
        }
    }
}
