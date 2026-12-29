package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class NotificationArchiveRetryTest {
    @Test fun archiveOutcomeSeparatesSuccessFromRetryableFailures() {
        assertNull(archiveFailureKind(AlertArchiveResult.ARCHIVED))
        assertEquals(ArchiveFailureKind.NO_ARCHIVE_FOLDER, archiveFailureKind(AlertArchiveResult.NO_ARCHIVE_FOLDER))
        assertEquals(ArchiveFailureKind.SERVER, archiveFailureKind(AlertArchiveResult.OPEN))
    }

    @Test fun archiveFailureCopyIsInformativeRetryableAndFreeOfMessageContent() {
        val title = archiveFailureTitle()
        val noArchive = archiveFailureText(ArchiveFailureKind.NO_ARCHIVE_FOLDER)
        val server = archiveFailureText(ArchiveFailureKind.SERVER)
        val public = archiveFailurePublicText()
        assertTrue(title.isNotBlank())
        assertTrue(noArchive.contains("다시 시도"))
        assertTrue(server.contains("다시 시도"))
        assertNotEquals(noArchive, server)
        assertEquals("다시 시도", archiveFailureRetryLabel())
        assertTrue(public.isNotBlank())
        assertTrue(public.contains("다시 시도"))
        listOf(title, noArchive, server, public).forEach { text ->
            assertFalse(text.contains("@"))
            assertFalse(text.contains("alice@example.org"))
            assertFalse(text.contains("private sender"))
            assertFalse(text.contains("private subject"))
        }
    }

    @Test fun archiveActionKeyScopesSlotAndMessage() {
        assertEquals(archiveActionKey("slot-a", "msg-1"), archiveActionKey("slot-a", "msg-1"))
        assertNotEquals(archiveActionKey("slot-a", "msg-1"), archiveActionKey("slot-b", "msg-1"))
        assertNotEquals(archiveActionKey("slot-a", "msg-1"), archiveActionKey("slot-a", "msg-2"))
    }
}
