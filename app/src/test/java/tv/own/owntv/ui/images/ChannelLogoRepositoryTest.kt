package tv.own.owntv.ui.images

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.model.SourceType

class ChannelLogoRepositoryTest {
    private val url = "https://example.invalid/logo.png"
    private val key = ChannelLogoDiskCache.key(url)
    private fun disk() = ChannelLogoDiskCache(Files.createTempDirectory("logo-repository").toFile())
    private fun ChannelLogoRepository.observeAssets(url: String) = observe(url).map { it.asset }
    private fun response(chain: okhttp3.Interceptor.Chain, code: Int = 200, bytes: ByteArray = byteArrayOf(1)) =
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(bytes.toResponseBody()).build()

    @Test fun scrollingAndRestartReuseTheLocalCopyWithoutNewHttpRequests() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it) }.build()
        val cache = disk()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })
        repository.refresh(url, 100)
        repeat(10) { repository.refresh(url, 0); repository.refresh(url, 100) }
        ChannelLogoRepository(ChannelLogoDiskCache(cache.root), client, { _, _ -> webpFixture() }).refresh(url, 100)
        assertEquals(1, calls.get()); assertNotNull(cache.read(key).asset)
    }

    @Test fun previouslySavedThumbnailIsVisibleOfflineWithoutARequest() = runBlocking {
        val cache = disk()
        val original = cache.save(key, webpFixture(), 100, 1, null, null)
        val calls = AtomicInteger()
        val offline = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw java.io.IOException("offline")
        }.build()
        val repository = ChannelLogoRepository(ChannelLogoDiskCache(cache.root), offline, { _, _ -> error("offline") })
        val displayed = withTimeout(3_000) { repository.observeAssets(url).first { it != null } }
        assertEquals(original, displayed)
        assertEquals(0, calls.get())
    }

    @Test fun aNewObserverInvalidatesAnEvictedPathEvenWhileAnOlderObserverIsActive() = runBlocking {
        val cache = disk()
        val original = cache.save(key, webpFixture(), 100, 1, null, null)
        val permitDownload = java.util.concurrent.CountDownLatch(1)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            check(permitDownload.await(5, java.util.concurrent.TimeUnit.SECONDS))
            response(it)
        }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture(2) })
        val ready = CompletableDeferred<LogoAsset>()
        val oldObserver = launch { repository.observeAssets(url).collect { it?.let(ready::complete) } }
        var newObserver: Job? = null
        try {
            assertEquals(original, withTimeout(3_000) { ready.await() })
            assertTrue(original.file.delete())
            val missing = CompletableDeferred<Unit>()
            val recovered = CompletableDeferred<LogoAsset>()
            newObserver = launch {
                repository.observeAssets(url).collect {
                    if (it == null) missing.complete(Unit) else recovered.complete(it)
                }
            }
            withTimeout(3_000) { missing.await() }
            permitDownload.countDown()
            val displayed = withTimeout(3_000) { recovered.await() }
            assertNotEquals(original, displayed)
            assertEquals(displayed, cache.read(key).asset)
            assertTrue(displayed.file.isFile)
            assertEquals(1, calls.get())
        } finally {
            permitDownload.countDown()
            newObserver?.cancelAndJoin()
            oldObserver.cancelAndJoin()
        }
    }

    @Test fun listUpdateRevalidatesAnd304KeepsTheExistingThumbnail() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            if (calls.getAndIncrement() == 0) response(it).newBuilder().header("ETag", "logo-v1").build()
            else {
                assertEquals("logo-v1", it.request().header("If-None-Match"))
                response(it, 304)
            }
        }.build()
        val cache = disk(); val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })
        repository.refresh(url, 100)
        val original = cache.read(key).asset
        repository.refresh(url, 200)
        assertEquals(2, calls.get()); assertEquals(original, cache.read(key).asset)
        assertEquals(200L, cache.read(key).generation)
    }

    @Test fun missingOrBrokenProviderImageCannotEraseAGoodLogo() = runBlocking {
        val cache = disk(); val original = cache.save(key, webpFixture(), 100, 1, null, null)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it, 404) }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> error("must not decode an HTTP error") })
        repository.refresh(url, 200); repository.refresh(url, 200)
        assertEquals(1, calls.get()); assertEquals(original, cache.read(key).asset)
    }

    @Test fun decodeFailureDoesNotPublishOrRemoveThePreviousThumbnail() = runBlocking {
        val cache = disk(); val original = cache.save(key, webpFixture(), 100, 1, null, null)
        val client = OkHttpClient.Builder().addInterceptor { response(it) }.build()
        ChannelLogoRepository(cache, client, { _, _ -> error("bad provider body") }).refresh(url, 200)
        assertEquals(original, cache.read(key).asset); assertEquals(100L, cache.read(key).generation)
    }

    @Test fun concurrentRequestsForOneLogoAreDeduplicated() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it) }.build()
        val repository = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() })
        coroutineScope { (0..20).map { async { repository.refresh(url, 100) } }.awaitAll() }
        assertEquals(1, calls.get())
    }

    @Test fun parallelDownloadsNeverExceedTwoAndHonourPlaylistUserAgent() = runBlocking {
        val running = AtomicInteger(); val peak = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            assertEquals("custom-list-agent", it.request().header("User-Agent"))
            val n = running.incrementAndGet(); peak.accumulateAndGet(n, Math::max)
            try { Thread.sleep(20); response(it) } finally { running.decrementAndGet() }
        }.build()
        val repository = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() })
        coroutineScope { (0..9).map { async { repository.refresh("$url?channel=$it", 100, "custom-list-agent") } }.awaitAll() }
        assertTrue(peak.get() in 1..2); assertEquals(0, running.get())
    }

    @Test fun oversizedResponseIsCancelledBeforeDecodeAndKeepsTheOldThumbnail() = runBlocking {
        val cache = disk(); val original = cache.save(key, webpFixture(), 1, 1, null, null)
        var call: okhttp3.Call? = null
        val client = OkHttpClient.Builder().addInterceptor {
            call = it.call(); response(it, bytes = ByteArray(ChannelLogoRepository.MAX_DOWNLOAD_BYTES + 1))
        }.build()
        ChannelLogoRepository(cache, client, { _, _ -> error("oversized decode") }).refresh(url, 2)
        assertTrue(call!!.isCanceled()); assertEquals(original, cache.read(key).asset)
    }

    @Test fun oldLogoIsVisibleWhileASlowListRefreshIsStillDownloading() = runBlocking {
        val cache = disk(); val original = cache.save(key, webpFixture(), 1, 1, null, null)
        val started = CompletableDeferred<Unit>(); val release = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor {
            started.complete(Unit)
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            response(it)
        }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture(2) })
        val updating = launch { repository.refresh(url, 2) }
        try {
            withTimeout(3_000) { started.await() }
            assertEquals(original, withTimeout(1_000) { repository.observeAssets(url).first { it != null } })
        } finally { release.countDown(); updating.join() }
    }

    @Test fun providerRetryAfterSurvivesRestartAndIsNotBypassedByANewListGeneration() = runBlocking {
        val cache = disk(); val original = cache.save(key, webpFixture(), 1, 1, null, null)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet(); response(it, 429).newBuilder().header("Retry-After", "3600").build()
        }.build()
        var time = 10_000L
        val events = mutableListOf<String>()
        val diagnostics = ChannelLogoDiagnostics({ true }, { 0L }, { events.add(it) })
        ChannelLogoRepository(cache, client, { _, _ -> webpFixture() }, { time }, diagnostics).refresh(url, 2)
        assertEquals(listOf("channel_logo_failure reason=HTTP_RETRY background=false http=429 suppressed=0"), events)
        time += 600_000
        ChannelLogoRepository(ChannelLogoDiskCache(cache.root), client, { _, _ -> webpFixture() }, { time }).refresh(url, 3)
        assertEquals(1, calls.get()); assertEquals(original, cache.read(key).asset)
        time = 3_610_001
        ChannelLogoRepository(cache, client, { _, _ -> webpFixture() }, { time }).refresh(url, 3)
        assertEquals(2, calls.get())
    }

    @Test fun backgroundRetryAfterSurvivesRestartAndRecoversWithinTheSamePlaylistGeneration() = runBlocking {
        val cache = disk()
        val calls = AtomicInteger()
        var time = 10_000L
        val client = OkHttpClient.Builder().addInterceptor {
            if (calls.incrementAndGet() == 1) response(it, 503).newBuilder().header("Retry-After", "90").build()
            else response(it)
        }.build()
        fun repository() = ChannelLogoRepository(ChannelLogoDiskCache(cache.root), client, { _, _ -> webpFixture() }, { time })

        assertEquals(100_000L, repository().refresh(url, 100, background = true))
        time = 99_999
        assertEquals(100_000L, repository().refresh(url, 101, background = true))
        assertEquals(1, calls.get())
        time = 100_000
        assertNull(repository().refresh(url, 100, background = true))
        assertEquals(2, calls.get())
        assertNotNull(cache.read(key).asset)
    }

    @Test fun transientFailuresHaveABoundedRetryBudget() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it, 502) }.build()
        var time = 10_000L
        val repository = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() }, { time })
        repeat(2) {
            val next = time + ChannelLogoDiskCache.FAILURE_BACKOFF_MS
            assertEquals(next, repository.refresh(url, 100, background = true))
            time = next
        }
        assertNull(repository.refresh(url, 100, background = true))
        time += ChannelLogoDiskCache.FAILURE_BACKOFF_MS * 10
        assertNull(repository.refresh(url, 100, background = true))
        repository.refresh(url, 0)
        assertEquals(3, calls.get())
        repository.refresh(url, 101, background = true)
        assertEquals(4, calls.get())
    }

    @Test fun backgroundRevalidationRetriesWithoutRemovingTheCachedThumbnail() = runBlocking {
        val cache = disk()
        val old = cache.save(key, webpFixture(1), 100L, 1L, "logo-v1", null)
        val calls = AtomicInteger()
        var time = 10_000L
        val client = OkHttpClient.Builder().addInterceptor {
            assertEquals("logo-v1", it.request().header("If-None-Match"))
            if (calls.incrementAndGet() == 1) response(it, 503).newBuilder().header("Retry-After", "90").build()
            else response(it).newBuilder().header("ETag", "logo-v2").build()
        }.build()
        fun repository() = ChannelLogoRepository(ChannelLogoDiskCache(cache.root), client, { _, _ -> webpFixture(2) }, { time })

        assertEquals(100_000L, repository().refresh(url, 200L, background = true))
        assertEquals(old, cache.read(key).asset)
        time = 99_999
        assertEquals(100_000L, repository().refresh(url, 200L, background = true))
        assertEquals(1, calls.get())
        assertEquals(old, cache.read(key).asset)

        time = 100_000
        assertNull(repository().refresh(url, 200L, background = true))
        assertEquals(2, calls.get())
        assertEquals(200L, cache.read(key).generation)
        assertNotEquals(old, cache.read(key).asset)
        assertArrayEquals(webpFixture(2), cache.read(key).asset?.file?.readBytes())
    }

    @Test fun backgroundRepairsMissingFileWithoutWaitingForAPlaylistUpdate() = runBlocking {
        val cache = disk()
        val original = cache.save(key, webpFixture(), 100, 1, "old-etag", null)
        assertTrue(original.file.delete())
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            assertNull(it.request().header("If-None-Match"))
            response(it)
        }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })

        repository.refresh(url, 100, background = true)
        repository.refresh(url, 100, background = true)

        assertEquals(1, calls.get())
        assertEquals(original, cache.read(key).asset)
        assertTrue(original.file.isFile)
    }

    @Test fun appUpgradeDoesNotRefillFilesEvictedByTheQuota() = runBlocking {
        val cache = ChannelLogoDiskCache(Files.createTempDirectory("logo-quota").toFile(), maxBytes = 64)
        cache.save(key, webpFixture(), 100, 1, null, null, appVersion = 10)
        val goodUrl = "https://example.invalid/recent.png"
        val goodKey = ChannelLogoDiskCache.key(goodUrl)
        val good = cache.save(goodKey, webpFixture(), 100, 2, null, null, appVersion = 10)
        assertTrue(cache.read(key).quotaEvicted)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it) }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() }, appVersion = 11)

        repository.refresh(url, 100, background = true)
        assertEquals(0, calls.get())
        assertEquals(good, cache.read(goodKey).asset)

        repository.refresh(url, 0)
        assertEquals(1, calls.get())
        assertNotNull(cache.read(key).asset)
    }

    @Test fun appUpgradeRetriesOldFailuresOnceAndKeepsGoodThumbnails() = runBlocking {
        val cache = disk()
        val goodUrl = "https://example.invalid/good.png"
        val goodKey = ChannelLogoDiskCache.key(goodUrl)
        val good = cache.save(goodKey, webpFixture(), 100, 1, "kept", null, appVersion = 10)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it, 404) }.build()
        fun repository(version: Int) = ChannelLogoRepository(ChannelLogoDiskCache(cache.root), client,
            { _, _ -> webpFixture() }, appVersion = version)

        repository(10).refresh(url, 100, background = true)
        repository(10).refresh(url, 100, background = true)
        assertEquals(1, calls.get())
        repeat(2) { repository(11).refresh(url, 100, background = true) }
        repository(11).refresh(goodUrl, 100, background = true)
        assertEquals(2, calls.get())
        assertEquals(good, cache.read(goodKey).asset)
        assertEquals("kept", cache.read(goodKey).etag)
    }

    @Test fun visibleRowUsesThePlaylistUserAgentInItsFirstRequest() = runBlocking {
        val cache = disk()
        val calls = AtomicInteger()
        val source = SourceEntity(id = 7, name = "Fixture", type = SourceType.M3U,
            url = "https://example.invalid/list.m3u", userAgent = "FixtureAgent", createdAt = 1, lastSyncAt = 100)
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            response(it, if (it.request().header("User-Agent") == source.userAgent) 200 else 403)
        }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() },
            sourceById = { id -> source.takeIf { it.id == id } })

        val row = withTimeout(3_000) { repository.observe(url, sourceId = source.id).first { it.asset != null } }
        repository.refresh(url, 100, userAgent = source.userAgent, background = true)

        assertEquals(cache.read(key).asset, row.asset)
        assertEquals(100L, cache.read(key).generation)
        assertEquals(1, calls.get())
    }

    @Test fun changedAgentRepairsOnlyForbiddenMissingLogosAcrossRestarts() = runBlocking {
        val cache = disk()
        val calls = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val agent = chain.request().header("User-Agent")
            calls += agent
            response(chain, if (agent == "CorrectedAgent") 200 else 403)
        }.build()
        fun repo() = ChannelLogoRepository(ChannelLogoDiskCache(cache.root), client, { _, _ -> webpFixture() }, { 1_000L })
        repo().refresh(url, 100, "OriginalAgent", background = true)
        assertNull(cache.read(key).asset)
        assertFalse(cache.root.resolve("$key.properties").readText().contains("OriginalAgent"))
        repo().refresh(url, 100, "OriginalAgent", background = true)
        repo().refresh(url, 0)
        assertEquals(1, calls.size)
        repo().refresh(url, 100, "CorrectedAgent", background = true)
        val saved = cache.read(key)
        assertNotNull(saved.asset)
        assertTrue(saved.deniedAgents.isEmpty())
        repo().refresh(url, 100, "AnotherAgent", background = true)
        assertEquals(saved, cache.read(key))
        assertEquals(listOf("OriginalAgent", "CorrectedAgent"), calls)
    }

    @Test fun sharedLogoDoesNotAlternateBetweenTwoRejectedAgents() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it, 403) }.build()
        val repo = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() }, { 1_000L })
        repeat(5) {
            repo.refresh(url, 100, "A", background = true)
            repo.refresh(url, 100, "B", background = true)
        }
        assertEquals(2, calls.get())
    }

    @Test fun changingAgentCannotBypass403RetryAfterOrRestart404() = runBlocking {
        var now = 1_000L
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) response(chain, 403).newBuilder().header("Retry-After", "90").build()
            else response(chain, 404)
        }.build()
        val repo = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() }, { now })
        repo.refresh(url, 100, "A", background = true)
        assertEquals(91_000L, repo.refresh(url, 100, "B", background = true))
        assertEquals(1, calls.get())
        now = 91_000L
        repo.refresh(url, 100, "B", background = true)
        repo.refresh(url, 100, "C", background = true)
        assertEquals(2, calls.get())
    }

    @Test fun visibleRowAndWorkerShareASingleRetryWhenCustomAgentIsCleared() = runBlocking {
        val calls = AtomicInteger()
        val source = SourceEntity(id = 1, name = "Fixture", type = SourceType.M3U,
            url = "https://example.invalid/list", userAgent = null, lastSyncAt = 100)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            response(chain, if (chain.request().header("User-Agent") == "Rejected") 403 else 200)
        }.build()
        val repo = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() }, { 1_000L }, sourceById = { source })
        repo.refresh(url, 100, "Rejected", background = true)
        coroutineScope {
            launch { repo.refresh(url, 0, sourceId = source.id) }
            launch { repo.refresh(url, 100, null, background = true) }
        }
        assertEquals(2, calls.get())
        assertNotNull(repo.disk.read(key).asset)
    }

    @Test fun resumedBackgroundBatchDoesNotRestartOldFailedDownloads() = runBlocking {
        val calls = AtomicInteger(); var time = 1_000L
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it, 404) }.build()
        val repository = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() }, { time })
        repository.refresh(url, 100, background = true)
        time += 20 * 60_000
        repository.refresh(url, 100, background = true)
        assertEquals(1, calls.get())
        repository.refresh(url, 101, background = true)
        assertEquals(2, calls.get())
    }

    @Test fun leavingARowCancelsItsQueuedDownloadWithoutCancellingThePlaylistWorker() = runBlocking {
        val arrived = java.util.concurrent.CountDownLatch(2); val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.add(it.request().url.encodedPath); arrived.countDown()
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            response(it)
        }.build()
        val repository = ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() })
        val workers = (1..2).map { launch { repository.refresh("https://example.invalid/worker-$it", 1) } }
        var row: Job? = null
        try {
            assertTrue(withContext(Dispatchers.IO) { arrived.await(3, java.util.concurrent.TimeUnit.SECONDS) })
            val subscribed = CompletableDeferred<Unit>()
            row = launch { repository.observe("https://example.invalid/offscreen").collect { subscribed.complete(Unit) } }
            withTimeout(3_000) { subscribed.await() }
            row.cancelAndJoin()
        } finally { row?.cancel(); release.countDown(); workers.joinAll() }
        assertEquals(2, calls.size); assertFalse(calls.contains("/offscreen"))
    }

    @Test fun cancelledHttpRequestCanBeRetriedImmediatelyByTheRowOrWorker() = runBlocking {
        for (background in listOf(false, true)) {
            val cache = disk()
            val started = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val events = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                if (calls.incrementAndGet() == 1) {
                    started.complete(Unit)
                    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                    while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                    check(chain.call().isCanceled())
                    throw java.io.IOException("call cancelled")
                }
                response(chain)
            }.build()
            val repository = ChannelLogoRepository(
                cache, client, { _, _ -> webpFixture() }, now = { 1_000L },
                diagnostics = ChannelLogoDiagnostics({ true }, { 0L }, { events.add(it) }),
            )
            val generation = if (background) 100L else 0L
            val request = launch {
                if (background) repository.refresh(url, generation, background = true)
                else repository.observe(url).collect {}
            }
            try { withTimeout(3_000) { started.await() } }
            finally { request.cancelAndJoin() }

            assertEquals(-1L, cache.read(key).attemptedGeneration)
            if (background) repository.refresh(url, generation, background = true)
            else withTimeout(3_000) { repository.observeAssets(url).first { it != null } }
            assertEquals(2, calls.get())
            assertNotNull(cache.read(key).asset)
            assertTrue(events.isEmpty())
        }
    }

    @Test fun diagnosticsClassifyFailuresWithoutLeakingRequestOrExceptionData() = runBlocking {
        val events = mutableListOf<String>()
        val diagnostics = ChannelLogoDiagnostics({ true }, { 0L }, { events.add(it) })
        val secretUrl = "https://example.invalid/token-must-not-leak"
        val failures = listOf(
            java.net.UnknownHostException(secretUrl) to "DNS",
            javax.net.ssl.SSLHandshakeException(secretUrl) to "TLS",
            java.net.SocketTimeoutException(secretUrl) to "TIMEOUT",
            java.io.IOException(secretUrl) to "NETWORK",
        )
        for ((failure, _) in failures) {
            val client = OkHttpClient.Builder().addInterceptor { throw failure }.build()
            ChannelLogoRepository(disk(), client, { _, _ -> webpFixture() }, diagnostics = diagnostics)
                .refresh(secretUrl, 1, background = true)
        }
        val missing = OkHttpClient.Builder().addInterceptor { response(it, 404) }.build()
        ChannelLogoRepository(disk(), missing, { _, _ -> webpFixture() }, diagnostics = diagnostics)
            .refresh(secretUrl, 1, background = true)
        val client = OkHttpClient.Builder().addInterceptor { response(it) }.build()
        ChannelLogoRepository(disk(), client, { _, _ -> error(secretUrl) }, diagnostics = diagnostics)
            .refresh(secretUrl, 1, background = true)
        val unwritable = Files.createTempFile("logo-audit-not-a-directory", ".tmp").toFile()
        try {
            ChannelLogoRepository(ChannelLogoDiskCache(unwritable), client, { _, _ -> webpFixture() }, diagnostics = diagnostics)
                .refresh(secretUrl, 1, background = true)
        } finally { unwritable.delete() }

        val expected = failures.map { it.second to null } + listOf("HTTP" to 404, "DECODE" to null, "STORAGE" to null)
        assertEquals(expected.map { (reason, http) ->
            "channel_logo_failure reason=$reason background=true http=$http suppressed=0"
        }, events)
    }

    @Test fun playlistLogoCanReadFromDiskWhileGuideLoadsAndDownloadAfterGuideFailure() = runBlocking {
        for (playlistCached in listOf(false, true)) {
            val guideUrl = "https://example.invalid/guide.png"
            val cache = disk()
            val saved = if (playlistCached) cache.save(key, webpFixture(), 1, 1, null, null) else null
            val entered = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls.add(chain.request().url.toString())
                if (chain.request().url.toString() == guideUrl) {
                    entered.complete(Unit)
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    response(chain, 404)
                } else response(chain)
            }.build()
            val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() })
            val guide = async { repository.observe(guideUrl).first { it.unavailable } }
            try {
                withTimeout(3_000) { entered.await() }
                assertFalse(guide.isCompleted)
                assertEquals(saved, repository.observe(url, allowDownload = false).first().asset)
                assertEquals(listOf(guideUrl), calls)
            } finally { release.countDown() }
            assertNull(withTimeout(3_000) { guide.await() }.asset)
            val fallback = withTimeout(3_000) { repository.observe(url).first { it.asset != null }.asset }
            assertEquals(cache.read(key).asset, fallback)
            assertEquals(if (playlistCached) listOf(guideUrl) else listOf(guideUrl, url), calls)
        }
    }

    @Test fun diagnosticsAreOptInAndRepeatedFailuresAreLimitedByOrigin() {
        var active = false
        var time = 0L
        val events = mutableListOf<String>()
        val diagnostics = ChannelLogoDiagnostics({ active }, { time }, { events.add(it) })
        val reason = ChannelLogoDiagnostics.Failure.HTTP
        diagnostics.record(reason, background = true, httpStatus = 404)
        assertTrue(events.isEmpty())
        active = true
        repeat(4) { diagnostics.record(reason, background = true, httpStatus = 404) }
        diagnostics.record(reason, background = false, httpStatus = 404)
        assertEquals(2, events.size)
        time += 60_000L
        diagnostics.record(reason, background = true, httpStatus = 404)
        assertEquals("channel_logo_failure reason=HTTP background=true http=404 suppressed=3", events.last())
    }

    @Test fun upgradeRetriesMissingLegacyLogosOnceWithoutDiscardingGoodLegacyCopies() = runBlocking {
        val cache = disk()
        cache.checked(key, cache.read(key), 100, 1_000, false)
        val goodUrl = "$url?good=1"; val goodKey = ChannelLogoDiskCache.key(goodUrl)
        val good = cache.save(goodKey, webpFixture(), 100, 1_000, null, null)
        for (legacyKey in listOf(key, goodKey)) {
            val file = cache.root.resolve("$legacyKey.properties")
            val properties = java.util.Properties().apply { file.inputStream().use(::load); remove("policyVersion") }
            file.outputStream().use { properties.store(it, null) }
        }
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { calls.incrementAndGet(); response(it) }.build()
        val repository = ChannelLogoRepository(cache, client, { _, _ -> webpFixture() }, { 1_001 })
        repository.refresh(url, 100, background = true)
        repository.refresh(url, 100, background = true)
        repository.refresh(goodUrl, 100, background = true)
        assertEquals(1, calls.get()); assertNotNull(cache.read(key).asset)
        assertEquals(good, cache.read(goodKey).asset)
    }

    @Test fun largerOriginalIsStagedOnDiskAndRemovedAfterConversion() = runBlocking {
        val cache = disk(); val bytes = ByteArray(3 * 1024 * 1024) { 7 }
        val client = OkHttpClient.Builder().addInterceptor {
            response(it, bytes = bytes).newBuilder().header("Content-Type", "image/png").build()
        }.build()
        var staged: java.io.File? = null
        ChannelLogoRepository(cache, client, { file, _ ->
            staged = file; assertEquals(bytes.size.toLong(), file.length())
            assertEquals(7, file.inputStream().use { it.read() }); webpFixture()
        }).refresh(url, 100)
        assertNotNull(cache.read(key).asset); assertNotNull(staged); assertFalse(staged!!.exists())
        assertTrue(cache.root.listFiles().orEmpty().none { it.extension == "part" })
    }

    @Test fun failedOrCancelledConversionRemovesStagedOriginal() = runBlocking {
        for (cancel in listOf(false, true)) {
            val cache = disk(); val client = OkHttpClient.Builder().addInterceptor { response(it) }.build()
            val entered = CompletableDeferred<Unit>(); var staged: java.io.File? = null
            val repository = ChannelLogoRepository(cache, client, { file, _ ->
                staged = file; entered.complete(Unit)
                if (cancel) awaitCancellation() else error("broken image")
            })
            val job = launch { repository.refresh(url, 100) }
            withTimeout(3_000) { entered.await() }
            if (cancel) job.cancelAndJoin() else job.join()
            assertFalse(staged!!.exists()); assertNull(cache.read(key).asset)
            assertTrue(cache.root.listFiles().orEmpty().none { it.extension == "part" })
        }
    }

    @Test fun svgMimeHintIsForwardedFromResponseBodyOrFileExtension() = runBlocking {
        val types = listOf("image/svg+xml; charset=utf-8", "application/octet-stream", null)
        for (type in types) {
            val cache = disk()
            val client = OkHttpClient.Builder().addInterceptor {
                response(it).newBuilder().body(byteArrayOf(1).toResponseBody(type?.toMediaType())).build()
            }.build()
            var received: String? = null
            ChannelLogoRepository(cache, client, { _, mime -> received = mime; webpFixture() })
                .refresh("https://example.invalid/LOGO.SVG", 1)
            assertEquals(if (type?.startsWith("image/svg+xml") == true) type else "image/svg+xml", received)
        }
    }

    @Test fun oversizedUnknownLengthDownloadIsCancelledAndItsStagingFileIsRemoved() = runBlocking {
        val cache = disk(); val original = cache.save(key, webpFixture(), 1, 1, null, null)
        var call: okhttp3.Call? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            call = chain.call()
            val body = object : okhttp3.ResponseBody() {
                val content = okio.Buffer().write(ByteArray(ChannelLogoRepository.MAX_DOWNLOAD_BYTES + 1))
                override fun contentType(): okhttp3.MediaType? = null
                override fun contentLength(): Long = -1
                override fun source(): okio.BufferedSource = content
            }
            response(chain).newBuilder().body(body).build()
        }.build()
        ChannelLogoRepository(cache, client, { _, _ -> error("oversized decode") }).refresh(url, 2)
        assertTrue(call!!.isCanceled()); assertEquals(original, cache.read(key).asset)
        assertTrue(cache.root.listFiles().orEmpty().none { it.extension == "part" })
    }
}
