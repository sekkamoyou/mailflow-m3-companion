package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class SettingsResultRoutingTest {
    private val index = settingsIndex(isAdmin = true, isDemo = false)

    @Test fun adminSearchEntriesPreserveEveryDistinctDestination() {
        val expected = mapOf("users" to AdminRoute.USERS, "invites" to AdminRoute.INVITES,
            "events" to AdminRoute.EVENTS, "policy" to AdminRoute.POLICY,
            "oidc" to AdminRoute.OIDC, "oauth" to AdminRoute.OAUTH, "smtp" to AdminRoute.SMTP,
            "ai" to AdminRoute.AI, "backup" to AdminRoute.BACKUP, "about" to AdminRoute.ABOUT)
        val subpages = index.filter { it.id.startsWith("admin-") }
        assertEquals(expected.keys, subpages.map { it.id.removePrefix("admin-") }.toSet())
        for (entry in subpages) {
            assertEquals(SettingsDestination.Page(Page.ADMIN), entry.destination)
            assertEquals(expected.getValue(entry.id.removePrefix("admin-")), settingsAdminRoute(entry.id))
            assertTrue(entry.adminOnly)
            assertFalse(entry.availableTo(json("isAdmin" to true), demo = true))
            assertFalse(entry.availableTo(json("isAdmin" to false), demo = false))
            assertTrue(entry.availableTo(json("isAdmin" to true), demo = false))
        }
        assertNull(settingsAdminRoute("admin"))
        assertNull(settingsAdminRoute("accounts-oauth"))
        assertNull(settingsAdminRoute("admin-unknown"))
    }

    @Test fun passwordMenuFollowsTheSignedInIdentityAndOauthHasItsOwnPage() {
        val password = index.single { it.id == "profile-password" }
        assertFalse(password.availableTo(json("hasPassword" to false), false))
        assertTrue(password.availableTo(json("hasPassword" to true), false))
        assertFalse(password.availableTo(json("hasPassword" to true), true))
        assertEquals(SettingsDestination.Page(Page.OAUTH), index.single { it.id == "accounts-oauth" }.destination)
        val userIndex = settingsIndex(false, false)
        assertTrue(userIndex.none { it.adminOnly || it.id.startsWith("admin-") })
    }
}
