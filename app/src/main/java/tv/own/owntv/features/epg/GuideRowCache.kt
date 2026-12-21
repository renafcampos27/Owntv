package tv.own.owntv.features.epg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Shared reads survive an individual UI waiter; invalidation cancels the entire old generation. */
internal class GuideRowCache<K, V>(
    private val scope: CoroutineScope,
    private val maxRows: Int,
    private val maxItems: Int,
) {
    private val lock = Any()
    private val reads = Semaphore(4)
    private val rows = LinkedHashMap<K, List<V>>(16, 0.75f, true)
    private class Read<V>(
        val result: Deferred<List<V>>,
        val preview: MutableStateFlow<List<V>?>,
    )
    private val pending = mutableMapOf<K, Read<V>>()
    private var items = 0
    private var generation = 0L

    fun peek(key: K): List<V>? = synchronized(lock) { rows[key] }
    fun size(): Int = synchronized(lock) { rows.size }
    fun itemCount(): Int = synchronized(lock) { items }
    /** Navigation drops obsolete work, but preserves completed LRU blocks for the return trip. */
    fun cancelPendingOutside(keep: (K) -> Boolean) {
        val obsolete = synchronized(lock) {
            pending.keys.filterNot(keep).mapNotNull { pending.remove(it) }
        }
        obsolete.forEach { it.result.cancel() }
    }
    /** Failed reads may be displayed with eligible older data, but never become cached successes. */
    suspend fun getOrFallback(
        key: K,
        loader: suspend ((List<V>) -> Unit) -> List<V>,
        onPreview: ((List<V>) -> Unit)? = null,
        fallback: (Exception) -> List<V>,
    ): List<V> {
        val owner = synchronized(lock) { generation }
        return try {
            get(key, onPreview, loader)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                if (owner != generation) throw CancellationException()
                rows[key]
            } ?: fallback(failed)
        }
    }
    fun invalidate() = synchronized(lock) {
        generation++
        rows.clear()
        items = 0
        pending.values.forEach { it.result.cancel() }
        pending.clear()
    }

    suspend fun get(
        key: K,
        onPreview: ((List<V>) -> Unit)? = null,
        loader: suspend ((List<V>) -> Unit) -> List<V>,
    ): List<V> {
        val owner = synchronized(lock) { generation }
        val read = synchronized(lock) {
            if (owner != generation) throw CancellationException()
            rows[key]?.let { return it }
            pending[key] ?: run {
                val preview = MutableStateFlow<List<V>?>(null)
                val result = scope.async(start = CoroutineStart.LAZY) {
                    val active = currentCoroutineContext()[kotlinx.coroutines.Job]
                    try {
                        val finished = reads.withPermit {
                            loader { known ->
                                synchronized(lock) {
                                    if (owner == generation && pending[key]?.result === active) preview.value = known
                                }
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        synchronized(lock) {
                            if (owner != generation || pending[key]?.result !== active) throw CancellationException()
                            // An oversized row may be displayed, but never defeats the cache budget.
                            if (finished.size <= maxItems) {
                                items -= rows.put(key, finished)?.size ?: 0
                                items += finished.size
                                while (rows.size > maxRows || items > maxItems) {
                                    val oldest = rows.entries.iterator()
                                    items -= oldest.next().value.size
                                    oldest.remove()
                                }
                            }
                        }
                        finished
                    } finally {
                        synchronized(lock) {
                            if (owner == generation && pending[key]?.result === active) pending.remove(key)
                        }
                    }
                }
                Read(result, preview).also { pending[key] = it }
            }
        }
        val result = if (onPreview == null) read.result.await() else coroutineScope {
            val updates = launch(start = CoroutineStart.UNDISPATCHED) {
                read.preview.filterNotNull().collect { preview ->
                    val current = synchronized(lock) { owner == generation && pending[key] === read }
                    if (current) onPreview(preview)
                }
            }
            try { read.result.await() } finally { updates.cancel() }
        }
        currentCoroutineContext().ensureActive()
        synchronized(lock) { if (owner != generation) throw CancellationException() }
        return result
    }
}
