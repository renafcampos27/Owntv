package tv.own.owntv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelNumberTest {
    @Test fun stripHoldsTheLongestNumber() {
        assertEquals(5, channelNumberDigits(sequenceOf(7, null, 10250, 101)))
        assertEquals(4, channelNumberDigits(sequenceOf(999, 1000)))
    }

    @Test fun shortOrUnnumberedListsKeepASteadyStrip() {
        assertEquals(3, channelNumberDigits(sequenceOf(1, 22)))
        assertEquals(3, channelNumberDigits(sequenceOf(null, null)))
        assertEquals(3, channelNumberDigits(emptySequence()))
    }
}
