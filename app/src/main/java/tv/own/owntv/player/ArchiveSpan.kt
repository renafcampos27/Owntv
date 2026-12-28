package tv.own.owntv.player

/** The programme being replayed, margins included: [lengthMs] in all, with the request on screen
 *  starting [offsetMs] into it. */
data class ArchiveSpan(val offsetMs: Long, val lengthMs: Long)

/** What the player offers around the programme being replayed. */
class ReplayControls(
    /** The programme on screen by the replayed clock, which moves on while one request keeps playing. */
    val title: String?,
    /** What follows it, and how long until then; null hides the card. */
    val nextTitle: String?, val secondsToNext: () -> Int?,
    val onPrevious: () -> Unit, val onNext: () -> Unit, val onStay: () -> Unit,
)
