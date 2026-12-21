package tv.own.owntv.features.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupUpdateTest {
    private val hour = 3_600_000L
    private val start = 1_800_000_000_000L

    @Test fun firstLaunchAndClockCorrection() {
        assertTrue(startupCheckDue(0, start))
        assertTrue(startupCheckDue(start + hour, start))
    }

    @Test fun waitsUntilNextEligibleLaunch() {
        assertFalse(startupCheckDue(start, start))
        assertFalse(startupCheckDue(start, start + 360 * hour - 1))
        assertTrue(startupCheckDue(start, start + 360 * hour))
        assertTrue(startupCheckDue(start, start + 400 * hour))
    }

    @Test fun frequentLaunchesCheckOnlyEveryFifteenDays() {
        var last = 0L
        val checks = (0 until 721).filter { h ->
            val now = start + h * hour
            startupCheckDue(last, now).also { if (it) last = now }
        }
        org.junit.Assert.assertEquals(listOf(0, 360, 720), checks)
    }
}
