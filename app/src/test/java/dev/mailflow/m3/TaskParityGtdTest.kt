package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskParityGtdTest {
    @Test fun waitingMergesAcrossAccountsAndAgesFromOlderCopy() {
        val old = json("id" to "a1", "account_id" to "a", "message_id" to "<shared@x>", "date" to "2026-12-01T00:00:00Z",
            "is_read" to false, "subject" to "Shared")
        val newerDelegated = json("id" to "b1", "account_id" to "b", "message_id" to "<shared@x>", "date" to "2026-12-10T00:00:00Z",
            "is_read" to true, "subject" to "Shared newer")
        val watchOther = json("id" to "c1", "account_id" to "c", "message_id" to "<other@x>", "date" to "2026-12-05T00:00:00Z",
            "is_read" to true)
        val sections = json(
            "watch" to json("total" to 2, "unread" to 1, "threads" to JSONArray(listOf(old, watchOther))),
            "delegated" to json("total" to 1, "unread" to 0, "threads" to JSONArray(listOf(newerDelegated))),
            "waiting" to json("total" to 2, "unread" to 1),
            "todo" to json("total" to 0, "unread" to 0, "threads" to JSONArray())
        )
        val display = gtdDisplaySections(sections)
        assertEquals(listOf("todo", "waiting", "reference", "someday"), display.map { it.key })
        val waiting = display.first { it.key == "waiting" }
        assertEquals(2, waiting.rows.size)
        assertEquals(2, waiting.total)
        assertEquals(1, waiting.unread)
        val merged = waiting.rows.first { row -> row.message.str("message_id") == "<shared@x>" }
        assertEquals("b1", merged.message.id)
        assertEquals(listOf("watch", "delegated"), merged.states)
        assertEquals("watch", merged.kind)
        assertEquals("2026-12-01T00:00:00Z", merged.agingDate)
        assertFalse("newest head is read", merged.unread)
    }

    @Test fun previewLimitsAndBadgesMatchWeb() {
        val rows = (1..8).map { json("id" to "$it", "message_id" to "<$it@x>", "date" to "2026-12-0${(it % 9) + 1}T00:00:00Z") }
        val section = GtdDisplaySection("todo", "할 일", 12, 100, rows.map {
            GtdDisplayRow(it, "todo", listOf("todo"), "todo", it.str("date"), true, "sender")
        })
        assertEquals(6, gtdPreview(section, false).rows.size)
        assertEquals(8, gtdPreview(section, true).rows.size)
        assertTrue(gtdPreview(section, false).expandable)
        assertTrue(gtdPreview(section, false).bounded)
        assertTrue(gtdPreviewToggleLabel(section, false).contains("12"))
        assertTrue(gtdPreviewToggleLabel(section, true).contains("간략히"))
        val reference = section.copy(key = "reference")
        assertEquals(3, gtdPreview(reference, false).rows.size)
        assertEquals("", gtdSectionBadge(0))
        assertEquals("42", gtdSectionBadge(42))
        assertEquals("99+", gtdSectionBadge(100))
    }

    @Test fun selectionIsAccountScopedWhenMessageIdsMatch() {
        val row = json("id" to "label-copy", "account_id" to "a", "message_id" to "<same@x>")
        assertTrue(gtdIsSelectedRow(row, "inbox-copy", "<same@x>", "a"))
        assertFalse(gtdIsSelectedRow(row, "inbox-copy", "<same@x>", "b"))
        assertTrue(gtdIsSelectedRow(row, "label-copy", null, null))
        assertFalse(gtdIsSelectedRow(row, "other", "<different@x>", "a"))
    }

    @Test fun movePickerExcludesCurrentFolderAndKeepsCanonicalOrder() {
        val map = mapOf("todo" to "Todo", "watch" to "Watch", "delegated" to "Delegated",
            "reference" to "Ref", "someday" to "Someday")
        assertEquals(listOf("todo", "delegated", "reference", "someday"), gtdMovePickerStates(map, "watch"))
        assertEquals(listOf("watch", "delegated"), gtdStatesInFolders(listOf("Watch", "Delegated", "Other"), map))
        assertTrue(gtdMovePickerStates(map, "Todo").none { it == "todo" })
    }

    @Test fun metadataIndicatorsUsePerStateDatesAndStaleThreshold() {
        val meta = gtdMetadataFor(json("messages" to json("id1" to json(
            "states" to JSONArray(listOf("someday", "watch", "todo", "delegated")),
            "dates" to json("watch" to "2026-12-01T00:00:00Z", "delegated" to "2026-12-20T00:00:00Z"),
            "date" to "2026-11-01T00:00:00Z"
        ))), "id1")!!
        assertEquals(listOf("todo", "watch", "delegated", "someday"), meta.states)
        val now = gtdParseInstant("2026-12-20T00:00:00Z")!!.toEpochMilli()
        val indicators = gtdIndicators(meta, now)
        assertEquals(listOf("todo", "watch", "delegated", "someday"), indicators.map { it.state })
        assertEquals("⏱ 19d", indicators[1].label)
        assertTrue(indicators[1].stale)
        assertEquals("⏱ 0d", indicators[2].label)
        assertFalse(indicators[2].stale)
        assertEquals(gtdNames.getValue("todo"), indicators[0].label)
        assertEquals("todo", indicators[0].state)
        assertEquals(19, gtdAgingDays("2026-12-01T00:00:00Z", now))
        assertNull(gtdAgingDays("", now))
    }

    @Test fun doneNoticesReportEveryIssueAndErrorsMapRefusals() {
        val notices = gtdDoneNotices(json("archiveFailed" to true, "threadRemains" to true, "noArchiveFolder" to true))
        assertEquals(3, notices.size)
        val onlyCopy = ApiError(409, json("error" to "This is the only copy", "onlyCopy" to true))
        assertEquals(tr("이 메시지의 유일한 사본이므로 라벨을 삭제하면 메시지도 삭제됩니다. 대신 보관하거나 이동하세요."), gtdErrorText(onlyCopy))
        val changed = ApiError(409, json("error" to "changed", "changed" to true))
        assertEquals(tr("이 라벨이 서버에서 변경되어 삭제되지 않았습니다. 새로고침한 후 다시 시도하세요."), gtdErrorText(changed))
        assertEquals(tr("일부 폴더 이름이 잘못되어 기본값({1})으로 재설정되었습니다.", tr("할 일")),
            gtdRejectedFoldersMessage(listOf("todo")))
        val created = gtdCreateFoldersMessage(listOf(
            json("folder" to "Todo", "created" to true),
            json("folder" to "Watch", "created" to false),
            json("folder" to "Ref", "created" to false, "error" to "denied")
        ))
        assertTrue(created.contains("1"))
        assertTrue(created.contains("Ref"))
        assertTrue(created.contains("denied"))
    }

    @Test fun collapseStateRoundTripsWithSomedayDefault() {
        assertEquals(true, gtdCollapsedDefaults().optBoolean("someday"))
        val parsed = gtdCollapsedParse("""{"todo":true,"unknown":true}""")
        assertEquals(true, parsed.optBoolean("todo"))
        assertFalse(parsed.has("someday"))
        assertFalse(parsed.has("unknown"))
        assertTrue(gtdCollapsedToggle(parsed, "todo").let { !it.optBoolean("todo") })
    }

    @Test fun bulkTargetsThreadTargetAndPickerMessage() {
        val rows = listOf(
            json("id" to "1", "account_id" to "a", "date" to "2026-12-01T00:00:00Z", "message_id" to "<m1@x>"),
            json("id" to "1", "account_id" to "a", "date" to "2026-12-01T00:00:00Z"),
            json("id" to "2", "account_id" to "b", "date" to "2026-12-09T00:00:00Z")
        )
        assertEquals(listOf("1", "2"), gtdBulkTargets(rows).map { it.id })
        assertEquals("2", gtdThreadClassifyTarget(rows, "b")?.id)
        val messages = listOf(
            json("id" to "m-a", "account_id" to "a", "message_id" to "<head@x>", "date" to "2026-12-01T00:00:00Z"),
            json("id" to "m-b-old", "account_id" to "b", "message_id" to "<other@x>", "date" to "2026-11-01T00:00:00Z"),
            json("id" to "m-b-new", "account_id" to "b", "message_id" to "<other@x>", "date" to "2026-12-02T00:00:00Z")
        )
        // Web pickThreadMessage scopes to the requested account's own rows first, then the newest row;
        // it never opens another account's copy when the thread has rows for the requested account.
        assertEquals("m-a", gtdPickThreadMessage(messages, "<head@x>", "a")?.id)
        assertEquals("m-b-new", gtdPickThreadMessage(messages, "<head@x>", "b")?.id)
        assertEquals("m-b-new", gtdPickThreadMessage(messages, "<missing@x>", "b")?.id)
    }

    @Test fun scopeAndRulePrefillHelpers() {
        val accounts = listOf(
            json("id" to "a", "gtd_enabled" to true, "include_in_unified_inbox" to true),
            json("id" to "b", "gtd_enabled" to false)
        )
        assertEquals("a", gtdScopeFor(accounts, "a"))
        assertEquals("", gtdScopeFor(accounts, "b"))
        assertEquals("", gtdScopeFor(accounts, ""))
        assertTrue(gtdActiveForContext(accounts, ""))
        assertTrue(gtdActiveForContext(accounts, "a"))
        assertFalse(gtdActiveForContext(accounts, "b"))
        GtdRulePrefill.remember("sender@example.org", "Sender Name")
        assertEquals("Sender Name", GtdRulePrefill.nameFor("SENDER@example.org"))
        assertEquals("", GtdRulePrefill.nameFor("other@example.org"))
    }
}
