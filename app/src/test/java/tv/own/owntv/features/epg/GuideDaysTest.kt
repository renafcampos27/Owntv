package tv.own.owntv.features.epg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.own.owntv.core.database.entity.EpgProgrammeEntity
import java.time.ZoneId
import java.time.ZonedDateTime

class GuideDaysTest {
    private val lisbon = ZoneId.of("Europe/Lisbon")
    private fun at(day: Int, hour: Int, month: Int = 12) = ZonedDateTime.of(2026, month, day, hour, 0, 0, 0, lisbon).toInstant().toEpochMilli()

    @Test fun `the list holds every day of the window, the latest first, counted from today`() {
        val days = guideDays(at(20, 1), at(28, 13), at(27, 1), lisbon)
        assertEquals(listOf(1, 0, -1, -2, -3, -4, -5, -6, -7), days.map { it.fromToday })
        assertEquals(at(27, 0), days[1].startMs)
        assertEquals(at(20, 0), days.last().startMs)
    }

    @Test fun `a window that ends at midnight does not offer the day after`() {
        assertEquals(listOf(0, -1), guideDays(at(26, 10), at(28, 0), at(27, 9), lisbon).map { it.fromToday })
        assertTrue(guideDays(at(27, 0), at(27, 0), at(27, 9), lisbon).isEmpty())
    }

    @Test fun `a day is counted on the calendar, also across the clock change`() {
        // Clocks go forward in Lisbon on 2026-03-29: that day has 23 hours.
        assertEquals(-1, guideDayFromToday(at(28, 23, month = 3), at(29, 0, month = 3), lisbon))
        assertEquals(1, guideDayFromToday(at(30, 0, month = 3), at(29, 23, month = 3), lisbon))
        assertEquals(listOf(0, -1, -2), guideDays(at(28, 12, month = 3), at(30, 12, month = 3), at(30, 9, month = 3), lisbon).map { it.fromToday })
    }

    @Test fun `what was watched is shared out by programme, and seen to the end is whole`() {
        val hour = 3_600_000L
        fun programme(start: Long, stop: Long) = EpgProgrammeEntity(sourceId = 1, epgChannelId = "c", startMs = start, stopMs = stop, title = "t")
        val list = listOf(programme(10 * hour, 11 * hour), programme(11 * hour, 13 * hour), programme(13 * hour, 14 * hour), programme(14 * hour, 14 * hour))
        val marks = listOf(
            ReplayPositionStore.Entry(1, 7, 10 * hour, 10 * hour + 15 * 60_000),
            ReplayPositionStore.Entry(1, 7, 11 * hour, 13 * hour, done = true),
            ReplayPositionStore.Entry(1, 8, 13 * hour, 13 * hour + 30 * 60_000), // another channel
            ReplayPositionStore.Entry(1, 7, 14 * hour, 14 * hour),               // no length to share out
        ).associateBy { it.channelId to it.startMs }
        assertEquals(mapOf(10 * hour to 0.25f, 11 * hour to 1f), seenShares(list, 7, marks))
        assertTrue(seenShares(list, 7, emptyMap()).isEmpty())
    }
}
