package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminUpdateTest {
    @Test fun ssoConfirmationAndRefusalEventsUseTheWebLabels() {
        assertEquals("SSO 로그인 거부됨: 사용자 이름이 확인되지 않음", adminEventLabel("sso_match_refused"))
        assertEquals("SSO용 사용자 이름 확인됨", adminEventLabel("admin_username_confirm"))
        assertEquals("unknown_event", adminEventLabel("unknown_event"))
    }

    @Test fun mfaDeviceTrustNoteCoversEveryMfaLoginNotOnlyMandatoryPolicy() {
        val note = mfaDeviceTrustNote()
        assertTrue(note.contains("모든 2단계 인증 로그인"))
        assertTrue(note.contains("2단계 인증이 필수인지와 관계없이"))
        assertTrue(note.contains("기기를 신뢰할 기간"))
    }
}
