package tv.own.owntv.features.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledUpdateNoticeTest {
    @Test fun newInstallEstablishesTheBaselineWithoutShowingTheUpdateMessage() {
        assertFalse(shouldAnnounceInstalledUpdate(4, null, 100L, 100L))
    }

    @Test fun firstVersionContainingTheNoticeRecognizesAnExistingUpgrade() {
        assertTrue(shouldAnnounceInstalledUpdate(5, null, 100L, 200L))
    }

    @Test fun onlyANewerVersionShowsTheNoticeAndTheDefaultIsTwoSeconds() {
        assertTrue(shouldAnnounceInstalledUpdate(5, 4, 100L, 200L))
        assertFalse(shouldAnnounceInstalledUpdate(5, 5, 100L, 200L))
        assertFalse(shouldAnnounceInstalledUpdate(4, 5, 100L, 300L))
        assertEquals(2_000L, UPDATE_NOTICE_DURATION_MS)
    }
}
