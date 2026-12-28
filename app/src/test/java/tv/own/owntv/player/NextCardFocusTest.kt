package tv.own.owntv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextCardFocusTest {
    @Test fun `the card never takes the focus from under a finger`() {
        assertFalse(NextCardFocus.mayTake(controlsVisible = true, sinceLastKeyMs = 0))
        assertFalse(NextCardFocus.mayTake(controlsVisible = true, sinceLastKeyMs = NextCardFocus.QUIET_MS - 1))
        assertTrue(NextCardFocus.mayTake(controlsVisible = true, sinceLastKeyMs = NextCardFocus.QUIET_MS))
    }

    @Test fun `with the controls away the card is focused at once`() {
        assertTrue(NextCardFocus.mayTake(controlsVisible = false, sinceLastKeyMs = 0))
    }

    @Test fun `a card that never had the focus does not move it when it goes`() {
        assertFalse(NextCardFocus.handsBack(cardHadFocus = false, controlsVisible = true))
        assertTrue(NextCardFocus.handsBack(cardHadFocus = true, controlsVisible = true))
        assertTrue(NextCardFocus.handsBack(cardHadFocus = false, controlsVisible = false))
    }
}
