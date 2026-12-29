package tv.own.owntv.features.shell

import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.settings.EpgAutoRefresh
import tv.own.owntv.core.settings.EpgRefresh

class EpgRefreshPolicyTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    @Test fun `a guide from the wizard refreshes after one day without any saved mode`() {
        val mode = epgRefreshFor(emptyMap(), 1)
        assertTrue(shouldRefreshEpg(mode, now - 24 * hour, now, false))
        assertFalse(shouldRefreshEpg(mode, now - 24 * hour + 1, now, true))
    }
    @Test fun `an explicit off stays off and does not touch the others`() {
        val modes = mapOf(1L to EpgRefresh(EpgAutoRefresh.OFF))
        assertFalse(shouldRefreshEpg(epgRefreshFor(modes, 1), null, now, true))
        assertTrue(shouldRefreshEpg(epgRefreshFor(modes, 2), now - 25 * hour, now, false))
    }
}
