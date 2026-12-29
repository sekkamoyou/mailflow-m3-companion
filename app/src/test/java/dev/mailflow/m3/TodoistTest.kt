package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class TodoistTest {
    @Test fun linksRequireOptInAndTaskUsesServerFieldNames() {
        val task = todoistPayload(" Task ", "Private", "Project", setOf("travel"), 3, "2027-01-23", null, "<test@demo.invalid>")
        assertEquals("Task", task.str("content"))
        assertEquals("Private", task.str("description"))
        assertEquals("Project", task.str("project_id"))
        assertEquals("2027-01-23", task.str("due_date"))
        assertEquals("travel", task.getJSONArray("labels").getString(0))
        assertFalse(task.toString().contains("demo.invalid"))
        val linked = todoistPayload("Task", "", "", emptySet(), 1, "", "https://mail.example.org", "<a+b>")
        assertTrue(linked.str("description").contains("https://mail.example.org/?m=%3Ca%2Bb%3E"))
        assertFalse(linked.has("labels"))
    }

    @Test fun badDatesAndMissingTitleFailBeforeCreatingAnything() {
        assertThrows(IllegalArgumentException::class.java) {
            todoistPayload("Task", "", "", emptySet(), 1, "2026-02-29", null, "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            todoistPayload(" ", "", "", emptySet(), 1, "", null, "")
        }
    }
}
