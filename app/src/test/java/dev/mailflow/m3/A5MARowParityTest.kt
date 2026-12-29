package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A5MARowParityTest {
    private fun folder(path: String, name: String, specialUse: String = "", delimiter: String = "/") =
        json("path" to path, "name" to name, "special_use" to specialUse, "delimiter" to delimiter)

    private val account = json(
        "id" to "a",
        "folder_mappings" to json("sent" to "Gesendet", "archive" to "Archive")
    )

    @Test fun rowClassificationShowsCategoryFirstAndCountsOverflow() {
        val folders = listOf(
            folder("INBOX", "Inbox", "\\Inbox"),
            folder("Gesendet", "Gesendet", "\\Sent"),
            folder("Projects", "Projects"),
            folder("Personal.Insurance", "Insurance", delimiter = ".")
        )
        val message = json(
            "id" to "m1", "account_id" to "a", "folder" to "INBOX", "category" to "newsletter",
            "folder_paths" to JSONArray().put("INBOX").put("Gesendet").put("Projects").put("Personal.Insurance")
        )
        val result = rowClassification(message, folders, account)
        assertEquals(listOf(tr("뉴스레터")), result.labels)
        assertEquals(listOf(tr("뉴스레터")), result.titles)
        assertEquals(3, result.overflow)
    }

    @Test fun rowClassificationShowsOtherFoldersWithParentAndNoCurrentFolder() {
        val folders = listOf(
            folder("INBOX", "Inbox", "\\Inbox"),
            folder("Projects", "Projects"),
            folder("Personal.Insurance", "Insurance", delimiter = ".")
        )
        val message = json(
            "id" to "m2", "account_id" to "a", "folder" to "INBOX",
            "folder_paths" to JSONArray().put("INBOX").put("Projects").put("Personal.Insurance")
        )
        val result = rowClassification(message, folders, account)
        assertEquals(listOf("Projects", "Insurance"), result.labels)
        assertEquals(listOf("Projects", "Personal / Insurance"), result.titles)
        assertEquals(0, result.overflow)

        val onlyCurrent = rowClassification(
            json("id" to "m3", "account_id" to "a", "folder" to "INBOX",
                "folder_paths" to JSONArray().put("INBOX")),
            folders, account
        )
        assertTrue(onlyCurrent.labels.isEmpty())
        assertEquals(0, onlyCurrent.overflow)
    }

    @Test fun rowClassificationDropsAllMailAndMatchesWebEmptyPathList() {
        val folders = listOf(
            folder("INBOX", "Inbox", "\\Inbox"),
            folder("[Gmail]/All Mail", "All Mail", "\\All"),
            folder("Work", "Work")
        )
        val message = json(
            "id" to "m4", "account_id" to "a", "folder" to "INBOX",
            "folder_paths" to JSONArray().put("INBOX").put("[Gmail]/All Mail").put("Work")
        )
        assertEquals(listOf("Work"), rowClassification(message, folders, account).labels)

        val emptyPaths = json(
            "id" to "m5", "account_id" to "a", "folder" to "INBOX",
            "folder_paths" to JSONArray()
        )
        assertTrue(rowClassification(emptyPaths, folders, account).labels.isEmpty())
    }

    @Test fun rowClassificationPrefersMappedRoleLabelUnlessAnotherFolderOwnsIt() {
        val folders = listOf(
            folder("INBOX", "Inbox", "\\Inbox"),
            folder("Gesendet", "Gesendet", "\\Sent"),
            folder("Sent", "Sent", "\\Sent")
        )
        val message = json(
            "id" to "m6", "account_id" to "a", "folder" to "INBOX", "category" to "primary",
            "folder_paths" to JSONArray().put("INBOX").put("Gesendet")
        )
        val result = rowClassification(message, folders, account)
        // Mapped path Gesendet owns the role label, so the duplicate flagged folder keeps the role.
        assertEquals(listOf(tr("기본"), folderName("role:sent")), result.labels)
        assertEquals(0, result.overflow)
    }

    @Test fun lastViewedHighlightIsDesktopOnlyAndSkipsOpenOrExpandedRows() {
        assertTrue(rowsMatchLastViewed(mobile = false, current = false, expanded = false, lastViewed = true))
        assertFalse(rowsMatchLastViewed(mobile = true, current = false, expanded = false, lastViewed = true))
        assertFalse(rowsMatchLastViewed(mobile = false, current = true, expanded = false, lastViewed = true))
        assertFalse(rowsMatchLastViewed(mobile = false, current = false, expanded = true, lastViewed = true))
        assertFalse(rowsMatchLastViewed(mobile = false, current = false, expanded = false, lastViewed = false))
    }

    private fun folderForMove(path: String, name: String = path, delimiter: String = "/") =
        json("path" to path, "name" to name, "delimiter" to delimiter)

    @Test fun moveFolderSearchMatchesNormalizedPathAcrossDelimiters() {
        val folders = listOf(
            folderForMove("INBOX", "Inbox"),
            folderForMove("Personal.Insurance", "Insurance", delimiter = "."),
            folderForMove("Work.Insurance", "Insurance", delimiter = "."),
            folderForMove("Other", "Other", delimiter = ".")
        )
        val dot = moveOptions(folders, JSONObject(), "a", setOf("INBOX"), "personal/insurance")
        assertEquals(listOf("Personal.Insurance"), dot.map { it.path })
        assertEquals("Personal", dot.single().parent)

        val both = moveOptions(folders, JSONObject(), "a", setOf("INBOX"), "INSURANCE")
        assertEquals(listOf("Personal.Insurance", "Work.Insurance"), both.map { it.path })

        val spaced = moveOptions(folders, JSONObject(), "a", setOf("INBOX"), "Work.Insurance")
        assertEquals(listOf("Work.Insurance"), spaced.map { it.path })
    }
}
