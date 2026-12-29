package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class LanguageProcessTest {
    private val pkg = "dev.mailflow.m3"

    @Test fun api26And27UseUidToRejectIsolatedRendererBeforePreferences() {
        assertFalse(languageProcessEligible(26, null, pkg, processUid = 10042, appUid = 10041))
        assertFalse(languageProcessEligible(27, pkg, pkg, processUid = 10042, appUid = 10041))
        assertTrue(languageProcessEligible(26, null, pkg, processUid = 10041, appUid = 10041))
        assertTrue(languageProcessEligible(27, null, pkg, processUid = 10041, appUid = 10041))
    }

    @Test fun api28AndLaterKeepTheProcessNameGuardAlongsideUid() {
        assertTrue(languageProcessEligible(34, pkg, pkg, processUid = 10041, appUid = 10041))
        assertFalse(languageProcessEligible(34, "$pkg:isolated", pkg, processUid = 10041, appUid = 10041))
        assertFalse(languageProcessEligible(34, null, pkg, processUid = 10041, appUid = 10041))
        assertFalse(languageProcessEligible(34, pkg, pkg, processUid = 10042, appUid = 10041))
    }

    @Test fun configurationChangeNeverReloadsFromAnIsolatedProcess() {
        assertTrue(shouldReloadLanguage(true, 26, null, pkg, processUid = 10041, appUid = 10041))
        assertFalse(shouldReloadLanguage(false, 26, null, pkg, processUid = 10041, appUid = 10041))
        assertFalse(shouldReloadLanguage(true, 26, null, pkg, processUid = 10042, appUid = 10041))
        assertFalse(shouldReloadLanguage(true, 34, "$pkg:isolated", pkg, processUid = 10041, appUid = 10041))
    }
}
