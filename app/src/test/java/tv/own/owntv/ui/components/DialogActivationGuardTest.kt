package tv.own.owntv.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogActivationGuardTest {
    private val guard = DialogActivationGuard()
    private val opener = RemoteShortcutKey(deviceId = 1, keyCode = 23, downTime = 500L)
    private val fresh = opener.copy(downTime = 550L)

    @Test fun inheritedRepeatsAndReleaseAreConsumedButTheFirstNewPressPasses() {
        assertFalse(guard.forwardDown(opener, repeatCount = 3))
        assertTrue(guard.forwardDown(fresh, repeatCount = 0))
        assertFalse(guard.forwardUp(opener, cancelled = false))
        assertTrue(guard.forwardDown(fresh, repeatCount = 1))
        assertTrue(guard.forwardUp(fresh, cancelled = false))
        assertFalse(guard.forwardUp(fresh, cancelled = false))
    }

    @Test fun theFirstTapPassesWhenTheOpeningReleaseWasLost() {
        assertTrue(guard.forwardDown(fresh, repeatCount = 0))
        assertTrue(guard.forwardUp(fresh, cancelled = false))
    }

    @Test fun cancelledReleaseOrWindowFocusLossDoesNotClick() {
        assertTrue(guard.forwardDown(opener, repeatCount = 0))
        assertFalse(guard.forwardUp(opener, cancelled = true))
        assertTrue(guard.forwardDown(fresh, repeatCount = 0))
        guard.clear()
        assertFalse(guard.forwardDown(fresh, repeatCount = 1))
        assertFalse(guard.forwardUp(fresh, cancelled = false))
    }
}
