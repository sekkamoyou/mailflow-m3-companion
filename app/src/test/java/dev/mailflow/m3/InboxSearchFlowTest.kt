package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class InboxSearchFlowTest {
    @Test fun searchInputIsSingleLineBoundedAndTrimmedForQueries() {
        assertEquals("abc def", inboxSearchInput("abc\ndef"))
        assertEquals(500, inboxSearchInput("x".repeat(600)).length)
        assertEquals("from:ada 194", inboxSearchTerm("  from:ada 194  "))
        assertEquals("", inboxSearchTerm(" \n "))
    }

    @Test fun liveDebounceRunsOnlyForChangedNonEmptyTerms() {
        assertTrue(inboxShouldRunLiveSearch("19", ""))
        assertTrue(inboxShouldRunLiveSearch("194", "19"))
        assertFalse(inboxShouldRunLiveSearch("194", " 194 "))
        assertFalse(inboxShouldRunLiveSearch("", "194"))
        assertFalse(inboxShouldRunLiveSearch("   ", "194"))
    }

    @Test fun recentSuggestionsOnlyAppearOnEmptyInputAndResultsNeverShowStaleQueries() {
        assertTrue(inboxShowsRecentSearches(""))
        assertTrue(inboxShowsRecentSearches("   "))
        assertFalse(inboxShowsRecentSearches("194"))
        assertTrue(inboxSearchResultsMatch("194", "194"))
        assertTrue(inboxSearchResultsMatch(" 194 ", "194"))
        assertFalse(inboxSearchResultsMatch("195", "194"))
        assertFalse(inboxSearchResultsMatch("194", "19"))
        assertFalse(inboxSearchResultsMatch("", "194"))
        assertFalse(inboxSearchResultsMatch("", ""))
    }

    @Test fun historyCommitsOnlyExactSubmittedOrOpenedQueriesOnce() {
        var recent = emptyList<String>()
        // Typing 1 and 19 fires live searches but restores history every time.
        recent = inboxSearchHistoryResult(recent, "1", commit = false)
        recent = inboxSearchHistoryResult(recent, "19", commit = false)
        assertEquals(emptyList<String>(), recent)
        // Submitting/opening 194 commits the exact term once.
        recent = inboxSearchHistoryResult(recent, "194", commit = true)
        recent = inboxSearchHistoryResult(recent, " 194 ", commit = true)
        assertEquals(listOf("194"), recent)
        // A different exact query is added, with no partial prefixes.
        recent = inboxCommitRecentSearch(recent, "from:ada 195")
        assertEquals(listOf("from:ada 195", "194"), recent)
        // Repeating an earlier term moves it to the front without duplicating it.
        recent = inboxCommitRecentSearch(recent, "194")
        assertEquals(listOf("194", "from:ada 195"), recent)
        assertEquals(emptyList<String>(), inboxSearchHistoryResult(emptyList(), "19", commit = false))
        assertEquals(emptyList<String>(), inboxSearchHistoryResult(emptyList(), "  ", commit = true))
        // History stays bounded to ten exact terms.
        var bounded = emptyList<String>()
        for (i in 1..14) bounded = inboxCommitRecentSearch(bounded, "query-$i")
        assertEquals(10, bounded.size)
        assertEquals("query-14", bounded.first())
        assertEquals("query-5", bounded.last())
        assertFalse(bounded.contains("query-4"))
    }

    @Test fun failedOrPendingQueryCannotCommitHistoryOrExposeResults() {
        // Immediate debounce cancellation means a partial search that never ran/hit the
        // server cannot enter history; only the final submitted query does.
        var history = emptyList<String>()
        history = inboxSearchHistoryResult(history, "19", commit = false)
        history = inboxSearchHistoryResult(history, "194", commit = false)
        history = inboxSearchHistoryResult(history, "194", commit = true)
        assertEquals(listOf("194"), history)
        // A query that has not matched mail.query.search yet shows no results and no commit.
        assertFalse(inboxSearchResultsMatch("195", "194"))
        assertEquals(history, inboxSearchHistoryResult(history, "195", commit = false))
        // Closing/clearing (empty input) shows recent suggestions, never old results.
        assertTrue(inboxShowsRecentSearches(""))
        assertFalse(inboxSearchResultsMatch("", "194"))
    }
}
