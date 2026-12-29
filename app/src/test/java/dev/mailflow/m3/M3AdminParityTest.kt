package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class M3AdminParityTest {
    @Test fun adminHomeSearchFindsRoutesByTitleSummaryAndKeywords() {
        assertEquals(listOf(AdminRoute.BACKUP), matchingAdminRoutes("백업"))
        assertEquals(listOf(AdminRoute.SMTP), matchingAdminRoutes("smtp"))
        assertEquals(listOf(AdminRoute.AI), matchingAdminRoutes("chatgpt"))
        assertEquals(listOf(AdminRoute.USERS), matchingAdminRoutes("사용자 관리"))
        assertTrue(matchingAdminRoutes("   ").isEmpty())
        assertTrue(matchingAdminRoutes("no-such-admin-setting").isEmpty())
        assertTrue(AdminRoute.entries.all { it in matchingAdminRoutes(it.id) })
    }

    @Test fun adminHomeGroupsStayContiguousAndCoverEveryRoute() {
        val groups = AdminRoute.entries.map { it.group }
        val runs = groups.filterIndexed { i, group -> i == 0 || group != groups[i - 1] }
        assertEquals(groups.distinct(), runs)
        assertEquals(AdminRoute.entries.size, AdminRoute.entries.map { it.id }.distinct().size)
        assertEquals(listOf(AdminHomeGroup.ADMIN, AdminHomeGroup.AI_EXTENSIONS, AdminHomeGroup.ABOUT), groups.distinct())
        assertTrue(AdminRoute.entries.all { it.breadcrumb.contains(it.title) })
    }

    @Test fun oidcCallbackBaseMismatchComparesOriginsOnly() {
        assertEquals("https://mail.example.org", appOrigin("https://mail.example.org/auth/path"))
        assertEquals("https://mail.example.org:8443", appOrigin("https://MAIL.example.org:8443/"))
        assertEquals("https://mail.example.org", appOrigin("https://mail.example.org:443/"))
        assertNull(appOrigin("not a url"))
        assertFalse(oidcAppUrlMismatch("https://mail.example.org", "https://mail.example.org"))
        assertFalse(oidcAppUrlMismatch("https://mail.example.org:443", "https://mail.example.org/"))
        assertFalse(oidcAppUrlMismatch("", "https://mail.example.org"))
        assertTrue(oidcAppUrlMismatch("https://mail.example.org", "https://other.example.org"))
        assertTrue(oidcAppUrlMismatch("https://mail.example.org", "http://mail.example.org"))
    }

    @Test fun ruleFieldChangeLimitsRegexToHeadersAndResetsSpecialValues() {
        val headerRegex = RuleCondition("header", "regex", "^List", "X-List")
        val subject = ruleConditionForField(headerRegex, "subject")
        assertEquals("subject", subject.field)
        assertEquals("contains", subject.operator)
        assertEquals("^List", subject.value)
        assertEquals("", subject.header)

        val switchedToHeader = ruleConditionForField(RuleCondition("subject", "starts_with", "hello"), "header")
        assertEquals("starts_with", switchedToHeader.operator)
        assertEquals("hello", switchedToHeader.value)

        val read = ruleConditionForField(RuleCondition("subject", "contains", "abc"), "read_status")
        assertEquals("unread", read.value)
        assertEquals("", ruleConditionForField(RuleCondition("read_status", value = "read"), "from").value)
        assertEquals("read", ruleConditionForField(RuleCondition("read_status", value = "read"), "read_status").value)
        val attachment = ruleConditionForField(read, "has_attachment")
        assertEquals("", attachment.value)
        val from = ruleConditionForField(attachment, "from")
        assertEquals("", from.value)
        assertEquals("contains", from.operator)
    }
}
