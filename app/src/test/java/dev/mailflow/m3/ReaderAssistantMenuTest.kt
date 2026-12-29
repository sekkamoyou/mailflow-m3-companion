package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class ReaderAssistantMenuTest {
    @Test fun composeAssistantFollowsProviderPermissionAndEditorMode() {
        val enabled = json("enabled" to true, "features" to json("compose" to true))
        assertTrue(canOfferWriting(enabled, false, false))
        assertFalse(canOfferWriting(null, false, false))
        assertFalse(canOfferWriting(json("enabled" to false), false, false))
        assertFalse(canOfferWriting(json("enabled" to true, "features" to json("compose" to false)), false, false))
        assertFalse(canOfferWriting(enabled, true, false))
        assertFalse(canOfferWriting(enabled, false, true))
    }
}
