package tv.own.owntv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.own.owntv.core.settings.RemoteShortcutAction
import tv.own.owntv.core.settings.RemoteShortcutBinding
import tv.own.owntv.core.settings.RemoteShortcutPress
import tv.own.owntv.ui.components.RemoteShortcutPressTracker.Release

class RemoteShortcutPressTrackerTest {
    private val tracker = RemoteShortcutPressTracker(longPressMs = 600L)
    private val firstPress = RemoteShortcutKey(deviceId = 1, keyCode = 15, downTime = 100L)

    @Test fun normalShortPressRunsOnce() {
        tracker.press(firstPress, eventTime = 100L)
        assertEquals(Release.SHORT, tracker.release(firstPress, eventTime = 150L, cancelled = false))
        assertNull(tracker.release(firstPress, eventTime = 151L, cancelled = false))
    }

    @Test fun repeatsKeepTheOriginalLongPressThreshold() {
        tracker.press(firstPress, eventTime = 100L)
        tracker.press(firstPress, eventTime = 490L)
        tracker.press(firstPress, eventTime = 650L)
        assertEquals(Release.LONG, tracker.release(firstPress, eventTime = 700L, cancelled = false))
    }

    @Test fun aNewTapAfterAMissingReleaseUsesItsOwnTiming() {
        val next = firstPress.copy(downTime = 950L)
        tracker.press(firstPress, eventTime = 100L)
        tracker.press(next, eventTime = 950L)
        assertNull(tracker.release(firstPress, eventTime = 960L, cancelled = false))
        assertEquals(Release.SHORT, tracker.release(next, eventTime = 990L, cancelled = false))
    }

    @Test fun cancelledReleaseConsumesThePressWithoutSelectingABinding() {
        val binding = RemoteShortcutBinding(firstPress.keyCode, RemoteShortcutPress.SHORT, RemoteShortcutAction.PAGE_TOWARD_LAST)
        tracker.press(firstPress, eventTime = 100L)
        val release = tracker.release(firstPress, eventTime = 150L, cancelled = true)
        assertEquals(Release.CANCELLED, release)
        assertNull(release?.bindingIn(listOf(binding)))
        assertNull(tracker.release(firstPress, eventTime = 151L, cancelled = false))
    }

    @Test fun repeatsAfterFocusLossDoNotReviveTheAbandonedPress() {
        tracker.press(firstPress, eventTime = 100L)
        tracker.cancel()
        tracker.press(firstPress, eventTime = 900L)
        assertEquals(Release.CANCELLED, tracker.release(firstPress, eventTime = 950L, cancelled = false))
        val next = firstPress.copy(downTime = 970L)
        tracker.press(next, eventTime = 970L)
        assertEquals(Release.SHORT, tracker.release(next, eventTime = 990L, cancelled = false))
    }

    @Test fun releaseFromAnotherRemoteDoesNotFinishThePress() {
        tracker.press(firstPress, eventTime = 100L)
        assertNull(tracker.release(firstPress.copy(deviceId = 2), eventTime = 150L, cancelled = false))
        assertEquals(Release.SHORT, tracker.release(firstPress, eventTime = 160L, cancelled = false))
    }

    @Test fun cancelledHudPressKeepsOwnershipOfItsLateEventsUntilTheRelease() {
        tracker.press(firstPress, eventTime = 100L)
        tracker.cancel()
        assertTrue(tracker.owns(firstPress))
        assertFalse(tracker.isTracking(firstPress))
        assertFalse(tracker.owns(firstPress.copy(deviceId = 2)))
        assertEquals(Release.CANCELLED, tracker.release(firstPress, eventTime = 700L, cancelled = false))
        assertFalse(tracker.owns(firstPress))
    }

    @Test fun longPressUsesShortBindingWhenThereIsNoLongBinding() {
        val short = RemoteShortcutBinding(firstPress.keyCode, RemoteShortcutPress.SHORT, RemoteShortcutAction.PAGE_TOWARD_LAST)
        val long = RemoteShortcutBinding(firstPress.keyCode, RemoteShortcutPress.LONG, RemoteShortcutAction.JUMP_TO_LAST)
        assertEquals(short, Release.LONG.bindingIn(listOf(short)))
        assertEquals(long, Release.LONG.bindingIn(listOf(short, long)))
        assertNull(Release.SHORT.bindingIn(listOf(long)))
    }
}
