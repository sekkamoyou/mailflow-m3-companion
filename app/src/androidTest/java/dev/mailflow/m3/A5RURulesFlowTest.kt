package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.io.OutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class A5RURulesFlowTest {
    @get:Rule val ui = createComposeRule()

    private class Fixture(val handler: suspend (String, String, JSONObject?) -> Any) : MailApi {
        val requests = mutableListOf<String>()
        val bodies = mutableListOf<Pair<String, JSONObject?>>()
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            requests.add("$method $path")
            bodies.add("$method $path" to body)
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun setScreen(
        api: MailApi,
        entry: String = "",
        user: JSONObject = json("id" to "me"),
        content: @Composable (Mailbox) -> Unit
    ) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalSettingsEntry provides entry) { content(mail) }
            }
        }
    }

    private fun ruleRow(id: String, name: String, enabled: Boolean = true) = json(
        "id" to id, "name" to name, "account_id" to null,
        "condition_logic" to "AND",
        "conditions" to JSONArray().put(json("field" to "from", "operator" to "contains", "value" to "alpha")),
        "actions" to JSONArray().put(json("type" to "star")),
        "enabled" to enabled, "stop_processing" to false
    )

    private fun spamStatus() = json(
        "masterEnabled" to true, "trainingRecords" to 60, "maturity" to "fresh",
        "decayThresholdDays" to 90, "modelVersion" to "v1", "lastTrainedAt" to null
    )

    @Test fun failedReorderRestoresOriginalRuleOrderAndShowsError() {
        val rows = JSONArray().put(ruleRow("a", "Rule Alpha")).put(ruleRow("b", "Rule Beta"))
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/rules" -> rows
                method == "PATCH" && path == "/rules/reorder" ->
                    throw ApiError(500, json("error" to "Failed to reorder rules"))
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "rules-inbox") { RulesScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Rule Alpha").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithContentDescription("아래로 이동")[0].performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Failed to reorder rules").fetchSemanticsNodes().isNotEmpty() }
        val alphaTop = ui.onNodeWithText("Rule Alpha").fetchSemanticsNode().boundsInRoot.top
        val betaTop = ui.onNodeWithText("Rule Beta").fetchSemanticsNode().boundsInRoot.top
        ui.runOnIdle {
            val call = api.bodies.single { it.first == "PATCH /rules/reorder" }
            val ids = checkNotNull(call.second).getJSONArray("ids")
            assertEquals(listOf("b", "a"), (0 until ids.length()).map { ids.getString(it) })
            assertTrue("alpha should be restored above beta", alphaTop < betaTop)
        }
    }

    @Test fun rulesSieveEntryOpensSieveOnceAndReturnsToRules() {
        val rows = JSONArray().put(ruleRow("a", "Rule Alpha"))
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/rules" -> rows
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "rules-sieve") { RulesScreen(it, {}) }
        ui.waitUntil(5000) { ui.onAllNodesWithText("서버 필터").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("서버 필터를 사용하려면 IMAP 계정을 추가하세요.").assertExists()
        ui.runOnIdle { assertTrue(api.requests.isEmpty()) }
        ui.onNodeWithContentDescription("뒤로").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Rule Alpha").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("메일 규칙").assertExists()
        ui.runOnIdle { assertEquals(listOf("GET /rules"), api.requests) }
    }

    @Test fun ruleRunRequiresConfirmationAndPostsSelectedScope() {
        val rows = JSONArray().put(ruleRow("a", "Rule Alpha"))
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/rules" -> rows
                method == "POST" && path == "/rules/run" -> json("ok" to true, "started" to true)
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "rules-run") { RulesScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("규칙 실행").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("규칙 실행").performScrollTo().performClick()
        ui.onNodeWithText("활성 규칙을 실행할까요?").assertIsDisplayed()
        ui.runOnIdle { assertTrue(api.requests.none { it == "POST /rules/run" }) }
        ui.onNode(hasText("실행") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { api.requests.contains("POST /rules/run") }
        ui.waitUntil(5000) { ui.onAllNodesWithText("실행 중…").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle {
            assertEquals(0, api.bodies.single { it.first == "POST /rules/run" }.second?.length())
        }
    }

    @Test fun rulesRunEntryRevealsRunControlsWithoutStartingRun() {
        val rows = JSONArray().put(ruleRow("a", "Rule Alpha"))
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/rules" -> rows
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "rules-run") { RulesScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Rule Alpha").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("규칙 실행").performScrollTo().assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(api.requests.contains("GET /rules"))
            assertTrue(api.requests.none { it.startsWith("POST /rules/run") })
        }
    }

    @Test fun spamBlockedEntryOpensBlocklistDirectly() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/spam/status" -> spamStatus()
                method == "GET" && path == "/block-list" ->
                    JSONArray().put(json("id" to "1", "email_address" to "blocked@example.org"))
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "spam-blocked") { SpamScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("blocked@example.org").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("차단한 주소").assertExists()
        ui.runOnIdle { assertTrue(api.requests.contains("GET /block-list")) }
    }

    @Test fun spamLearningEntryOpensModelSettingsWithoutSaving() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/spam/status" -> spamStatus()
                method == "GET" && path == "/spam/decay-threshold" -> json("decayThresholdDays" to 90)
                method == "GET" && path == "/spam/thresholds" ->
                    json("spamThreshold" to 0.85, "autoMoveThreshold" to 0.95)
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "spam-learning") { SpamScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("스팸 판정 기준").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("학습 및 판정 기준").assertExists()
        ui.runOnIdle {
            assertTrue(api.requests.none { it.startsWith("PATCH") || it.startsWith("POST") })
        }
    }

    @Test fun spamFilterEntryOpensAccountListOnSpamPage() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/spam/status" -> spamStatus()
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "spam-filter") { SpamScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("스팸 필터 사용").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("스팸 관리").assertExists()
        ui.runOnIdle { assertEquals(listOf("GET /spam/status"), api.requests) }
    }

    @Test fun categoryEntriesOpenTheExistingCategoriesPage() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/categories/sources" -> json("sources" to JSONArray(),
                    "builtinSets" to JSONArray(listOf("social_networks", "developer_platforms")))
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "categories-social") { CategoryScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("소셜 발신자 목록").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("카테고리").assertExists()
        ui.onNodeWithText("소셜 발신자 목록").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("모든 계정 자동 분류").assertExists()
        ui.runOnIdle { assertEquals(listOf("GET /categories/sources"), api.requests) }
    }

    @Test fun categoryGlobalEntryOpensCategoriesPage() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/categories/sources" -> json("sources" to JSONArray(),
                    "builtinSets" to JSONArray())
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "categories-global") { CategoryScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("모든 계정 자동 분류").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("카테고리").assertExists()
        ui.runOnIdle { assertEquals(listOf("GET /categories/sources"), api.requests) }
    }

    @Test fun categoryAccountsEntryOpensCategoriesPage() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/categories/sources" -> json("sources" to JSONArray(),
                    "builtinSets" to JSONArray())
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "categories-accounts") { CategoryScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("모든 계정 자동 분류").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("카테고리").assertExists()
        ui.runOnIdle { assertEquals(listOf("GET /categories/sources"), api.requests) }
    }

    @Test fun blocklistAddsLowercasedAddressThenRemovesAfterConfirm() {
        val entries = JSONArray()
        val api = Fixture { method, path, body ->
            when {
                method == "GET" && path == "/block-list" -> JSONArray(entries.toString())
                method == "POST" && path == "/block-list" -> {
                    val address = checkNotNull(body).getString("emailAddress")
                    val row = json("id" to "1", "email_address" to address)
                    entries.put(0, row)
                    row
                }
                method == "DELETE" && path == "/block-list/1" -> {
                    entries.remove(0)
                    JSONObject("{\"ok\":true}")
                }
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api) { BlocklistScreen(it, {}) }
        ui.waitUntil(5000) { ui.onAllNodesWithText("차단한 주소가 없습니다.").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("User@Example.org")
        ui.onNodeWithText("주소 차단").performClick()
        ui.onNodeWithText("이 주소를 차단할까요?").assertIsDisplayed()
        ui.onNode(hasText("차단") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("user@example.org").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle {
            assertEquals("user@example.org",
                api.bodies.single { it.first == "POST /block-list" }.second?.str("emailAddress"))
        }
        ui.onNodeWithText("차단 해제").performClick()
        ui.onNodeWithText("차단을 해제할까요?").assertIsDisplayed()
        ui.onNode(hasText("해제") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { api.requests.contains("DELETE /block-list/1") }
        ui.waitUntil(5000) { ui.onAllNodesWithText("user@example.org").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun spamMasterSwitchRequiresPostAndRefreshesStatus() {
        var enabled = false
        val api = Fixture { method, path, body ->
            when {
                method == "GET" && path == "/spam/status" -> json(
                    "masterEnabled" to enabled, "trainingRecords" to 0, "maturity" to "insufficient",
                    "decayThresholdDays" to 90
                )
                method == "POST" && path == "/spam/enable" -> {
                    enabled = checkNotNull(body).optBoolean("enabled")
                    json("enabled" to enabled)
                }
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api) { SpamScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("스팸 필터 사용").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("스팸 필터 사용").performScrollTo().performClick()
        ui.waitUntil(10000) { api.requests.contains("POST /spam/enable") }
        ui.runOnIdle {
            assertTrue(api.bodies.single { it.first == "POST /spam/enable" }.second?.optBoolean("enabled") == true)
            assertTrue(api.requests.count { it == "GET /spam/status" } >= 2)
        }
    }

    @Test fun webhooksPolicyEntryOpensAdminPolicyWithoutLoadingUserWebhook() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/webhooks/admin" ->
                    json("enabled" to true, "allowedOrigins" to JSONArray(listOf("https://alerts.example.org")))
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api, "webhooks-policy", json("id" to "me", "isAdmin" to true)) { WebhooksScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("웹훅 사용 허용").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("서버 웹훅 정책").assertExists()
        ui.runOnIdle { assertEquals(listOf("GET /webhooks/admin"), api.requests) }
    }

    @Test fun cleanupShowsOnlyObservedPromotionKeywords() {
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path.startsWith("/mail/mailbox-usage") -> json(
                    "accountId" to "acct", "inboxTotal" to 10, "bulkTotal" to 4, "archiveAvailable" to true,
                    "tier1Senders" to JSONArray(),
                    "tier2Keywords" to JSONArray(listOf(
                        json("keyword" to "sale", "count" to 2),
                        json("keyword" to "deal", "count" to 0)
                    ))
                )
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api) { mail -> FolderUsage(mail, json("id" to "acct", "email_address" to "me@example.org")) {} }
        ui.waitUntil(10000) { ui.onAllNodesWithText("sale  2개").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("deal  0개").assertDoesNotExist()
    }

    @Test fun webhookSaveRefetchesSavedSettingsAfterPut() {
        var saved = false
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/webhooks" -> json(
                    "available" to true, "enabled" to true, "format" to "ntfy",
                    "urlConfigured" to true, "tokenConfigured" to false,
                    "includeSender" to false, "includeSubject" to saved, "includeLink" to false,
                    "linkAvailable" to true, "failures" to 0, "lastError" to ""
                )
                method == "PUT" && path == "/webhooks" -> {
                    saved = true
                    json("available" to true, "enabled" to true, "format" to "ntfy",
                        "urlConfigured" to true, "tokenConfigured" to false,
                        "includeSender" to false, "includeSubject" to true, "includeLink" to false,
                        "linkAvailable" to true, "failures" to 0, "lastError" to "")
                }
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api) { WebhooksScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("메일 제목").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("메일 제목").performScrollTo().performClick()
        ui.onNodeWithText("변경 사항 저장").performScrollTo().performClick()
        ui.onNodeWithText("웹훅 설정을 저장할까요?").assertIsDisplayed()
        ui.onNode(hasText("저장") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { api.requests.count { it == "GET /webhooks" } >= 2 }
        ui.runOnIdle {
            val put = api.bodies.single { it.first == "PUT /webhooks" }
            assertTrue(checkNotNull(put.second).optBoolean("includeSubject"))
            assertTrue(api.requests.indexOf("PUT /webhooks") < api.requests.lastIndexOf("GET /webhooks"))
        }
    }

    @Test fun webhookDeleteConfirmsRefetchesAndRemovesEntry() {
        var deleted = false
        val api = Fixture { method, path, _ ->
            when {
                method == "GET" && path == "/webhooks" -> json(
                    "available" to true, "enabled" to true, "format" to "ntfy",
                    "urlConfigured" to !deleted, "tokenConfigured" to false,
                    "includeSender" to false, "includeSubject" to false, "includeLink" to false,
                    "linkAvailable" to true, "failures" to 0, "lastError" to ""
                )
                method == "DELETE" && path == "/webhooks" -> {
                    deleted = true
                    JSONObject("{\"ok\":true}")
                }
                else -> error("Unexpected $method $path")
            }
        }
        setScreen(api) { WebhooksScreen(it, {}) }
        ui.waitUntil(10000) { ui.onAllNodesWithText("웹훅 삭제").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("웹훅 삭제").performScrollTo().performClick()
        ui.onNodeWithText("웹훅을 삭제할까요?").assertIsDisplayed()
        ui.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) { api.requests.count { it == "GET /webhooks" } >= 2 }
        ui.waitUntil(5000) { ui.onAllNodesWithText("웹훅 삭제").fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle {
            assertEquals(1, api.requests.count { it == "DELETE /webhooks" })
            assertTrue(api.requests.indexOf("DELETE /webhooks") < api.requests.lastIndexOf("GET /webhooks"))
        }
    }
}
