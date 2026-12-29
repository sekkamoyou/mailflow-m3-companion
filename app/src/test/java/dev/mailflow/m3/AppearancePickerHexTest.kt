package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class AppearancePickerHexTest {
    @Test fun normalizeMatchesWebValidation() {
        assertEquals("#aabbcc", normalizeHexColor(" #AaBbCc "))
        assertEquals("#123456", normalizeHexColor("#123456"))
        for (invalid in listOf("", "#fff", "#zzzzzz", "red", "#123456;}", "#12345678", "123456")) {
            assertNull(invalid, normalizeHexColor(invalid))
        }
    }

    @Test fun hsvRoundTripsPaletteAndCommonColors() {
        for (hex in listOf(
            "#6750a4", "#0061a4", "#006a6a", "#386a20", "#9c4300", "#984061",
            "#000000", "#ffffff", "#ff0000", "#00ff00", "#0000ff", "#123456", "#abcdef", "#7f7f7f", "#808080"
        )) {
            val parsed = HsvColor.fromHex(hex)
            assertNotNull(hex, parsed)
            assertEquals(hex, parsed!!.toHex())
        }
        assertEquals(0f, rgbToHsv(128, 128, 128).saturation, 0.0001f)
    }

    @Test fun knownRgbHsvConversionsAreStable() {
        val red = rgbToHsv(255, 0, 0)
        assertEquals(0f, red.hue, 0.001f)
        assertEquals(1f, red.saturation, 0.001f)
        assertEquals(1f, red.value, 0.001f)
        assertEquals(120f, rgbToHsv(0, 255, 0).hue, 0.001f)
        assertEquals(240f, rgbToHsv(0, 0, 255).hue, 0.001f)
        assertEquals(Triple(255, 0, 0), hsvToRgb(360f, 1f, 1f))
        assertEquals(Triple(0, 255, 0), hsvToRgb(120f, 1f, 1f))
        assertEquals(Triple(0, 0, 0), hsvToRgb(200f, 1f, 0f))
        assertEquals("#6750a4", rgbToHex(0x67, 0x50, 0xa4))
    }

    @Test fun initialHexUsesCustomOrNamedAccent() {
        assertEquals("#6750a4", appearanceInitialHex("purple"))
        assertEquals("#abcdef", appearanceInitialHex("#ABCDEF"))
        assertEquals("#6750a4", appearanceInitialHex("unknown"))
    }
}
