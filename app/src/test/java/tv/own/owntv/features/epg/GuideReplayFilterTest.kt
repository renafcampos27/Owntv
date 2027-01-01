package tv.own.owntv.features.epg

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.own.owntv.core.database.entity.ChannelEntity

class GuideReplayFilterTest {
    private fun channel(id: Long, replay: Boolean) = ChannelEntity(id = id, sourceId = 4, categoryId = 10,
        remoteId = "$id", name = "Channel $id", streamUrl = "https://example.invalid/$id", catchup = replay)
    private val plain = channel(1, replay = false)
    private val replay = channel(2, replay = true)

    @Test fun `only replay channels stay when there are some`() {
        assertEquals(listOf(replay), guideReplayChannels(listOf(plain, replay), searching = false))
    }

    @Test fun `a list without replay still shows its guide`() {
        assertEquals(listOf(plain), guideReplayChannels(listOf(plain), searching = false))
    }

    @Test fun `a search without a replay match stays empty`() {
        assertEquals(emptyList<ChannelEntity>(), guideReplayChannels(listOf(plain), searching = true))
    }
}
