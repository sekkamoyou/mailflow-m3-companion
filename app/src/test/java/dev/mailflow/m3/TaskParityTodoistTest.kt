package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class TaskParityTodoistTest {
    @Test fun defaultPriorityIsOmittedAndHigherPrioritiesAreSent() {
        val normal = todoistPayload("Task", "", "", emptySet(), 1, "", null, "")
        assertFalse(normal.has("priority"))
        val urgent = todoistPayload("Task", "", "", emptySet(), 4, "", null, "")
        assertEquals(4, urgent.getInt("priority"))
        assertThrows(IllegalArgumentException::class.java) {
            todoistPayload("Task", "", "", emptySet(), 0, "", null, "")
        }
    }

    @Test fun emptyOptionalFieldsAreOmittedAndLinkOnlyNeedsOriginAndReference() {
        val plain = todoistPayload(" Task ", "  memo  ", "  ", emptySet(), 2, "", null, "")
        assertEquals("Task", plain.str("content"))
        assertEquals("memo", plain.str("description"))
        assertEquals(2, plain.getInt("priority"))
        assertFalse(plain.has("project_id"))
        assertFalse(plain.has("labels"))
        assertFalse(plain.has("due_date"))
        val linked = todoistPayload("Task", "memo", "", emptySet(), 1, "", "https://mail.example.org", "<id@x>")
        assertTrue(linked.str("description").startsWith("memo\n\n["));
        assertTrue(linked.str("description").contains("https://mail.example.org/?m=%3Cid%40x%3E"))
        val noRef = todoistPayload("Task", "memo", "", emptySet(), 1, "", "https://mail.example.org", "")
        assertEquals("memo", noRef.str("description"))
        val noOrigin = todoistPayload("Task", "memo", "", emptySet(), 1, "", null, "<id@x>")
        assertEquals("memo", noOrigin.str("description"))
    }

    @Test fun dueDateCalendarConversionsRoundTripInUtc() {
        val millis = todoistDateToMillis("2027-01-23")
        assertNotNull(millis)
        assertEquals("2027-01-23", todoistMillisToDate(millis))
        assertNull(todoistDateToMillis("2026-02-29"))
        assertEquals("", todoistMillisToDate(null))
        val payload = todoistPayload("Task", "", "", emptySet(), 1, "2027-01-23", null, "")
        assertEquals("2027-01-23", payload.str("due_date"))
        assertThrows(IllegalArgumentException::class.java) {
            todoistPayload("Task", "", "", emptySet(), 1, "2027-13-01", null, "")
        }
    }
}
