package tv.own.owntv.features.live

/**
 * What to do when an archive stops, worked out in broadcast time.
 *
 * Providers close archive connections part of the way through, serve less than was asked for and rarely
 * say how long a recording is, so "it stopped" says nothing about whether the programme is over. The
 * instant that was on screen does: before the end of the programme the rest is still to be asked for,
 * after it the following programme is, and close to the present there is only live left.
 *
 * Pure, no Android and no I/O.
 */
object ArchiveContinuation {

    /**
     * How far the viewer has got ([reachedMs]), and how many requests in a row brought nothing new.
     * [started] is false until something has actually been watched.
     */
    data class Trail(val reachedMs: Long, val failures: Int = 0, val started: Boolean = false) {
        /** A null [instantMs] is an archive whose place in time is no longer known. */
        fun stoppedAt(instantMs: Long?): Trail =
            if (instantMs != null && instantMs >= reachedMs + PROGRESS_MS) Trail(instantMs, started = true)
            else copy(failures = failures + 1)
    }

    sealed interface Next {
        /** Ask for the archive again from this instant. */
        data class Resume(val atMs: Long) : Next
        /** Caught up with the present. */
        data object Live : Next
        /** The programme is over and the viewer does not want the next one. */
        data object Stop : Next
        /** The provider has nothing more to give. */
        data object GiveUp : Next
    }

    /** [programmeStopMs] is null for a rewind, which follows the channel rather than one programme. */
    fun decide(trail: Trail, programmeStopMs: Long?, autoNext: Boolean, nowMs: Long): Next {
        val behindMs = nowMs - trail.reachedMs
        return when {
            programmeStopMs != null && !autoNext && trail.reachedMs >= programmeStopMs -> Next.Stop
            behindMs <= LIVE_EDGE_MS -> Next.Live
            // The newest minutes reach an archive late; waiting for them would only repeat the request.
            trail.started && trail.failures >= 2 && behindMs <= ARCHIVE_LAG_MS -> Next.Live
            trail.failures >= MAX_FAILURES -> Next.GiveUp
            else -> Next.Resume(trail.reachedMs - OVERLAP_MS)
        }
    }

    /** Longer than the frozen notice some providers send instead of a missing recording. */
    /**
     * Archives are asked for by the minute, so one asked for at [targetMs] begins at the start of that
     * minute. False when that would answer a step forward from [fromMs] with a moment behind it.
     */
    fun worthAsking(fromMs: Long?, wantedMs: Long, targetMs: Long): Boolean =
        fromMs == null || wantedMs <= fromMs || targetMs - Math.floorMod(targetMs, 60_000L) > fromMs

    private const val PROGRESS_MS = 10_000L
    /** The next request starts a little earlier: a stream only shows a picture from its next key frame. */
    private const val OVERLAP_MS = 5_000L
    const val LIVE_EDGE_MS = 90_000L
    private const val ARCHIVE_LAG_MS = 15 * 60_000L
    const val MAX_FAILURES = 3
}
