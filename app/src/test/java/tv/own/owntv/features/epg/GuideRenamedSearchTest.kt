package tv.own.owntv.features.epg

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.content.SearchText
import tv.own.owntv.core.customize.CustomizeKeys
import tv.own.owntv.core.customize.renamedChannelCandidates
import tv.own.owntv.core.database.entity.ChannelEntity

class GuideRenamedSearchTest {
    private fun ch(id: Long, source: Long = 4, remote: String? = "$id") =
        ChannelEntity(id = id, sourceId = source, remoteId = remote, name = "Provider $id", streamUrl = "test")

    @Test fun `renamed search resolves exact source keys and deduplicates`() = runBlocking {
        val a = ch(1); val b = ch(2, 5); val c = ch(3, remote = null)
        val names = listOf(a, b, c).associate { CustomizeKeys.channel(it) to "Custom néws" }
        val result = renamedChannelCandidates(names, setOf(4), 100,
            remote = { _, _ -> listOf(a, b) }, named = { _, _ -> listOf(a, c) }) { SearchText.contains(it, "NEWS") }
        assertEquals(listOf(1L, 3L), result.map { it.id })
        assertTrue(guideChannelEligible(a, setOf(4), emptySet(), emptySet()))
        assertFalse(guideChannelEligible(a.copy(categoryId = 7), setOf(4), setOf(7), emptySet()))
        assertFalse(guideChannelEligible(a, setOf(4), emptySet(), setOf(CustomizeKeys.channel(a))))
    }

    @Test fun `no matching name performs no lookup and cap stops candidate accumulation`() = runBlocking {
        val names = (1L..1000L).associate { "4:$it" to "Custom" }
        var calls = 0
        val lookup: suspend (Long, List<String>) -> List<ChannelEntity> = { _, tails ->
            calls++; assertTrue(tails.size <= 400); tails.map { ch(it.toLong()) }
        }
        assertTrue(renamedChannelCandidates(names, setOf(4), 2, lookup, lookup) { false }.isEmpty())
        assertEquals(0, calls)
        assertEquals(2, renamedChannelCandidates(names, setOf(4), 2, lookup, lookup) { SearchText.contains(it, "custom") }.size)
        assertEquals(2, calls)
        assertTrue(renamedChannelCandidates(names, setOf(4), 2, lookup, lookup) { SearchText.contains(it, "other") }.isEmpty())
        assertEquals(2, calls)
    }
}
