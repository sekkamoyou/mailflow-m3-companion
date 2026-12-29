package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class M3AccessAuthModelTest {
    private val origin = "https://mail.example.org"

    @Test fun otpInputKeepsOnlySixDigits() {
        assertEquals("123456", authCodeInput(" 12a34-5678 "))
        assertEquals("001928", authCodeInput("001928"))
        assertEquals("", authCodeInput("abc"))
        assertEquals("", authCodeInput("１２３")) // full-width digits are not accepted
        assertTrue(authCodeValid("001928"))
        assertFalse(authCodeValid("12345"))
        assertFalse(authCodeValid("1234567"))
        assertFalse(authCodeValid("12345a"))
    }

    @Test fun pinAcceptsFourToSixDigitsOnly() {
        assertEquals("123456", authPinInput("12a34567"))
        assertFalse(authPinValid("123"))
        assertTrue(authPinValid("1234"))
        assertTrue(authPinValid("123456"))
        assertFalse(authPinValid("1234567"))
        assertFalse(authPinValid("12ab"))
        assertFalse(authPinValid(""))
    }

    @Test fun stageSecretsMatchLoginContracts() {
        assertTrue(authSecretValid(SignIn.LOGIN, "x"))
        assertTrue(authSecretValid(SignIn.LOGIN, " any password "))
        assertFalse(authSecretValid(SignIn.LOGIN, "   "))
        assertTrue(authSecretValid(SignIn.REGISTER, "password"))
        assertTrue(authSecretValid(SignIn.TOTP, "123456"))
        assertFalse(authSecretValid(SignIn.TOTP, "12345"))
        assertTrue(authSecretValid(SignIn.EMAIL, "000123"))
        assertFalse(authSecretValid(SignIn.EMAIL, "abcdef"))
        assertTrue(authSecretValid(SignIn.ENROLL, "654321"))
        assertTrue(authSecretValid(SignIn.LOCKED, "1234"))
        assertFalse(authSecretValid(SignIn.LOCKED, "123"))
        assertTrue(authSecretValid(SignIn.RESTORE, ""))
    }

    @Test fun resetPasswordChecksMatchWebOrderAndServerByteLimit() {
        assertEquals(AuthPasswordProblem.MISMATCH, authPasswordProblem("password1", "password2"))
        assertEquals(AuthPasswordProblem.MISMATCH, authPasswordProblem("short", "other"))
        assertEquals(AuthPasswordProblem.TOO_SHORT, authPasswordProblem("short", "short"))
        assertNull(authPasswordProblem("password", "password"))
        assertNull(authPasswordProblem("암".repeat(24), "암".repeat(24))) // 72 UTF-8 bytes
        assertEquals(AuthPasswordProblem.TOO_LONG, authPasswordProblem("암".repeat(25), "암".repeat(25)))
        assertEquals("비밀번호가 일치하지 않습니다.", authPasswordProblemText(AuthPasswordProblem.MISMATCH))
        assertEquals("비밀번호는 8자 이상이어야 합니다.", authPasswordProblemText(AuthPasswordProblem.TOO_SHORT))
        assertEquals("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.", authPasswordProblemText(AuthPasswordProblem.TOO_LONG))
    }

    @Test fun brandNameUsesOnlyCurrentServerDisplayName() {
        val policy = AuthPolicy(origin, "  Acme Mail  ", registrationOpen = true, ssoOnly = false)
        assertEquals("Acme Mail", authBrandName(policy, origin))
        assertEquals("MailFlow M3", authBrandName(policy, "https://other.example.org"))
        assertEquals("MailFlow M3", authBrandName(policy, ""))
        assertEquals("MailFlow M3", authBrandName(policy.copy(displayName = "   "), origin))
        assertEquals("MailFlow M3", authBrandName(null, origin))
        assertEquals("MailFlow M3", authBrandName(policy, "not a url"))
    }
}
