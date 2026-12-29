package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class RowParityTagsTest {
    @Test fun tagNameAndColorValidationFollowApiBounds() {
        assertTrue(validTagName("Project"))
        assertTrue(validTagName("  Project  "))
        assertFalse(validTagName(""))
        assertFalse(validTagName("   "))
        assertFalse(validTagName("x".repeat(81)))
        assertTrue(validTagName("x".repeat(80)))
        assertFalse(validTagName("bad\nname"))
        assertFalse(validTagName("bad\u0000name"))

        assertTrue(validTagColor("#3B82F6"))
        assertTrue(validTagColor("#abcdef"))
        assertFalse(validTagColor("3b82f6"))
        assertFalse(validTagColor("#12345"))
        assertFalse(validTagColor("#1234567"))
        assertFalse(validTagColor("#gggggg"))
    }

    @Test fun tagColorNormalizationAndPayloadNeverDropsValidation() {
        assertEquals("#3B82F6", normalizeTagColor("3B82F6"))
        assertEquals("#ABCDEF", normalizeTagColor("#ABCDEF"))
        assertNull(normalizeTagColor(""))
        assertNull(normalizeTagColor("#12"))
        assertNull(normalizeTagColor("blue"))

        val withColor = tagDefinitionPayload("  Project  ", "#3b82f6")
        assertNotNull(withColor)
        assertEquals("Project", withColor!!.getString("name"))
        assertEquals("#3b82f6", withColor.getString("color"))

        val nameOnly = tagDefinitionPayload("Work", null)
        assertNotNull(nameOnly)
        assertEquals("Work", nameOnly!!.getString("name"))
        assertFalse(nameOnly.has("color"))

        assertNull(tagDefinitionPayload("", "#3b82f6"))
        assertNull(tagDefinitionPayload("x".repeat(81), "#3b82f6"))
        assertNull(tagDefinitionPayload("Project", "blue"))
        // Creating a definition carries only name/color; it never applies a tag to a message.
        val payload = tagDefinitionPayload("Project", "#3b82f6")!!
        assertEquals(setOf("name", "color"), payload.keys().asSequence().toSet())
    }

    @Test fun tagSwatchPaletteAndRevisionStateStayBounded() {
        assertEquals(8, tagColorSwatches.size)
        assertTrue(tagColorSwatches.any { it.first == "#188038" && it.second == "초록" })
        assertTrue(tagColorSwatches.all { validTagColor(it.first) && it.second.isNotBlank() })
        assertTrue(tagColorSwatches.map { it.second }.distinct().size == tagColorSwatches.size)
        val state = TagRevisionState()
        assertEquals(0, state.revision)
        state.bump()
        state.bump()
        assertEquals(2, state.revision)
        assertEquals(TAG_DEFAULT_COLOR, normalizeTagColor(TAG_DEFAULT_COLOR))
    }
}
