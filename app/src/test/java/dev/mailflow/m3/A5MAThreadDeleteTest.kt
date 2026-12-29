package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class A5MAThreadDeleteTest {
    private val accounts = listOf(
        json(
            "id" to "a", "email_address" to "me@a.invalid", "enabled" to true,
            "folder_mappings" to json(
                "sent" to "Sent", "drafts" to "Drafts", "spam" to "Junk", "trash" to "Trash"
            )
        ),
        json("id" to "b", "email_address" to "me@b.invalid", "enabled" to true),
        json("id" to "off", "email_address" to "me@off.invalid", "enabled" to false)
    )

    private fun row(id: String, folder: String = "INBOX", account: String = "a", extra: JSONObject.() -> Unit = {}) =
        json("id" to id, "account_id" to account, "folder" to folder, "from_email" to "friend@example.invalid")
            .apply(extra)

    private val rows = listOf(
        row("inbox"),
        row("sent", "Sent"),
        row("draft", "Drafts"),
        row("draft-in-inbox", "INBOX").apply { put("is_draft", true) },
        row("junk", "Junk"),
        row("trash", "Trash"),
        row("marked", "INBOX.Trash").apply { put("in_trash", true) },
        row("other", "INBOX", "b"),
        row("disabled", "INBOX", "off")
    )

    private fun scope(anchor: String, unified: Boolean = false) =
        ThreadScope("<thread@example.invalid>", anchor, if (unified) "" else "a", "INBOX", unified)

    @Test fun deleteFromInboxLeavesTrashSpamDraftsAndOtherAccountsApart() {
        val targets = scope("inbox").targets(rows, "delete", accounts, emptyMap())
        assertEquals(listOf("inbox", "sent"), targets.map { it.id })
    }

    @Test fun deleteOrMoveFromRecognizedTrashAndSpamTakesTheWholeConversation() {
        val folders = mapOf(
            "a" to listOf(
                json("path" to "INBOX.Trash", "name" to "Deleted", "special_use" to "\\Trash", "delimiter" to "/")
            )
        )
        val allNonDrafts = listOf("inbox", "sent", "junk", "trash", "marked", "other")
        val ownNonDrafts = listOf("inbox", "sent", "junk", "trash", "marked")
        assertEquals(allNonDrafts, scope("trash", unified = true).targets(rows, "delete", accounts, folders).map { it.id })
        assertEquals(allNonDrafts, scope("trash", unified = true).targets(rows, "move", accounts, folders).map { it.id })
        assertEquals(ownNonDrafts, scope("trash").targets(rows, "delete", accounts, folders).map { it.id })

        val junk = scope("junk", unified = true).targets(rows, "delete", accounts, folders)
        assertEquals(allNonDrafts, junk.map { it.id })

        // A folder special-use flag recognizes the marked copy as Trash even without a name mapping.
        val specialFolders = mapOf(
            "a" to listOf(json("path" to "INBOX.Trash", "name" to "Deleted", "special_use" to "\\Trash", "delimiter" to "/"))
        )
        val recognizedMarked = scope("marked").targets(rows, "delete", accounts, specialFolders)
        assertEquals(ownNonDrafts, recognizedMarked.map { it.id })
    }

    @Test fun markedInTrashCopyInUnknownFolderIsConservativelyScoped() {
        // The row only carries in_trash and its folder is not otherwise known as Trash. Deleting
        // it must not expand an expunge to unrelated folders until the folder is recognized.
        val targets = scope("marked").targets(rows, "delete", accounts, emptyMap())
        assertEquals(listOf("marked"), targets.map { it.id })
    }

    @Test fun draftAnchorTouchesOnlyDraftsWhileOrdinaryAnchorLeavesDraftsAlone() {
        assertEquals(
            listOf("draft", "draft-in-inbox"),
            scope("draft").targets(rows, "delete", accounts, emptyMap()).map { it.id }
        )
        assertEquals(
            listOf("inbox", "sent"),
            scope("inbox").targets(rows, "move", accounts, emptyMap()).map { it.id }
        )
        assertEquals(
            listOf("draft", "draft-in-inbox"),
            scope("draft").targets(rows, "move", accounts, emptyMap()).map { it.id }
        )
    }
}
