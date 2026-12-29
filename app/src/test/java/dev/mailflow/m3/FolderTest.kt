package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class FolderTest {
    private val prefs = json(
        "hiddenFolders" to json("a" to JSONArray(listOf("Team.Private", "Finance")), "b" to JSONArray(listOf("Team"))),
        "folderOrder" to json("a" to JSONArray(listOf("Team", "INBOX", "Team.Private"))),
        "favoriteFolders" to JSONArray().put(json("accountId" to "a", "path" to "Team", "label" to "Work"))
            .put(json("accountId" to "b", "path" to "Team")))

    @Test fun hiddenAndNoSelectFoldersNeverLeakIntoDrawer() {
        val items = listOf("INBOX", "Other", "Team.Private", "Team", "Finance").map { json("path" to it) } +
            json("path" to "Container", "no_select" to true)
        assertEquals(listOf("Team", "INBOX", "Other"), orderedFolders(items, prefs, "a", false).map { it.str("path") })
        assertEquals(5, orderedFolders(items, prefs, "a", true).size)
        assertEquals(4, orderedFolders(items, prefs, "b", false).size)
    }

    @Test fun renameHonorsDelimiterAndAccountAndPreservesLabels() {
        val patch = renamedFolderPrefs(prefs, "a", "Team", "Office", ".")
        assertEquals("Office.Private", patch.getJSONObject("hiddenFolders").getJSONArray("a").getString(0))
        assertEquals("Team", patch.getJSONObject("hiddenFolders").getJSONArray("b").getString(0))
        assertEquals("Work", patch.getJSONArray("favoriteFolders").getJSONObject(0).str("label"))
        assertEquals("Team", patch.getJSONArray("favoriteFolders").getJSONObject(1).str("path"))
        assertEquals("Team", prefs.getJSONArray("favoriteFolders").getJSONObject(0).str("path"))
        assertEquals("Office", patch.getJSONObject("folderOrder").getJSONArray("a").getString(0))
    }

    @Test fun deletionRemovesOnlyExactFolderFromPreferences() {
        val patch = renamedFolderPrefs(prefs, "a", "Team", null, ".")
        assertFalse(patch.has("hiddenFolders"))
        assertEquals(1, patch.getJSONArray("favoriteFolders").length())
        assertEquals("b", patch.getJSONArray("favoriteFolders").getJSONObject(0).str("accountId"))
        assertEquals("Team.Private", patch.getJSONObject("folderOrder").getJSONArray("a").getString(1))
    }

    @Test fun systemAndExplicitlyMappedFoldersAreProtected() {
        val account = json("folder_mappings" to json("trash" to "Bin"))
        for (path in listOf("inbox", "Bin", "[Gmail]/All Mail", "Drafts", "Deleted Items")) {
            assertTrue(protectedFolder(json("path" to path), account))
        }
        assertTrue(protectedFolder(json("path" to "Junk box", "special_use" to "\\Junk"), account))
        assertFalse(protectedFolder(json("path" to "Project"), account))
    }

    @Test fun cleanupRequiresAccountSenderAndUniqueConfirmedIds() {
        val preview = json("accountId" to "a", "fromEmail" to "sender@example.org", "count" to 2,
            "ids" to JSONArray(listOf("m1", "m2")))
        fun ids() = validatedCleanupIds(preview, "a", "Sender@example.org")
        assertEquals(listOf("m1", "m2"), ids())
        assertThrows(IllegalArgumentException::class.java) { validatedCleanupIds(preview, "b", "sender@example.org") }
        assertThrows(IllegalArgumentException::class.java) { validatedCleanupIds(preview, "a", "other@example.org") }
        preview.put("count", 3)
        assertThrows(IllegalArgumentException::class.java) { ids() }
        preview.getJSONArray("ids").put("m1")
        assertThrows(IllegalArgumentException::class.java) { ids() }
    }
}
