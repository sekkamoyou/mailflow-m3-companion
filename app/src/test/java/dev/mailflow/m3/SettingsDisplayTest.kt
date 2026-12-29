package dev.mailflow.m3

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class SettingsDisplayTest {
    @Test fun themesAndAllSixPalettesSurviveAProfileRoundTrip() {
        val names = setOf("purple", "blue", "teal", "green", "orange", "rose")
        assertEquals(names, accents.keys)
        assertEquals(6, accents.values.map { it.light }.toSet().size)
        for (theme in listOf("system", "light", "dark")) for (name in names) {
            val config = json("shared" to json("theme" to theme, "colorPalette" to name))
            val saved = Appearance.parse(config)
            assertEquals(name, saved.palette)
            assertEquals(theme, saved.theme)
            assertEquals(theme == "dark", saved.useDarkTheme(false))
            assertEquals(theme != "light", saved.useDarkTheme(true))
        }
    }

    @Test fun allLanguageChoicesResolveBackToTheSameCatalog() {
        assertEquals(setOf("ko", "en", "cs", "de", "fr", "es", "it", "ru", "pl", "ptBR", "zhCN"), languageNames.keys)
        for (code in languageNames.keys) {
            assertEquals(code, supportedLanguage(Locale.forLanguageTag(languageTag(code))))
        }
        assertNull(supportedLanguage(Locale.forLanguageTag("zh-Hant")))
    }

    @Test fun automaticAndExplicitClockFormatsApplyToReceivedMail() {
        val date = LocalDate.of(2025, 6, 11).atTime(14, 7).atZone(ZoneId.systemDefault()).toInstant().toString()
        assertTrue(messageDate(date, true, "12").endsWith("오후 2:07"))
        assertTrue(messageDate(date, true, "24").endsWith("14:07"))
        assertEquals(messageDate(date, true, "12"), messageDate(date, true, "auto"))
    }

    @Test fun compactReaderShowsTheSameActionOrderRegardlessOfHowManyFitOnTheToolbar() {
        val order = listOf("read", "aiReply", "forward", "move", "star", "spam", "ham", "todoist",
            "headers", "print", "dark", "eml", "delete", "tools")
        for (width in listOf(320f, 390f, 600f)) {
            val toolbar = M3_READER_SHORTCUT_KEYS.take(m3ReaderShortcutSlots(m3ReaderToolbarAvailableDp(width)))
            val rest = order - toolbar.toSet()
            assertEquals(rest, rest.reversed().sortedBy(::readerMenuRank))
        }
    }
}
