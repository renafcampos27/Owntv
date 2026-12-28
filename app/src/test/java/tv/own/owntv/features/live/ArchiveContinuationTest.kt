package tv.own.owntv.features.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.own.owntv.features.live.ArchiveContinuation.Next
import tv.own.owntv.features.live.ArchiveContinuation.Trail

class ArchiveContinuationTest {
    private val now = 1_700_000_000_000L
    private val minute = 60_000L
    private val start = now - 180 * minute
    private val stop = start + 60 * minute
    private fun decide(trail: Trail, stopMs: Long? = stop, autoNext: Boolean = true) =
        ArchiveContinuation.decide(trail, stopMs, autoNext, now)

    @Test fun `a cut asks for the rest from just before it`() {
        val trail = Trail(start).stoppedAt(start + 15 * minute)
        assertEquals(Trail(start + 15 * minute, started = true), trail)
        assertEquals(Next.Resume(start + 15 * minute - 5_000), decide(trail))
        assertEquals(Next.Resume(start + 15 * minute - 5_000), decide(trail, autoNext = false))
    }

    @Test fun `every cut that brought something new is forgiven`() {
        var trail = Trail(start)
        repeat(20) { trail = trail.stoppedAt(trail.reachedMs + 2 * minute); assertEquals(0, trail.failures) }
    }

    @Test fun `past the end it goes on only when the viewer wants the next programme`() {
        val over = Trail(stop + minute, started = true)
        assertTrue(decide(over) is Next.Resume)
        assertEquals(Next.Stop, decide(over, autoNext = false))
        assertTrue("a rewind follows the channel", decide(over, stopMs = null, autoNext = false) is Next.Resume)
    }

    @Test fun `an archive that brings nothing is given up after three requests`() {
        var trail = Trail(start)
        repeat(2) { trail = trail.stoppedAt(start + 1_000); assertTrue(decide(trail) is Next.Resume) }
        trail = trail.stoppedAt(null)
        assertFalse(trail.started)
        assertEquals("the place reached is never lost", start, trail.reachedMs)
        assertEquals(Next.GiveUp, decide(trail))
    }

    @Test fun `close to the present it returns to live`() {
        assertEquals(Next.Live, decide(Trail(now - minute, started = true), stopMs = now + 30 * minute))
        val late = Trail(now - 5 * minute, started = true)
        assertTrue(decide(late, stopMs = null) is Next.Resume)
        assertEquals(Next.Live, decide(late.copy(failures = 2), stopMs = null))
    }

    @Test fun `a step forward is never answered with a moment behind the viewer`() {
        val from = 12 * 60 * minute + 34 * minute + 47_000L // 12:34:47
        // Ten seconds on stays inside minute 34: asking again would begin at 12:34:00.
        assertFalse(ArchiveContinuation.worthAsking(from, from + 10_000, from + 10_000))
        // A minute on lands in minute 35, which begins ahead of the viewer.
        assertTrue(ArchiveContinuation.worthAsking(from, from + 60_000, from + 60_000))
        assertTrue(ArchiveContinuation.worthAsking(from, from + 13_000, from + 13_000))
        // Back is always asked for: its minute begins before the viewer, which is the way they are going.
        assertTrue(ArchiveContinuation.worthAsking(from, from - 10_000, from - 10_000))
        // Forward past the end of what was recorded must not come back to an earlier minute.
        assertFalse(ArchiveContinuation.worthAsking(from, from + 5 * minute, from - 20_000))
        assertTrue(ArchiveContinuation.worthAsking(null, from + 10_000, from + 10_000))
    }
}
