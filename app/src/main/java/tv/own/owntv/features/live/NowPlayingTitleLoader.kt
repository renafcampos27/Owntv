package tv.own.owntv.features.live

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tv.own.owntv.core.database.entity.ChannelEntity

/** Main-thread owned batch cache. Failed or superseded reads never become "no guide" results. */
internal class NowPlayingTitleLoader(
    private val scope: CoroutineScope,
    maximumSize: Int,
    private val load: suspend (List<ChannelEntity>) -> Map<Long, String>,
    private val publish: (Map<Long, String>) -> Unit,
    private val ensureDelayMs: Long = 150L,
    private val minute: () -> Long = { System.currentTimeMillis() / 60_000L },
) {
    private data class Title(val text: String, val minute: Long)

    private val cache = object : LinkedHashMap<Long, Title>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Title>?): Boolean =
            size > maximumSize
    }
    private var generation = 0L
    private var job: Job? = null
    private var latestChannels: List<ChannelEntity> = emptyList()

    private var refreshing = false
    private var pendingRefresh = emptyList<ChannelEntity>()
    private var pendingEnsure = emptyList<ChannelEntity>()
    private var pendingEnsureStale = false

    fun ensure(channels: List<ChannelEntity>, includeStale: Boolean = false) {
        if (channels.isEmpty()) return
        latestChannels = channels.toList()
        if (refreshing) {
            pendingEnsure = latestChannels
            pendingEnsureStale = includeStale
            return
        }
        val missing = unresolved(channels, includeStale)
        if (missing.isNotEmpty()) start(missing, ensureDelayMs)
    }

    private fun unresolved(channels: List<ChannelEntity>, includeStale: Boolean): List<ChannelEntity> {
        val currentMinute = minute()
        return channels.filter { channel ->
            val title = cache[channel.id]
            title == null || (includeStale && title.minute != currentMinute)
        }
    }

    fun refresh(channels: List<ChannelEntity>) {
        if (channels.isEmpty()) return
        latestChannels = channels.toList()
        if (refreshing) {
            pendingRefresh = (pendingRefresh + channels).distinctBy { it.id }
        } else {
            start(latestChannels, 0L, refresh = true)
        }
    }

    /** Invalidate old work before publishing the cleared state; reload the last visible batch. */
    fun clear() {
        invalidateWork()
        cache.clear()
        publish(emptyMap())
        if (latestChannels.isNotEmpty()) start(latestChannels, ensureDelayMs)
    }

    /** A changed match or shift affects one channel; preserve the other resolved titles. */
    fun invalidate(channel: ChannelEntity) {
        invalidateWork()
        cache.remove(channel.id)
        publish(cache.mapValues { it.value.text })
        val channels = latestChannels.filterNot { it.id == channel.id } + channel
        latestChannels = channels
        start(channels.filter { it.id !in cache }, ensureDelayMs)
    }

    private fun invalidateWork() {
        generation++
        job?.cancel()
        job = null
        refreshing = false
        pendingRefresh = emptyList()
        pendingEnsure = emptyList()
    }

    private fun start(channels: List<ChannelEntity>, delayMs: Long, refresh: Boolean = false) {
        invalidateWork()
        val owner = generation
        refreshing = refresh
        job = scope.launch {
            try {
                if (delayMs > 0L) delay(delayMs)
                val readMinute = minute()
                val titles = load(channels)
                currentCoroutineContext().ensureActive()
                if (owner == generation) {
                    for (channel in channels) cache[channel.id] = Title(titles[channel.id].orEmpty(), readMinute)
                    publish(cache.mapValues { it.value.text })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep previous titles and leave uncached channels eligible for another read.
            } finally {
                if (refresh && owner == generation && currentCoroutineContext().isActive) {
                    val nextRefresh = pendingRefresh
                    val nextEnsure = unresolved(pendingEnsure, pendingEnsureStale)
                    if (nextRefresh.isNotEmpty()) {
                        start((nextRefresh + nextEnsure).distinctBy { it.id }, 0L, refresh = true)
                    } else if (nextEnsure.isNotEmpty()) {
                        start(nextEnsure, ensureDelayMs)
                    } else {
                        refreshing = false
                    }
                } else if (owner == generation) {
                    refreshing = false
                }
            }
        }
    }
}
