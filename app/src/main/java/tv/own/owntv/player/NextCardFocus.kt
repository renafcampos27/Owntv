package tv.own.owntv.player

/** When the "up next" countdown card may take the remote's focus, and when its leaving gives it back. */
internal object NextCardFocus {
    /** The remote has to be at rest this long before the card takes the focus from the controls. */
    const val QUIET_MS = 1_500L

    /**
     * The card takes the focus so that "Play now" and "Cancel" can be reached. Not from under a finger,
     * though: with the controls up and forward being pressed, the next press landed on "Play now" and
     * jumped to the next programme, and the press after that paused it.
     */
    fun mayTake(controlsVisible: Boolean, sinceLastKeyMs: Long): Boolean =
        !controlsVisible || sinceLastKeyMs >= QUIET_MS

    /** When the card goes, the focus is put back on the controls only if the card had taken it. */
    fun handsBack(cardHadFocus: Boolean, controlsVisible: Boolean): Boolean = cardHadFocus || !controlsVisible
}
