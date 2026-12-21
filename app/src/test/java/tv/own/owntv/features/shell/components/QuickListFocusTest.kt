package tv.own.owntv.features.shell.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickListFocusTest {
    @Test fun keepsTheBrowsedChannelAfterAnInsertionAndReorder() {
        assertEquals(3, quickListFocusIndex(listOf(10L, 5L, 3L, 8L), browsingId = 8L, playingId = 5L))
    }

    @Test fun opensOnThePlayingChannelAndFallsBackIfTheBrowsedChannelDisappears() {
        val ids = listOf(10L, 5L, 3L)
        assertEquals(1, quickListFocusIndex(ids, browsingId = null, playingId = 5L))
        assertEquals(1, quickListFocusIndex(ids, browsingId = 8L, playingId = 5L))
        assertEquals(0, quickListFocusIndex(ids, browsingId = 8L, playingId = 9L))
        assertNull(quickListFocusIndex(emptyList(), browsingId = 8L, playingId = 9L))
    }
}
