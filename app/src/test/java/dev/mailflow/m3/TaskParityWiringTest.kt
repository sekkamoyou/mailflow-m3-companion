package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import org.json.JSONObject

class TaskParityWiringTest {
    @Test fun ruleFormForSenderUsesNameWithAddressConditionAndKeepsFallback() {
        val named = ruleFormForSender(" Studio@Example.org ", " Design Studio ")
        assertEquals("Design Studio", named.name)
        val condition = named.conditions.single()
        assertEquals("equals", condition.operator)
        assertEquals("Studio@Example.org", condition.value)

        val fallback = ruleFormForSender(" Studio@Example.org ")
        assertEquals("Studio@Example.org", fallback.name)
        assertEquals("equals", fallback.conditions.single().operator)
        assertEquals("Studio@Example.org", fallback.conditions.single().value)
        assertEquals(RuleForm(), ruleFormForSender("  ", "Name"))
    }

    @Test fun gtdRulePrefillMatchesEmailCaseInsensitivelyAndTrimsName() {
        GtdRulePrefill.remember(" Sender@Example.org ", " Sender Name ")
        assertEquals("Sender Name", GtdRulePrefill.nameFor("sender@example.org"))
        assertEquals("Sender Name", GtdRulePrefill.nameFor(" SENDER@example.org "))
        assertEquals("", GtdRulePrefill.nameFor("other@example.org"))
    }

    @Test fun gtdInboxDoneTracksOptimisticPendingRows() {
        GtdInboxDone.clear("row-test")
        assertFalse(GtdInboxDone.contains("row-test"))
        GtdInboxDone.mark("row-test")
        assertTrue(GtdInboxDone.contains("row-test"))
        GtdInboxDone.clear("row-test")
        assertFalse(GtdInboxDone.contains("row-test"))
    }

    @Test fun everyLanguageHasThePreviouslyMissingGtdLinkPdfAndSearchKeys() {
        val keys = listOf(
            "[MailFlow에서 보기]({1})",
            "PDF 페이지 {1}",
            "페이지를 표시할 수 없습니다.",
            "검색 중…"
        )
        val root = File("src/main/assets/i18n")
        val files = root.listFiles { file -> file.extension == "json" }.orEmpty()
        assertEquals(languageNames.keys - "ko", files.map { it.nameWithoutExtension }.toSet())
        for (file in files) {
            val words = JSONObject(file.readText())
            for (key in keys) {
                assertTrue("${file.name}: $key", words.has(key))
                assertTrue("${file.name}: $key", words.optString(key).isNotBlank())
            }
        }
    }
}
