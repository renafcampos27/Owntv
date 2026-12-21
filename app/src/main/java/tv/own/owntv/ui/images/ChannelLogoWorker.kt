package tv.own.owntv.ui.images

import android.content.Context
import android.os.SystemClock
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit
import tv.own.owntv.core.database.dao.ChannelDao
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.epg.EpgLogoStore

internal object ChannelLogoScheduler {
    private const val WORK = "owntv-channel-logos"
    suspend fun observe(context: Context, logos: Flow<Map<String, String>>) {
        GlobalContext.get().get<SourceDao>().observeAll()
            .map { sources -> sources.filter { it.syncLive }.map { Triple(it.id, it.lastSyncAt, it.userAgent) } }.distinctUntilChanged()
            .combine(logos) { _, _ -> Unit }
            .collect {
                enqueue(context, ExistingWorkPolicy.REPLACE)
            }
    }

    private fun enqueue(context: Context, policy: ExistingWorkPolicy, delayMs: Long = 0): Operation {
        val request = OneTimeWorkRequestBuilder<ChannelLogoWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build())
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()
        return WorkManager.getInstance(context).enqueueUniqueWork(WORK, policy, request)
    }

    suspend fun scheduleRetry(context: Context, retryAt: Long) {
        // A playlist sync replaces this chain and computes new deadlines from persisted logo records.
        val delayMs = (retryAt - System.currentTimeMillis()).coerceAtLeast(0)
        enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE, delayMs).await()
    }
}

/** The normal WorkManager constructor also works after process death; no Activity is needed. */
class ChannelLogoWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val koin = GlobalContext.get()
        val repository = koin.get<ChannelLogoRepository>()
        val sources = koin.get<SourceDao>()
        val channels = koin.get<ChannelDao>()
        val start = SystemClock.elapsedRealtime()
        var timedOut = false
        var nextRetryAt: Long? = null
        try {
            // WorkManager may start with no Activity and no displayed logos yet.
            val icons = EpgLogoStore.observeIcons(koin.get(), koin.get()).first()
            val stable = refreshChannelLogoCatalog(repository, sources, channels, icons, onRetryAt = { retryAt ->
                if (retryAt < Long.MAX_VALUE) nextRetryAt = minOf(nextRetryAt ?: retryAt, retryAt)
            }) {
                if (SystemClock.elapsedRealtime() - start > 7 * 60_000L) timedOut = true
                !timedOut
            }
            if (!stable || (timedOut && runAttemptCount < 3)) return Result.retry()
            nextRetryAt?.let { ChannelLogoScheduler.scheduleRetry(applicationContext, it) }
            return Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }
}

internal suspend fun refreshChannelLogoCatalog(
    repository: ChannelLogoRepository,
    sources: SourceDao,
    channels: ChannelDao,
    icons: Map<String, String>,
    preloadLimit: Int = 8192,
    onRetryAt: (Long) -> Unit = {},
    canDownload: () -> Boolean,
): Boolean {
    val catalog = sources.observeAll().first().filter { it.syncLive }
    val inactive = repository.pruneCandidates()
    val preloaded = mutableSetOf<String>()
    catalogWalk@ for (source in catalog) {
        var cursor = -1L
        val generation = source.lastSyncAt ?: source.createdAt
        suspend fun download(urls: List<String>, hasFallback: Set<String> = emptySet()): Set<String> {
            val pending = ArrayList<String>()
            for (url in urls.distinct()) {
                if (preloaded.size >= preloadLimit || !canDownload()) break
                preloaded.add(ChannelLogoDiskCache.key(url))
                pending.add(url)
            }
            val unavailable = mutableSetOf<String>()
            for (batch in pending.chunked(2)) {
                if (!canDownload()) break
                coroutineScope {
                    batch.map { url ->
                        async {
                            val retryAt = repository.refresh(url, generation, source.userAgent, background = true)
                            val missing = url in hasFallback && retryAt == null &&
                                repository.needsPlaylistFallback(url, generation)
                            Triple(url, retryAt, missing)
                        }
                    }.awaitAll().forEach { (url, retryAt, missing) ->
                        if (missing) unavailable.add(url)
                        retryAt?.let(onRetryAt)
                    }
                }
            }
            return unavailable
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val canPreload = preloaded.size < preloadLimit && canDownload()
            if (!canPreload && inactive.isEmpty()) break@catalogWalk
            val current = sources.getById(source.id)
            if (current == null || !current.syncLive || current.lastSyncAt != source.lastSyncAt ||
                current.userAgent != source.userAgent) return false
            val page = channels.logoPage(source.id, cursor, 200)
            if (page.isEmpty()) break
            val logos = page.mapNotNull { ref ->
                val guide = EpgLogoStore.iconFor(ref.epgChannelId, icons).httpLogo()
                val playlist = ref.logoUrl.httpLogo()
                val primary = guide ?: playlist ?: return@mapNotNull null
                val fallback = playlist?.takeUnless { it == primary }
                if (inactive.isNotEmpty()) {
                    inactive.remove(ChannelLogoDiskCache.key(primary))
                    fallback?.let { inactive.remove(ChannelLogoDiskCache.key(it)) }
                }
                primary to fallback
            }
            if (canPreload) {
                val hasFallback = logos.filter { it.second != null }.mapTo(mutableSetOf()) { it.first }
                val unavailable = download(logos.map { it.first }, hasFallback)
                download(logos.mapNotNull { (primary, fallback) -> fallback.takeIf { primary in unavailable } })
            }
            cursor = page.last().id
        }
    }
    val latest = sources.observeAll().first().filter { it.syncLive }
    if (latest.associate { it.id to (it.lastSyncAt to it.userAgent) } !=
        catalog.associate { it.id to (it.lastSyncAt to it.userAgent) }) return false
    currentCoroutineContext().ensureActive()
    repository.pruneInactive(inactive)
    return true
}

private fun String?.httpLogo(): String? = this?.trim()?.takeIf {
    it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
}
