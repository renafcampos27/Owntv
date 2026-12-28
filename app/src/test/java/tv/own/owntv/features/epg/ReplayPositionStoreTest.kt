package tv.own.owntv.features.epg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.own.owntv.features.epg.ReplayPositionStore.Companion.decode
import tv.own.owntv.features.epg.ReplayPositionStore.Companion.encode
import tv.own.owntv.features.epg.ReplayPositionStore.Companion.updated
import tv.own.owntv.features.epg.ReplayPositionStore.Entry

class ReplayPositionStoreTest {
    private val hour = 3_600_000L
    private fun at(ms: Long, channel: Long = 1) = Entry(1, channel, 10 * hour, ms)

    @Test fun `the newest place replaces the old one and goes first`() {
        val list = updated(updated(listOf(at(10 * hour + 900_000, channel = 2)), at(10 * hour + 600_000), 11 * hour), at(10 * hour + 700_000), 11 * hour)
        assertEquals(listOf(at(10 * hour + 700_000), at(10 * hour + 900_000, channel = 2)), list)
    }

    @Test fun `the beginning and the margin before it are not kept`() {
        val some = listOf(at(10 * hour + 600_000))
        for (ms in listOf(10 * hour - 200_000, 10 * hour + 30_000))
            assertTrue(updated(some, at(ms), 11 * hour).isEmpty())
    }

    @Test fun `the end is kept as seen, and seeing it again part way is not`() {
        for (ms in listOf(11 * hour - 30_000, 11 * hour + 200_000))
            assertEquals(listOf(Entry(1, 1, 10 * hour, 11 * hour, done = true)), updated(emptyList(), at(ms), 11 * hour))
        val again = updated(listOf(Entry(1, 1, 10 * hour, 11 * hour, done = true)), at(10 * hour + 600_000), 11 * hour)
        assertEquals(listOf(at(10 * hour + 600_000)), again)
        assertEquals(again + Entry(1, 2, 10 * hour, 11 * hour, done = true), decode(encode(again + Entry(1, 2, 10 * hour, 11 * hour, done = true))))
    }

    @Test fun `it stays bounded and survives damage`() {
        var list = emptyList<Entry>()
        repeat(ReplayPositionStore.LIMIT + 20) { list = updated(list, at(10 * hour + 600_000, channel = it.toLong()), 11 * hour) }
        assertEquals(ReplayPositionStore.LIMIT, list.size)
        assertEquals(list, decode(encode(list)))
        assertEquals(1, decode("[{\"profile\":1},{\"profile\":1,\"channel\":2,\"start\":3,\"at\":4}]").size)
        assertTrue(decode("x").isEmpty())
    }
}
