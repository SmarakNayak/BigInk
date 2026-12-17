package com.github.gezimos.inkos.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentsUnstopGuardTest {

    @Test
    fun scoreServicePrefersPassiveBindersAndExcludesRiskyServices() {
        assertEquals(10, RecentsUnstopGuard.scoreService("com.facebook.messaging.phonebookintegration.account.MessengerSyncAdapterService"))
        assertEquals(10, RecentsUnstopGuard.scoreService("org.thoughtcrime.securesms.service.AccountAuthenticatorService"))
        assertEquals(10, RecentsUnstopGuard.scoreService("org.telegram.messenger.GcmPushListenerService"))
        assertEquals(10, RecentsUnstopGuard.scoreService("com.microsoft.office.outlook.fcm.OutlookFirebaseMessagingService"))

        assertNull(RecentsUnstopGuard.scoreService("com.facebook.messaging.notify.service.MessengerDirectReplyService"))
        assertNull(RecentsUnstopGuard.scoreService("com.facebook.messaging.notify.service.MessengerLikeService"))
        assertNull(RecentsUnstopGuard.scoreService("org.thoughtcrime.securesms.components.voice.VoiceNotePlaybackService"))
        assertNull(RecentsUnstopGuard.scoreService("com.facebook.messaging.quicksnap.appwidget.QuicksnapTileService"))
        assertNull(RecentsUnstopGuard.scoreService("org.telegram.messenger.voip.TelegramConnectionService"))
    }

    @Test
    fun scoreReceiverPrefersPassiveReceiversAndExcludesRiskyReceivers() {
        assertEquals(20, RecentsUnstopGuard.scoreReceiver("org.thoughtcrime.securesms.notifications.LocaleChangedReceiver"))
        assertEquals(20, RecentsUnstopGuard.scoreReceiver("org.telegram.messenger.com.google.android.gms.measurement.AppMeasurementReceiver"))
        assertEquals(20, RecentsUnstopGuard.scoreReceiver("org.thoughtcrime.securesms.com.google.firebase.iid.FirebaseInstanceIdReceiver"))

        assertNull(RecentsUnstopGuard.scoreReceiver("org.thoughtcrime.securesms.service.webrtc.ActiveCallManager\$ActiveCallServiceReceiver"))
        assertNull(RecentsUnstopGuard.scoreReceiver("com.microsoft.office.outlook.notification.NotificationActionReceiver"))
        assertNull(RecentsUnstopGuard.scoreReceiver("org.telegram.messenger.SmsReceiver"))
        assertNull(RecentsUnstopGuard.scoreReceiver("org.telegram.messenger.MusicPlayerReceiver"))
        assertNull(RecentsUnstopGuard.scoreReceiver("org.telegram.messenger.CopyCodeReceiver"))
        assertNull(RecentsUnstopGuard.scoreReceiver("com.whoop.android.service.OnReboot"))
    }

    @Test
    fun windowTrackingAllowsRecentsGraceAndClearsOnOtherSettingsScreens() {
        // Pure state-machine check via reflection-free helper
        val tracker = RecentsUnstopGuard.WindowTracker()
        assertFalse(tracker.shouldUnstopAt(1_000L))

        // Enter Bigme RecentActivity, then receive a child view event inside RecentActivity
        tracker.onWindowChanged("com.android.settings", "com.xrz.settings.task.RecentActivity", 1_000L)
        tracker.onWindowChanged("com.android.settings", "android.widget.FrameLayout", 1_100L)
        assertTrue(tracker.shouldUnstopAt(1_100L))
        assertTrue(tracker.shouldUnstopAt(10_000L))

        // Recents UI detected by clear-all node even if event className is generic FrameLayout
        val tracker2 = RecentsUnstopGuard.WindowTracker()
        tracker2.onWindowChanged("com.android.settings", "android.widget.FrameLayout", 500L, recentsUiVisible = true)
        assertTrue(tracker2.shouldUnstopAt(600L))

        // Exit to BigInk Home (e.g. Clear All / swiped last card) -> grace window active
        tracker.onWindowChanged("app.bigink.debug", "com.github.gezimos.inkos.MainActivity", 10_000L)
        assertTrue(tracker.shouldUnstopAt(12_000L))
        assertFalse(tracker.shouldUnstopAt(17_000L))

        // Enter RecentActivity again, then go to Settings -> App Info -> grace immediately cleared
        tracker.onWindowChanged("com.android.settings", "com.xrz.settings.task.RecentActivity", 20_000L)
        assertTrue(tracker.shouldUnstopAt(20_500L))
        tracker.onWindowChanged("com.android.settings", "com.android.settings.applications.InstalledAppDetails", 21_000L)
        assertFalse(tracker.shouldUnstopAt(21_100L))
    }
}
