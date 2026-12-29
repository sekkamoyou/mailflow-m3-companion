package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class AdminScreenTest {
    @get:Rule val ui = createComposeRule()

    private class TestApi : MailApi {
        override val demo = false
        val requests = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            requests.add("$method $path")
            return when {
                path == "/admin/business-notice" -> json("show" to false)
                path == "/admin/settings" -> json("settings" to json("backup_include_mail" to "false"))
                path.startsWith("/admin/users?") -> json("total" to 2, "users" to JSONArray().apply {
                    put(json("id" to "me", "username" to "Owner", "isAdmin" to true, "totpEnabled" to true))
                    put(json("id" to "other", "username" to "Reader", "isAdmin" to false, "totpEnabled" to true))
                })
                path.endsWith("/identities") -> json("identities" to JSONArray())
                method == "POST" && path == "/admin/users/other/totp/disable" -> json("ok" to true)
                else -> error("Unexpected API request")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private val api = TestApi()

    private fun open(admin: Boolean) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to admin), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminScreen(mail) {} }
        }
    }

    @Test fun ordinaryUsersCannotQueryAdminData() {
        open(false)
        ui.onNodeWithText("관리자 계정으로 로그인하세요.").assertIsDisplayed()
        ui.runOnIdle { assertTrue(api.requests.isEmpty()) }
    }

    @Test fun ownerCannotRemoveOwnAccessAndOtherUserRequiresConfirmation() {
        open(true)
        ui.onNodeWithText("사용자").performScrollTo().performClick()
        ui.onNodeWithText("Owner").performScrollTo().performClick()
        ui.onNodeWithText("관리자 권한").assertIsNotEnabled()
        ui.onNodeWithText("사용자 삭제").assertDoesNotExist()
        ui.onNodeWithText("2단계 인증 해제").assertDoesNotExist()
        ui.onNodeWithContentDescription("뒤로").performClick()
        ui.onNodeWithText("Reader").performScrollTo().performClick()
        ui.onNodeWithText("2단계 인증 해제").performScrollTo().performClick()
        ui.runOnIdle { assertTrue(api.requests.none { it.startsWith("POST") }) }
        ui.onNode(hasText("2단계 인증 해제") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        ui.runOnIdle { assertEquals(listOf("POST /admin/users/other/totp/disable"), api.requests.filter { it.startsWith("POST") }) }
    }

    @Test fun backupExportCannotStartWithoutConfirmation() {
        open(true)
        ui.onNodeWithText("백업 및 복원").performScrollTo().performClick()
        ui.onNodeWithText("백업 파일 저장").performScrollTo().performClick()
        ui.onNodeWithText("취소").performClick()
        ui.runOnIdle { assertTrue(api.requests.none { it.contains("/admin/backup") }) }
    }
}
