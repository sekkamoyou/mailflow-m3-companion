package dev.mailflow.m3

// Mobile search form from frontend-material/src/material/shell.css:
// .material-list-toolbar is 64px high with 8px inline padding, the form uses a 4px gap,
// and .material-mobile-search .md-input is 48px high with a 24px radius, 16px inline
// text padding and a 2px inset primary outline while focused.
internal data class SearchMatchFieldSpec(
    val rowHeightDp: Int,
    val fieldHeightDp: Int,
    val horizontalPaddingDp: Int,
    val itemGapDp: Int,
    val outlineWidthDp: Int,
    val cornerRadiusDp: Int,
    val fieldTextPaddingDp: Int,
)

internal val InboxMobileSearchMatchSpec = SearchMatchFieldSpec(
    rowHeightDp = 64,
    fieldHeightDp = 48,
    horizontalPaddingDp = 8,
    itemGapDp = 4,
    outlineWidthDp = 2,
    cornerRadiusDp = 24,
    fieldTextPaddingDp = 16,
)

internal fun searchMatchShowsClear(input: String): Boolean = input.isNotEmpty()

internal fun searchMatchShowsProgress(waiting: Boolean): Boolean = waiting

// The web mobile form has no extra toolbar action. Keep the existing Android scope/hints and
// recent-search menu reachable inside the field only when it has something to offer, so a
// fresh unified-inbox search still matches the web row exactly.
internal fun searchMatchShowsHints(recentCount: Int, canScope: Boolean): Boolean =
    recentCount > 0 || canScope

// Web ignores Escape while the IME is still composing (MessageList.search.test.js).
internal fun searchMatchEscapeDismisses(isComposing: Boolean): Boolean = !isComposing

// The web mobile search replaces the toolbar and stays open after submit; desktop keeps its
// existing collapsed-row behavior after an explicit submit.
internal fun searchMatchKeepsOpenOnCommit(desktop: Boolean): Boolean = !desktop
