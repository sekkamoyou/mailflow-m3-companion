package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale

class ParityTest {
    @Test fun allLanguagesKeepEveryPlaceholderAndLineBreak() {
        val root = File("src/main/assets/i18n")
        fun bundle(code: String) = JSONObject(File(root, "$code.json").readText())
        val keys = bundle("en").keys().asSequence().toSet()
        assertTrue(keys.size > 1800)
        assertEquals(languageNames.keys - "ko", root.listFiles()!!.map { it.nameWithoutExtension }.toSet())
        val token = Regex("""\{[1-9][0-9]*\}""")
        fun slots(value: String) = token.findAll(value).map { it.value }.sorted().toList()
        for (language in languageNames.keys - "ko") {
            val words = bundle(language)
            assertEquals(keys, words.keys().asSequence().toSet())
            for (key in keys) {
                val value = words.getString(key)
                assertTrue("$language $key", value.isNotBlank())
                assertEquals("$language $key", slots(key), slots(value))
                assertEquals("$language $key", key.count { it == '\n' }, value.count { it == '\n' })
            }
        }
        assertEquals("{1} / {2}", formatMessage("{2} / {1}", arrayOf("{2}", "{1}")))
        assertEquals("zhCN", supportedLanguage(Locale.SIMPLIFIED_CHINESE))
        assertNull(supportedLanguage(Locale.TRADITIONAL_CHINESE))
        assertEquals("ptBR", supportedLanguage(Locale.forLanguageTag("pt-PT")))
        assertEquals("pt-BR", languageTag("ptBR"))
        assertTrue(translationRequest(listOf("Test"), Locale.FRENCH).toString().contains("French"))
    }

    @Test fun layoutKeysAreSharedWithWebAndHaveSizeFallbacks() {
        assertEquals(setOf("compact", "comfortable", "wide", "list", "vertical", "focused"), layouts.keys)
        assertEquals("wide", mailLayout("spacious"))
        assertEquals("comfortable", mailLayout("unknown"))
        assertEquals(Split.NONE, mailSplit("list", 1100f, 800f))
        assertEquals(Split.NONE, mailSplit("vertical", 360f, 520f))
        assertEquals(Split.STACKED, mailSplit("vertical", 400f, 840f))
        assertEquals(Split.SIDE, mailSplit("wide", 1080f, 680f))
    }

    @Test fun paginationDoesNotTruncateAfterRefreshOrLeaveEmptyLastPage() = runBlocking {
        val calls = mutableListOf<Pair<Int,Int>>()
        var count = 654
        suspend fun fetch(offset: Int, length: Int): JSONObject {
            calls.add(offset to length)
            val items = (offset until minOf(count, offset + length)).map { json("id" to it.toString()) }
            return json("messages" to JSONArray(items))
        }
        val loaded = loadMailRange(0, 630, 200, false, ::fetch)
        assertEquals(630, loaded.rows.size)
        assertEquals(629.toString(), loaded.rows.last().id)
        assertTrue(loaded.more)
        assertEquals(listOf(0 to 200, 200 to 200, 400 to 200, 600 to 30), calls)
        val last = loadMailRange(650, 25, 200, true, ::fetch)
        assertEquals(4, last.rows.size)
        assertFalse(last.more)
        count = 650
        val previous = loadMailRange(650, 25, 200, true, ::fetch)
        assertEquals(625, previous.start)
        assertEquals(25, previous.rows.size)
        assertFalse(previous.more)
    }

    @Test fun searchUsesTheSelectedImapFolderAndPreservesQuotedTerms() {
        val scoped = MailQuery("abc", "Team & Design", "subject:\"Hi there\"", inFolder = true)
        assertTrue(scoped.path(0).contains("folder=Team%20%26%20Design"))
        assertFalse(scoped.copy(inFolder = false).path(0).contains("folder="))
        assertFalse(scoped.copy(account = "").path(0).contains("folder="))
        assertEquals(listOf("in:all", "subject:Hi \"colleague\"", "from:john"),
            sampleSearchTerms("""in:all subject:"Hi \"colleague\"" from:john"""))
    }

    @Test fun folderTreeUsesAccountDelimiterAndSeparatesCollapseState() {
        val rows = listOf("Projects","Projects.Team","Projects.Team.Mail","Other/Folder").map {
            json("path" to it,"delimiter" to ".")
        }
        assertEquals(listOf(0,1,2,0), drawerFolders(rows,"a",json()).map { it.level })
        val prefs = json("collapsedFolders" to JSONArray().put("a:Projects"))
        assertEquals(listOf("Projects","Other/Folder"), drawerFolders(rows,"a",prefs).map { it.path })
        assertEquals(4, drawerFolders(rows,"b",prefs).size)
    }

    @Test fun attachmentReminderHonorsTheLanguageOfTheMessage() {
        for (text in listOf("첨부합니다", "I've attached the file", "Bitte im Anhang", "见附件", "Voir pièce jointe"))
            assertTrue(text, mentionsAttachment(text))
        assertFalse(mentionsAttachment("Hello from the studio"))
    }
}
