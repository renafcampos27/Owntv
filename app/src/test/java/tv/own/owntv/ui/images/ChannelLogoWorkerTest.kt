package tv.own.owntv.ui.images

import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.own.owntv.core.database.dao.ChannelDao
import tv.own.owntv.core.database.dao.ChannelLogoRef
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.model.SourceType

class ChannelLogoWorkerTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = SourceEntity(id = 1, name = "Fixture", type = SourceType.M3U,
        url = "https://example.invalid/list.m3u", createdAt = 1, lastSyncAt = 2)

    @Test fun aLargeCatalogPrunesOrphansAndPreservesEntriesBeyondThePreloadLimit() = runBlocking {
        val cache = ChannelLogoDiskCache(temp.root)
        val tailKey = ChannelLogoDiskCache.key(url(8_193))
        val lateFailureKey = ChannelLogoDiskCache.key(url(8_194))
        val removedKey = ChannelLogoDiskCache.key(url(9_000))
        val obsoleteRevision = cache.save(tailKey, webpFixture(1), 1, 1, null, null)
        val activeRevision = cache.save(tailKey, webpFixture(2), 2, 2, null, null)
        cache.checked(lateFailureKey, cache.read(lateFailureKey), 1, 1, false)
        cache.checked(removedKey, cache.read(removedKey), 1, 1, false)

        val calls = AtomicInteger()
        val repository = repository(cache, calls)
        val stable = refreshChannelLogoCatalog(repository, sources(), channels(8_194), emptyMap(), preloadLimit = 2) { true }

        assertTrue(stable)
        assertEquals(2, calls.get())
        assertEquals(activeRevision, cache.read(tailKey).asset)
        assertFalse(obsoleteRevision.file.exists())
        assertEquals(1L, cache.read(lateFailureKey).attemptedGeneration)
        assertEquals(-1L, cache.read(removedKey).attemptedGeneration)
    }

    @Test fun aChangedPlaylistDoesNotPruneUsingAnIncompleteCatalog() = runBlocking {
        val cache = ChannelLogoDiskCache(temp.root)
        val key = ChannelLogoDiskCache.key(url(500))
        cache.checked(key, cache.read(key), 1, 1, false)
        val calls = AtomicInteger()
        val changed = source.copy(lastSyncAt = 3)

        val stable = refreshChannelLogoCatalog(repository(cache, calls), sources(changed), channels(500), emptyMap()) { false }

        assertFalse(stable)
        assertEquals(0, calls.get())
        assertEquals(1L, cache.read(key).attemptedGeneration)
    }

    @Test fun guideOverrideKeepsThePlaylistFallbackActiveUnderQuotaPressure() = runBlocking {
        val original = ChannelLogoDiskCache(temp.root)
        val playlistKey = ChannelLogoDiskCache.key(url(1))
        val guideKey = ChannelLogoDiskCache.key(url(2))
        val obsoleteKey = ChannelLogoDiskCache.key(url(3))
        val playlist = original.save(playlistKey, webpFixture(1), 1, 1, null, null)
        val guide = original.save(guideKey, webpFixture(2), 1, 1, null, null)
        val obsolete = original.save(obsoleteKey, webpFixture(3), 1, 1, null, null)
        assertTrue(playlist.file.setLastModified(1000))
        assertTrue(obsolete.file.setLastModified(2000))
        val bounded = ChannelLogoDiskCache(temp.root, maxBytes = 128)
        val calls = AtomicInteger()

        val stable = refreshChannelLogoCatalog(repository(bounded, calls), sources(),
            channels(1, epgId = "fixture"), mapOf("fixture" to url(2))) { false }

        assertTrue(stable)
        assertEquals(0, calls.get())
        assertEquals(playlist, bounded.read(playlistKey).asset)
        assertEquals(guide, bounded.read(guideKey).asset)
        assertNull(bounded.read(obsoleteKey).asset)
    }

    @Test fun workerRejectsStaleAgentAndRepairsWithoutPlaylistSync() = runBlocking {
        val cache = ChannelLogoDiskCache(temp.root)
        val calls = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val agent = chain.request().header("User-Agent")
            calls += agent
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (agent == "NewAgent") 200 else 403).message("Fixture")
                .body(byteArrayOf(1).toResponseBody()).build()
        }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })
        val changed = source.copy(userAgent = "NewAgent")
        val existing = cache.save(ChannelLogoDiskCache.key(url(2)), webpFixture(), 2, 1, null, null)
        suspend fun refresh(dao: SourceDao) =
            refreshChannelLogoCatalog(repository, dao, channels(2), emptyMap()) { true }
        assertTrue(refresh(sources()))
        assertNull(cache.read(ChannelLogoDiskCache.key(url(1))).asset)
        assertFalse(refresh(sources(current = changed)))
        assertTrue(refresh(sources(current = changed, observed = changed)))
        assertNotNull(cache.read(ChannelLogoDiskCache.key(url(1))).asset)
        assertEquals(existing, cache.read(ChannelLogoDiskCache.key(url(2))).asset)
        assertEquals(listOf(null, "NewAgent"), calls)
    }

    @Test fun catalogReportsThePersistedRetryThatBecomesDueWithinTheSameGeneration() = runBlocking {
        val cache = ChannelLogoDiskCache(temp.root)
        val calls = AtomicInteger()
        var now = 1_000L
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val first = calls.incrementAndGet() == 1
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (first) 503 else 200).message("Fixture").header("Retry-After", "90")
                .body(byteArrayOf(1).toResponseBody()).build()
        }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() }, now = { now })
        val deadlines = mutableListOf<Long>()

        assertTrue(refreshChannelLogoCatalog(repository, sources(), channels(1), emptyMap(),
            onRetryAt = { deadlines.add(it) }) { true })
        assertEquals(listOf(91_000L), deadlines)

        now = deadlines.single()
        deadlines.clear()
        assertTrue(refreshChannelLogoCatalog(repository, sources(), channels(1), emptyMap(),
            onRetryAt = { deadlines.add(it) }) { true })

        assertEquals(2, calls.get())
        assertTrue(deadlines.isEmpty())
        assertNotNull(cache.read(ChannelLogoDiskCache.key(url(1))).asset)
    }

    @Test fun sharedBrokenGuideLogoRecoversBothPlaylistLogos() = runBlocking {
        val cache = ChannelLogoDiskCache(temp.root)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val guide = url(3)
        val repository = fixtureRepository(cache, requests, guide, 404)
        repeat(2) {
            assertTrue(refreshChannelLogoCatalog(repository, sources(), channels(2, "fixture"), mapOf("fixture" to guide)) { true })
        }

        assertEquals(guide, requests.first())
        assertEquals(setOf(url(1), url(2), guide), requests.toSet())
        assertEquals(3, requests.size)
        assertNotNull(cache.read(ChannelLogoDiskCache.key(url(1))).asset)
        assertNotNull(cache.read(ChannelLogoDiskCache.key(url(2))).asset)
    }

    @Test fun healthyAndTemporarilyUnavailableGuideLogosDoNotDownloadPlaylistAlternatives() = runBlocking {
        val guide = url(3)
        for (status in listOf(200, 503)) {
            val cache = ChannelLogoDiskCache(temp.newFolder())
            val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
            val repository = fixtureRepository(cache, requests, guide, status)
            val deadlines = mutableListOf<Long>()

            assertTrue(refreshChannelLogoCatalog(repository, sources(), channels(2, "fixture"), mapOf("fixture" to guide),
                onRetryAt = { deadlines.add(it) }) { true })
            assertEquals(listOf(guide), requests.toList())
            assertEquals(status == 503, deadlines.isNotEmpty())
            assertNull(cache.read(ChannelLogoDiskCache.key(url(1))).asset)
        }
    }

    private fun fixtureRepository(
        cache: ChannelLogoDiskCache,
        requests: MutableList<String>,
        guide: String,
        status: Int,
    ): ChannelLogoRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests.add(url)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (url == guide) status else 200).message("Fixture")
                .body(byteArrayOf(1).toResponseBody()).build()
        }.build()
        return ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })
    }

    private fun repository(cache: ChannelLogoDiskCache, calls: AtomicInteger): ChannelLogoRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(byteArrayOf(1).toResponseBody()).build()
        }.build()
        return ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })
    }

    private fun sources(current: SourceEntity = source, observed: SourceEntity = source): SourceDao = proxy(SourceDao::class.java) { method, _ ->
        when (method) {
            "observeAll" -> flowOf(listOf(observed))
            "getById" -> current
            else -> error(method)
        }
    }

    private fun channels(lastId: Long, epgId: String? = null): ChannelDao = proxy(ChannelDao::class.java) { method, args ->
        check(method == "logoPage")
        val next = ((args[1] as Long) + 1).coerceAtLeast(1)
        val limit = args[2] as Int
        (next..minOf(lastId, next + limit - 1)).map { ChannelLogoRef(it, url(it), epgId) }
    }

    private fun url(id: Long) = "https://example.invalid/logo/$id.png"

    private fun <T : Any> proxy(type: Class<T>, invoke: (String, Array<out Any?>) -> Any?): T =
        requireNotNull(type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            invoke(method.name, args.orEmpty())
        }))
}
