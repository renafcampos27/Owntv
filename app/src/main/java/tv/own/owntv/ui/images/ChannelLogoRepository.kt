package tv.own.owntv.ui.images

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.network.HttpRetryAfter
import tv.own.owntv.core.network.cancelBlockingCallWithCoroutine
import tv.own.owntv.ui.images.ChannelLogoDiagnostics.Failure
import java.io.File
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

internal data class ChannelLogoState(val asset: LogoAsset? = null, val unavailable: Boolean = false)

/** A failed update keeps the last good thumbnail; UI requests never wait on the main thread. */
internal class ChannelLogoRepository(
    internal val disk: ChannelLogoDiskCache,
    private val client: OkHttpClient,
    private val encode: suspend (File, String?) -> ByteArray,
    private val now: () -> Long = System::currentTimeMillis,
    private val diagnostics: ChannelLogoDiagnostics = ChannelLogoDiagnostics(),
    private val appVersion: Int = 0,
    private val sourceById: suspend (Long) -> SourceEntity? = { null },
) {
    companion object { const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024 }
    private class DeferredImage(val waitMs: Long) : IllegalStateException()
    private class OversizedImage : IllegalStateException()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(2)
    private val locks = Array(64) { Mutex() }
    private class ObservedLogo {
        val state = MutableStateFlow(ChannelLogoState())
        var observers = 0 // Updated only inside the map's per-key compute.
    }
    private val states = ConcurrentHashMap<String, ObservedLogo>()
    private val repaired = ConcurrentHashMap.newKeySet<String>()

    fun repair(url: String, asset: LogoAsset, sourceId: Long? = null) {
        val key = ChannelLogoDiskCache.key(url.trim())
        if (!repaired.add(key + asset.revision)) return
        scope.launch {
            locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
                runCatching { disk.invalidate(key, asset.revision) }
            }
            refresh(url, 0, sourceId = sourceId)
        }
    }

    fun observe(url: String, allowDownload: Boolean = true, sourceId: Long? = null): Flow<ChannelLogoState> = flow {
        val key = ChannelLogoDiskCache.key(url.trim())
        val observed = states.compute(key) { _, existing ->
            (existing ?: ObservedLogo()).also { it.observers++ }
        }!!
        try {
            withContext(Dispatchers.IO) {
                // Check disk before displaying a path, without waiting for an in-flight download.
                val previous = observed.state.value
                val cached = disk.read(key).asset
                if (cached != previous.asset) observed.state.compareAndSet(previous, ChannelLogoState(cached))
            }
            coroutineScope {
                val loading = if (allowDownload) launch(Dispatchers.IO) { refresh(url, 0, sourceId = sourceId) } else null
                // Leaving the row cancels its queued/active demand, not the independent playlist worker.
                try { emitAll(observed.state) } finally { loading?.cancel() }
            }
        } finally {
            states.computeIfPresent(key) { _, entry -> entry.takeIf { --it.observers > 0 } }
        }
    }

    /** Returns the next eligible background retry, if any, as a wall-clock deadline. */
    suspend fun refresh(
        url: String,
        generation: Long,
        userAgent: String? = null,
        background: Boolean = false,
        sourceId: Long? = null,
    ): Long? = withContext(Dispatchers.IO) {
        val key = ChannelLogoDiskCache.key(url.trim())
        locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            val record = disk.read(key)
            if (record.asset != null && record.generation >= generation) {
                states[key]?.state?.value = ChannelLogoState(record.asset)
                return@withLock null
            }
            val source = if (record.asset == null && sourceId != null) sourceById(sourceId) else null
            val requestedGeneration = source?.let { it.lastSyncAt ?: it.createdAt } ?: generation
            // A contextless request must not regress a record written by the playlist worker.
            val attemptGeneration = maxOf(requestedGeneration, record.attemptedGeneration)
            val agent = (source?.userAgent ?: userAgent)?.trim()?.takeIf { it.isNotEmpty() }
            // A shared URL can be used by several playlists. Remember rejected agents without
            // storing their text or turning a contextless UI lookup into a new request.
            val changedAfterDenial = record.asset == null && !record.quotaEvicted &&
                record.deniedAgents.isNotEmpty() && (background || source != null || userAgent != null) &&
                ChannelLogoDiskCache.key(agent.orEmpty()) !in record.deniedAgents
            val newAttempt = changedAfterDenial || requestedGeneration > record.attemptedGeneration || record.thumbnailMissing ||
                (record.asset == null && !record.quotaEvicted && (
                    record.policyVersion < ChannelLogoDiskCache.POLICY_VERSION || appVersion > record.attemptedAppVersion
                ))
            val time = now()
            val attempts = if (newAttempt) 0 else record.transientAttempts
            val retryAllowed = attempts in 1 until ChannelLogoDiskCache.MAX_TRANSIENT_ATTEMPTS
            val retryAt = if (retryAllowed && time >= record.attemptedAt) {
                retryDeadline(record.attemptedAt, record.retryAfterUntil)
            } else record.retryAfterUntil
            val shouldLoad = newAttempt || retryAllowed ||
                (!background && attempts == 0 && record.needsRefresh(requestedGeneration, time))
            if (!shouldLoad || time < retryAt) {
                states[key]?.state?.value = ChannelLogoState(record.asset, unavailable = record.asset == null)
                return@withLock retryAt.takeIf { background && shouldLoad && it > time }
            }
            states[key]?.state?.value = ChannelLogoState(record.asset)
            var staging: File? = null
            var failure = Failure.REQUEST
            var httpStatus: Int? = null
            var nextRetryAt: Long? = null
            try {
                permits.withPermit {
                    currentCoroutineContext().ensureActive()
                    val request = Request.Builder().url(url.trim()).apply {
                        header("Cache-Control", "no-cache")
                        agent?.let { header("User-Agent", it) }
                        if (record.asset != null) {
                            record.etag?.let { header("If-None-Match", it) }
                            record.modified?.let { header("If-Modified-Since", it) }
                        }
                    }.build()
                    val call = client.newCall(request)
                    val context = currentCoroutineContext()
                    data class Download(val file: File?, val mimeType: String?, val etag: String?, val modified: String?)
                    failure = Failure.NETWORK
                    val download = cancelBlockingCallWithCoroutine(call::cancel) {
                        call.execute().use { response ->
                            try {
                                if (!response.isSuccessful) {
                                    httpStatus = response.code
                                    failure = if (response.code == 429 || response.code == 503) Failure.HTTP_RETRY else Failure.HTTP
                                }
                                if (response.code == 304) {
                                    check(record.asset != null)
                                    Download(null, null, response.header("ETag") ?: record.etag, response.header("Last-Modified") ?: record.modified)
                                } else {
                                    if (response.code == 403 || response.code == 429 || response.code == 503) {
                                        HttpRetryAfter.delayMs(response.header("Retry-After"), now())
                                            ?.let { throw DeferredImage(it) }
                                    }
                                    check(response.isSuccessful)
                                    val body = response.body
                                    if (body.contentLength() > MAX_DOWNLOAD_BYTES) throw OversizedImage()
                                    val input = body.byteStream()
                                    failure = Failure.STORAGE
                                    val file = disk.newDownload().also { staging = it }
                                    val buffer = ByteArray(32 * 1024)
                                    file.outputStream().use { output ->
                                        var total = 0L
                                        while (true) {
                                            context.ensureActive()
                                            failure = Failure.NETWORK
                                            val n = input.read(buffer)
                                            failure = Failure.STORAGE
                                            if (n < 0) break
                                            if (total + n > MAX_DOWNLOAD_BYTES) throw OversizedImage()
                                            output.write(buffer, 0, n)
                                            total += n
                                        }
                                    }
                                    failure = Failure.NETWORK
                                    val reportedType = body.contentType()?.toString()
                                    val genericType = reportedType == null || reportedType.substringBefore(';').trim().equals("application/octet-stream", true)
                                    val type = if (genericType && response.request.url.encodedPath.endsWith(".svg", true)) "image/svg+xml" else reportedType
                                    Download(file, type, response.header("ETag"), response.header("Last-Modified"))
                                }
                            } catch (error: Exception) { call.cancel(); throw error }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    val file = download.file
                    val asset = if (file == null) {
                        failure = Failure.STORAGE
                        disk.checked(key, record, attemptGeneration, now(), true, download.etag, download.modified,
                            appVersion = appVersion)
                        record.asset
                    } else {
                        failure = Failure.DECODE
                        val thumbnail = encode(file, download.mimeType)
                        currentCoroutineContext().ensureActive()
                        failure = Failure.STORAGE
                        disk.save(key, thumbnail, attemptGeneration, now(), download.etag, download.modified, appVersion)
                    }
                    states[key]?.state?.value = ChannelLogoState(asset)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                // OkHttp can report a cancelled blocking read as IOException.
                currentCoroutineContext().ensureActive()
                val reason = when {
                    error is OversizedImage -> Failure.SIZE
                    failure != Failure.NETWORK -> failure
                    error is UnknownHostException -> Failure.DNS
                    error is SSLException -> Failure.TLS
                    error is InterruptedIOException -> Failure.TIMEOUT
                    else -> failure
                }
                val time = now()
                val wait = (error as? DeferredImage)?.waitMs ?: 0
                val providerDeadline = if (wait > 0L) deadline(time, wait) else 0L
                val transient = httpStatus in setOf(408, 429, 500, 502, 503, 504) ||
                    reason == Failure.NETWORK || reason == Failure.TIMEOUT || reason == Failure.DNS
                val transientAttempts = if (transient) attempts + 1 else 0
                val deniedAgents = if (httpStatus == 403 && record.asset == null) {
                    val prior = if (attemptGeneration == record.attemptedGeneration) record.deniedAgents else emptySet()
                    prior + ChannelLogoDiskCache.key(agent.orEmpty())
                } else emptySet()
                val saved = runCatching {
                    disk.checked(key, record, attemptGeneration, time, false, retryAfterUntil = providerDeadline,
                        appVersion = appVersion, transientAttempts = transientAttempts, deniedAgents = deniedAgents)
                }
                    .onFailure { if (reason != Failure.STORAGE) diagnostics.record(Failure.STORAGE, background) }
                if (saved.isSuccess && background &&
                    transientAttempts in 1 until ChannelLogoDiskCache.MAX_TRANSIENT_ATTEMPTS) {
                    nextRetryAt = retryDeadline(time, providerDeadline)
                }
                states[key]?.state?.value = ChannelLogoState(record.asset, unavailable = record.asset == null)
                diagnostics.record(reason, background, httpStatus.takeIf { reason == Failure.HTTP || reason == Failure.HTTP_RETRY })
            } finally { staging?.delete() }
            nextRetryAt
        }
    }

    private fun retryDeadline(time: Long, providerDeadline: Long): Long =
        if (providerDeadline > 0) maxOf(providerDeadline, deadline(time, 30_000L))
        else deadline(time, ChannelLogoDiskCache.FAILURE_BACKOFF_MS)

    private fun deadline(time: Long, wait: Long): Long =
        if (wait > Long.MAX_VALUE - time) Long.MAX_VALUE else time + wait

    suspend fun needsPlaylistFallback(url: String, generation: Long): Boolean = withContext(Dispatchers.IO) {
        val record = disk.read(ChannelLogoDiskCache.key(url))
        record.asset == null && !record.quotaEvicted && record.attemptedGeneration >= generation &&
            record.retryAfterUntil <= now()
    }

    suspend fun pruneCandidates(): MutableSet<String> = withContext(Dispatchers.IO) { disk.pruneCandidates() }

    suspend fun pruneInactive(inactive: Set<String>) = withContext(Dispatchers.IO) {
        disk.pruneInactive(inactive).forEach { key ->
            val state = states[key]?.state ?: return@forEach
            val current = state.value
            if (current.asset?.file?.isFile == false) state.compareAndSet(current, ChannelLogoState(unavailable = true))
        }
    }
}
