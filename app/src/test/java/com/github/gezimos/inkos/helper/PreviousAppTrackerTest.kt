package com.github.gezimos.inkos.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviousAppTrackerTest {

    @Test
    fun pingPongBetweenTwoApps() {
        val tracker = PreviousAppTracker()
        tracker.onForegroundAppChanged("com.whatsapp", isHome = false, isIgnored = false)
        assertNull(tracker.resolveToggleTarget())

        tracker.onForegroundAppChanged("com.google.android.apps.authenticator2", isHome = false, isIgnored = false)
        assertEquals("com.whatsapp", tracker.resolveToggleTarget())

        // Simulate switching back to WhatsApp
        tracker.onForegroundAppChanged("com.whatsapp", isHome = false, isIgnored = false)
        assertEquals("com.google.android.apps.authenticator2", tracker.resolveToggleTarget())
    }

    @Test
    fun homeDoesNotOverwriteHistoryAndTogglesToLastApp() {
        val tracker = PreviousAppTracker()
        tracker.onForegroundAppChanged("com.whatsapp", isHome = false, isIgnored = false)
        tracker.onForegroundAppChanged("com.android.chrome", isHome = false, isIgnored = false)
        tracker.onForegroundAppChanged("app.bigink.debug", isHome = true, isIgnored = false)

        assertEquals("com.android.chrome", tracker.resolveToggleTarget())

        // After returning to Chrome, toggling again goes to WhatsApp
        tracker.onForegroundAppChanged("com.android.chrome", isHome = false, isIgnored = false)
        assertEquals("com.whatsapp", tracker.resolveToggleTarget())
    }

    @Test
    fun ignoredPackagesDoNotPolluteHistory() {
        val tracker = PreviousAppTracker()
        tracker.onForegroundAppChanged("com.whatsapp", isHome = false, isIgnored = false)
        tracker.onForegroundAppChanged("com.android.systemui", isHome = false, isIgnored = true)
        tracker.onForegroundAppChanged("com.xrz.sys.control", isHome = false, isIgnored = true)
        tracker.onForegroundAppChanged("com.android.chrome", isHome = false, isIgnored = false)
        tracker.onForegroundAppChanged("com.google.android.inputmethod.latin", isHome = false, isIgnored = true)

        assertEquals("com.whatsapp", tracker.resolveToggleTarget())
    }

    @Test
    fun repeatedEventsForSameAppDoNotErasePrevious() {
        val tracker = PreviousAppTracker()
        tracker.onForegroundAppChanged("com.whatsapp", isHome = false, isIgnored = false)
        tracker.onForegroundAppChanged("com.android.chrome", isHome = false, isIgnored = false)
        tracker.onForegroundAppChanged("com.android.chrome", isHome = false, isIgnored = false)

        assertEquals("com.whatsapp", tracker.resolveToggleTarget())
    }

    @Test
    fun seedFromHistoryFillsMissingPreviousWithoutOverwritingCurrent() {
        val tracker = PreviousAppTracker()
        tracker.onForegroundAppChanged("com.android.chrome", isHome = false, isIgnored = false)
        tracker.seedFromHistory(listOf("com.android.chrome", "com.whatsapp", "com.spotify.music"))

        assertEquals("com.android.chrome", tracker.currentApp)
        assertEquals("com.whatsapp", tracker.previousApp)
        assertEquals("com.whatsapp", tracker.resolveToggleTarget())
    }

    @Test
    fun seedFromHistoryWorksWhenTrackerEmpty() {
        val tracker = PreviousAppTracker()
        tracker.seedFromHistory(listOf("com.android.chrome", "com.android.chrome", "com.whatsapp"))

        assertEquals("com.android.chrome", tracker.currentApp)
        assertEquals("com.whatsapp", tracker.previousApp)
    }

    @Test
    fun systemAndImePackagesAreRecognized() {
        val imes = setOf("com.google.android.inputmethod.latin")
        assertEquals(true, PreviousAppTracker.isSystemOrTransient("com.android.systemui", imes))
        assertEquals(true, PreviousAppTracker.isSystemOrTransient("com.xrz.sys.control", imes))
        assertEquals(true, PreviousAppTracker.isSystemOrTransient("com.google.android.inputmethod.latin", imes))
        assertEquals(false, PreviousAppTracker.isSystemOrTransient("com.whatsapp", imes))
    }
}
