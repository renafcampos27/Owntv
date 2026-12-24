package tv.own.owntv.features.home

import androidx.compose.runtime.Immutable

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.own.owntv.core.database.dao.CategoryDao
import tv.own.owntv.core.database.dao.ChannelDao
import tv.own.owntv.core.database.dao.MovieDao
import tv.own.owntv.core.database.dao.ProfileDao
import tv.own.owntv.core.database.dao.SeriesDao
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.database.dao.TrendingDao
import tv.own.owntv.core.database.dao.resolveExistingProfileId
import tv.own.owntv.core.database.entity.ChannelEntity
import tv.own.owntv.core.database.entity.MetadataCacheEntity
import tv.own.owntv.core.home.GuideSliceState
import tv.own.owntv.core.home.HeroItem
import tv.own.owntv.core.home.HomeFeedReader
import tv.own.owntv.core.home.TrendingHomeItem
import tv.own.owntv.core.home.homeKey
import tv.own.owntv.core.launcher.LauncherContinuationItem
import tv.own.owntv.core.launcher.LauncherContinuationKind
import tv.own.owntv.core.model.HomeConfig
import tv.own.owntv.core.model.MediaType
import tv.own.owntv.core.metadata.MetadataImages
import tv.own.owntv.core.metadata.MetadataRepository
import tv.own.owntv.core.settings.SettingsRepository
import tv.own.owntv.core.stalker.StreamUrlResolver
import tv.own.owntv.player.HeroPreviewEngine
import tv.own.owntv.player.LiveStreamQuirks

@Immutable
data class HomeHeroMetadata(
    val backdropUrl: String? = null,
    val logoUrl: String? = null,
    val plot: String? = null,
)

@Immutable
data class TrendingDetailsMetadata(
    val cache: MetadataCacheEntity?,
    val tmdbWins: Boolean,
)

@Immutable
data class HomeUiState(
    val trendingItems: List<TrendingHomeItem> = emptyList(),
    val activeTrendingIndex: Int = 0,
    val trendingPreferredLanguage: String = "EN",
    val trendingSeasonCounts: Map<Long, Int> = emptyMap(),
    val heroItems: List<HeroItem> = emptyList(),
    val activeHeroIndex: Int = 0,
    val continueMovies: List<LauncherContinuationItem> = emptyList(),
    val continueSeries: List<LauncherContinuationItem> = emptyList(),
    val heroMetadata: Map<String, HomeHeroMetadata> = emptyMap(),
    val continuationArtwork: Map<String, String> = emptyMap(),
    val recentLive: List<ChannelEntity> = emptyList(),
    val favoriteLive: List<ChannelEntity> = emptyList(),
    val config: HomeConfig = HomeConfig(hidden = setOf(tv.own.owntv.core.model.HomeRow.TRENDING, tv.own.owntv.core.model.HomeRow.CONTINUE_MOVIES, tv.own.owntv.core.model.HomeRow.CONTINUE_SERIES, tv.own.owntv.core.model.HomeRow.RECENT_CHANNELS)),
    val recentGuide: GuideSliceState = GuideSliceState(),
    val favoriteGuide: GuideSliceState = GuideSliceState(),
    /**
     * True until the first [HomeViewModel.loadHomeData] completes. Home's queries are profile-scoped and
     * already indexed, but on a cold boot their first reads come off slow eMMC (pages not yet in the OS
     * page cache) — that's the ~half-second gap between the shell painting and `home-data`. While that
     * runs we render a skeleton so the landing screen paints its *structure* instantly instead of flashing
     * the empty state (which looks wrong for a user who does have history). Flips to false the moment real
     * data publishes, and stays false thereafter (refreshes don't re-skeleton).
     */
    val isLoading: Boolean = true,
)

/** What the shared top-bar Continue chip points at (Batch 7). */
enum class ContinueKind { LIVE, MOVIE, EPISODE }
enum class ContinueAction { RESUME, PLAY, NEXT_UP, LAST_CHANNEL }

/** A single resumable target: semantic action and display name. */
@Immutable
data class ContinueTarget(
    val kind: ContinueKind,
    /** Display name (movie/series/channel). */
    val name: String,
    val action: ContinueAction,
    val channelId: Long = -1L,
    val movieId: Long = -1L,
    val seriesId: Long = -1L,
    val episodeId: Long = -1L,
    val positionMs: Long = 0L,
)

private fun createHomeViewModelScope(): kotlinx.coroutines.CoroutineScope {
    val dispatcher = if (android.os.Looper.getMainLooper() != null) {
        Dispatchers.Main.immediate
    } else {
        Dispatchers.Unconfined
    }
    return kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
}

class HomeViewModel(
    private val feed: HomeFeedReader,
    private val movieDao: MovieDao,
    private val seriesDao: SeriesDao,
    private val channelDao: ChannelDao,
    private val categoryDao: CategoryDao,
    private val sourceDao: SourceDao,
    private val settings: SettingsRepository,
    private val profileDao: ProfileDao,
    private val heroPreviewEngine: HeroPreviewEngine,
    private val historyDao: tv.own.owntv.core.database.dao.HistoryDao,
    private val progressDao: tv.own.owntv.core.database.dao.ProgressDao,
    private val metadata: MetadataRepository,
    private val trendingDao: TrendingDao,
    private val streamUrlResolver: StreamUrlResolver,
) : ViewModel(createHomeViewModelScope()) {
    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    /**
     * Single entry point for "rebuild the Home rails". Every trigger goes through here rather than
     * calling loadHomeData directly, because there is more than one of them and on a cold start they
     * all fire at once: the trending-table observer below gets Room's immediate first emission, and the
     * shell runs its own refresh as soon as Home is the selected section. Measured on a TCL, that put
     * two full loads — ~15 dependent queries each — on the database concurrently at the single most
     * contended moment of launch, and the two completion stamps landed 6ms apart, so the second one was
     * pure duplicated work. Conflating buffer + debounce collapses that burst into one load, and
     * collectLatest keeps a genuine post-sync invalidation from queueing behind a stale in-flight pass.
     */
    private val reloadRequests = MutableSharedFlow<Long?>(
        replay = 1, // the first request is emitted before the collector below is running — don't lose it
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    // --- Batch 7: the single most-recent resumable item, for the shared top-bar Continue chip. ---
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val continueTarget: StateFlow<ContinueTarget?> = settings.activeProfileId
        .flatMapLatest { pid ->
            if (pid < 0) flowOf(null)
            else historyDao.observeMostRecent(pid).map { h -> h?.takeIf { it.mediaType == MediaType.LIVE }?.let { resolveContinue(pid, it) } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private suspend fun resolveContinue(
        pid: Long,
        h: tv.own.owntv.core.database.entity.WatchHistoryEntity,
    ): ContinueTarget? = when (h.mediaType) {
        MediaType.MOVIE -> movieDao.getById(h.itemId)?.let { m ->
            if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, m.categoryId, profileDao, categoryDao)) return@let null
            val pos = progressDao.get(pid, MediaType.MOVIE, m.id)?.positionMs ?: 0L
            ContinueTarget(ContinueKind.MOVIE, m.name, if (pos > 0) ContinueAction.RESUME else ContinueAction.PLAY, movieId = m.id, positionMs = pos)
        }
        MediaType.EPISODE -> seriesDao.getEpisodeById(h.itemId)?.let { ep ->
            seriesDao.getSeriesById(ep.seriesId)?.let { s ->
                if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, s.categoryId, profileDao, categoryDao)) return@let null
                val pos = progressDao.get(pid, MediaType.EPISODE, ep.id)?.positionMs ?: 0L
                ContinueTarget(ContinueKind.EPISODE, s.name, if (pos > 0) ContinueAction.RESUME else ContinueAction.NEXT_UP, seriesId = ep.seriesId, episodeId = ep.id, positionMs = pos)
            }
        }
        MediaType.LIVE -> channelDao.getById(h.itemId)?.let { c ->
            if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, c.categoryId, profileDao, categoryDao)) return@let null
            ContinueTarget(ContinueKind.LIVE, c.name, ContinueAction.LAST_CHANNEL, channelId = c.id)
        }
        else -> null
    }

    private val _heroFocused = MutableStateFlow(false)
    @Volatile
    private var heroFocusExplicitlySet = false
    private val _previewEnabled = MutableStateFlow(true)
    @Volatile
    private var heroPreviewSettingEnabled = true
    private val _channelTransitionActive = MutableStateFlow(false)
    val channelTransitionActive: StateFlow<Boolean> = _channelTransitionActive.asStateFlow()
    private val _selectedPreviewHero = MutableStateFlow<HeroItem?>(null)
    private val previewGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var previewJob: kotlinx.coroutines.Job? = null
    private val channelOpenGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var channelOpenJob: kotlinx.coroutines.Job? = null
    private val _lastHeroInteractionMs = MutableStateFlow(0L)
    private val resolvingHeroKeys = mutableSetOf<String>()
    private val resolvingContinuationArtworkKeys = mutableSetOf<String>()

    // Declared HERE, below every property it touches: viewModelScope is Main.immediate, so with the
    // settings already in memory these collectors run while this object is still being built.
    init {
        viewModelScope.launch {
            reloadRequests.collectLatest { known ->
                (known ?: currentProfileId())?.let { profileId ->
                    loadHomeData(profileId)
                }
            }
        }
        // Room invalidates this after the worker atomically replaces a snapshot, so Home updates even
        // when the user stays on the screen throughout a background post-sync refresh.
        //
        // drop(1) discards Room's *initial* emission, which carries no news: it fires the moment this
        // flow is collected, and loadHomeData reads the trending table itself anyway, so acting on it
        // only duplicated the load the shell already asks for when Home becomes the selected section.
        // On a cold start that duplicate was the single largest delay on the screen — the two triggers
        // arrived hundreds of milliseconds apart, so no amount of coalescing could merge them without
        // holding the first one back. Only genuine post-first invalidations reach here now.
        viewModelScope.launch {
            trendingDao.observeAllItems().drop(1).collect {
                reloadRequests.emit(null)
            }
        }
        viewModelScope.launch {
            settings.heroPreviewEnabled.collect { enabled ->
                heroPreviewSettingEnabled = enabled
                if (!enabled) {
                    stopPreview()
                }
            }
        }
    }

    val lastHeroInteractionMs: StateFlow<Long> = _lastHeroInteractionMs.asStateFlow()

    val isPreviewActive: StateFlow<Boolean> =
        combine(
            _heroFocused,
            _previewEnabled,
            settings.heroPreviewEnabled,
            _channelTransitionActive,
            _uiState,
        ) { focused, enabled, setting, transitionActive, state ->
            focused && enabled && setting && !transitionActive && state.heroItems.isNotEmpty()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setPreviewEnabled(enabled: Boolean) {
        _previewEnabled.value = enabled
        if (!enabled) {
            invalidatePendingPreview()
        } else if (channelOpenJob?.isActive != true) {
            _channelTransitionActive.value = false
        }
    }

    fun setHeroFocused(focused: Boolean) {
        heroFocusExplicitlySet = true
        _heroFocused.value = focused
        if (!focused) {
            invalidatePendingPreview()
        }
    }

    val activeChannelOpenGeneration: Long
        get() = channelOpenGeneration.get()

    fun isChannelOpenGenerationCurrent(generation: Long): Boolean =
        channelOpenGeneration.get() == generation

    fun onChannelTransitionFinished(expectedGeneration: Long? = null) {
        if (expectedGeneration != null && channelOpenGeneration.get() != expectedGeneration) return
        if (channelOpenJob?.isActive != true) {
            _channelTransitionActive.value = false
        }
    }

    fun navigateHero(index: Int) {
        val items = _uiState.value.heroItems
        if (index !in items.indices) return
        val nextHero = items[index]
        val changed = _uiState.value.activeHeroIndex != index ||
            (_selectedPreviewHero.value != null && _selectedPreviewHero.value != nextHero)
        _uiState.value = _uiState.value.copy(activeHeroIndex = index)
        if (changed) {
            stopPreview()
        }
    }

    fun navigateTrending(index: Int) {
        val items = _uiState.value.trendingItems
        if (index !in items.indices) return
        _uiState.value = _uiState.value.copy(activeTrendingIndex = index)
    }

    /** Re-resolve the exact saved provider row immediately before an action in case a sync replaced it. */
    suspend fun revalidateTrendingItem(item: TrendingHomeItem): TrendingHomeItem? = withContext(Dispatchers.IO) {
        when (item) {
            is TrendingHomeItem.Movie -> movieDao.getById(item.movie.id)
                ?.takeIf { it.sourceId == item.snapshot.sourceId }
                ?.let { item.copy(movie = it) }
            is TrendingHomeItem.Series -> seriesDao.getSeriesById(item.series.id)
                ?.takeIf { it.sourceId == item.snapshot.sourceId }
                ?.let { item.copy(series = it) }
        }
    }

    /** Load the same full cached TMDB payload used by Movies/Series details, using Trending's exact id. */
    suspend fun resolveTrendingDetails(item: TrendingHomeItem): TrendingDetailsMetadata = withContext(Dispatchers.IO) {
        val config = settings.metadataConfig()
        val cache = when (item) {
            is TrendingHomeItem.Movie -> metadata.resolveKnownMovie(item.movie, item.snapshot.tmdbId)
            is TrendingHomeItem.Series -> metadata.resolveKnownSeries(item.series, item.snapshot.tmdbId)
        }
        TrendingDetailsMetadata(cache = cache, tmdbWins = config.mode.tmdbWins)
    }

    fun onHeroUserNavigate(index: Int) {
        if (channelOpenJob?.isActive != true) {
            _channelTransitionActive.value = false
        }
        _lastHeroInteractionMs.value = System.currentTimeMillis()
        navigateHero(index)
        resolveHeroMetadata(index)
    }

    fun resolveSeriesContinuationArtwork(item: LauncherContinuationItem) {
        if (item.kind != LauncherContinuationKind.EPISODE) return
        if (_uiState.value.continuationArtwork.containsKey(item.stableKey)) return
        if (!resolvingContinuationArtworkKeys.add(item.stableKey)) return

        viewModelScope.launch {
            try {
                delay(250)
                val art = withContext(Dispatchers.IO) { seriesContinuationArtwork(item) } ?: return@launch
                _uiState.value = _uiState.value.copy(
                    continuationArtwork = _uiState.value.continuationArtwork + (item.stableKey to art),
                )
            } finally {
                resolvingContinuationArtworkKeys.remove(item.stableKey)
            }
        }
    }

    private fun invalidatePendingPreview(): Long {
        val gen = previewGeneration.incrementAndGet()
        _selectedPreviewHero.value = null
        previewJob?.cancel()
        previewJob = null
        return gen
    }

    private fun isPreviewAuthorized(): Boolean =
        (!heroFocusExplicitlySet || _heroFocused.value) &&
            _previewEnabled.value &&
            heroPreviewSettingEnabled &&
            !_channelTransitionActive.value

    private fun isHeroStillSelected(hero: HeroItem): Boolean {
        if (_selectedPreviewHero.value != hero) return false
        val state = _uiState.value
        if (state.heroItems.isNotEmpty()) {
            val activeHero = state.heroItems.getOrNull(state.activeHeroIndex) ?: return false
            if (activeHero != hero) return false
        }
        return true
    }

    private suspend fun canStartPreview(
        generation: Long,
        hero: HeroItem,
        canProceed: () -> Boolean,
    ): Boolean =
        previewGeneration.get() == generation &&
            kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != false &&
            isPreviewAuthorized() &&
            isHeroStillSelected(hero) &&
            canProceed()

    fun stopPreview() {
        invalidatePendingPreview()
        if (channelOpenJob?.isActive != true) {
            heroPreviewEngine.stop()
        }
    }

    fun hasActivePreview(): Boolean =
        previewJob?.isActive == true || heroPreviewEngine.hasActiveSession

    /**
     * Start the hero preview for [hero] with the SAME request identity the player would use: the
     * playlist's User-Agent plus the item's own headers. Without them a source that needs a custom UA or
     * a Referer had a home screen that 403'd on every preview while the item itself played fine.
     */
    suspend fun startPreview(
        hero: HeroItem,
        dwellDelayMs: Long = 0L,
        canProceed: () -> Boolean = { true },
    ): Boolean {
        if (!isPreviewAuthorized() || !canProceed()) return false
        val initialItems = _uiState.value.heroItems
        if (initialItems.isNotEmpty() && initialItems.getOrNull(_uiState.value.activeHeroIndex) != hero) {
            return false
        }
        val generation = invalidatePendingPreview()
        _selectedPreviewHero.value = hero
        val callerJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        val job = kotlinx.coroutines.SupervisorJob(callerJob)
        previewJob = job
        return try {
            withContext(job) {
                if (!canStartPreview(generation, hero, canProceed)) return@withContext false
                if (dwellDelayMs > 0L) {
                    delay(dwellDelayMs)
                    if (!canStartPreview(generation, hero, canProceed)) return@withContext false
                }
                val (src, resolvedUrl) = withContext(Dispatchers.IO) {
                    val source = runCatching { sourceDao.getById(hero.sourceId) }.getOrNull()
                    val url = when (hero) {
                        is HeroItem.LiveHero -> try {
                            streamUrlResolver.resolve(hero.channel, preferHls = true, source = source)
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            null
                        }
                        else -> hero.streamUrl
                    }
                    source to url
                }
                if (resolvedUrl.isNullOrBlank()) return@withContext false
                if (!canStartPreview(generation, hero, canProceed)) return@withContext false
                val singleSession = (src?.maxConnections ?: Int.MAX_VALUE) <= 1 ||
                    LiveStreamQuirks.needsCleanSessionTeardown(resolvedUrl)
                if (!canStartPreview(generation, hero, canProceed)) return@withContext false
                heroPreviewEngine.play(
                    url = resolvedUrl,
                    seekToMs = hero.seekToMs,
                    userAgent = src?.userAgent,
                    httpHeaders = tv.own.owntv.core.network.StreamHeaders.forSource(src, hero.httpHeaders),
                    sourceId = hero.sourceId,
                    singleSession = singleSession,
                )
                true
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (callerJob != null && !callerJob.isActive) throw e
            false
        } finally {
            if (previewJob === job) {
                previewJob = null
            }
            job.complete()
        }
    }

    private fun beginChannelTransition(): Long {
        val openGen = channelOpenGeneration.incrementAndGet()
        _channelTransitionActive.value = true
        invalidatePendingPreview()
        return openGen
    }

    private suspend fun awaitPreviewStopForChannel(channelId: Long, openGen: Long): Boolean {
        val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        channelOpenJob = currentJob
        return try {
            if (channelOpenGeneration.get() != openGen) return false
            if (!heroPreviewEngine.hasActiveSession) {
                heroPreviewEngine.stop()
                return channelOpenGeneration.get() == openGen
            }
            val singleSession = heroPreviewEngine.hasSingleSessionPreview || withContext(Dispatchers.IO) {
                val channel = runCatching { channelDao.getById(channelId) }.getOrNull()
                val src = channel?.let { runCatching { sourceDao.getById(it.sourceId) }.getOrNull() }
                (src?.maxConnections ?: Int.MAX_VALUE) <= 1 ||
                    (channel != null && LiveStreamQuirks.needsCleanSessionTeardown(channel.streamUrl))
            }
            if (channelOpenGeneration.get() != openGen) return false
            val confirmed = heroPreviewEngine.stopAndAwaitRelease(requireConfirmation = singleSession)
            if (!confirmed) {
                if (channelOpenGeneration.get() == openGen) {
                    _channelTransitionActive.value = false
                }
                return false
            }
            channelOpenGeneration.get() == openGen
        } finally {
            if (channelOpenJob === currentJob && channelOpenGeneration.get() == openGen) {
                channelOpenJob = null
            }
        }
    }

    /**
     * Stops any active Home hero preview and awaits confirmation before opening [channelId].
     * For single-session providers (either the currently playing preview or the target channel),
     * opening the full player requires confirmed teardown so the server does not reject the second
     * connection; if teardown fails to confirm within the timeout, returns `false` to block opening.
     */
    suspend fun stopPreviewBeforeChannel(channelId: Long): Boolean {
        val openGen = beginChannelTransition()
        return awaitPreviewStopForChannel(channelId, openGen)
    }

    fun requestOpenChannel(
        channelId: Long,
        zapChannels: List<ChannelEntity>,
        scope: kotlinx.coroutines.CoroutineScope = viewModelScope,
        onPlayChannel: (Long, List<ChannelEntity>) -> Unit,
    ) {
        val openGen = beginChannelTransition()
        scope.launch {
            val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            channelOpenJob = currentJob
            try {
                if (awaitPreviewStopForChannel(channelId, openGen) && channelOpenGeneration.get() == openGen) {
                    onPlayChannel(channelId, zapChannels)
                }
            } finally {
                if (channelOpenJob === currentJob && channelOpenGeneration.get() == openGen) {
                    channelOpenJob = null
                }
            }
        }
    }

    /**
     * [profileId] lets a caller that already holds a *validated* active profile skip the lookup this
     * would otherwise do — a settings read plus a database round-trip that measured ~99ms on a TCL,
     * spent while the rails are still blank. The shell qualifies: it only composes once the launch
     * gate has confirmed the active id against Room's profile list. Everyone else passes nothing and
     * gets the lookup.
     */
    fun refresh(profileId: Long? = null) {
        reloadRequests.tryEmit(profileId?.takeIf { it >= 0 })
    }

    /**
     * The rails themselves are core's — the phone app builds the same feed from the same reader. What
     * stays here is what only a television does with it: the caches keyed to the previous pass, and the
     * hero carousel's position.
     */
    private suspend fun loadHomeData(profileId: Long) {
        val profileBeforeLoad = settings.activeProfileId.first()
        // A caller may already hold a validated profile (including first-entry setup). Preserve that
        // contract, while refusing a genuinely different active owner or a switch during the query.
        if (profileBeforeLoad >= 0L && profileBeforeLoad != profileId && currentProfileId() != profileId) return
        val data = feed.load(profileId, liveOnly = true)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (settings.activeProfileId.first() != profileBeforeLoad) return
        val previous = _uiState.value
        val selectedHero = _selectedPreviewHero.value
        if (selectedHero != null && data.heroItems.none { it.homeKey == selectedHero.homeKey }) {
            stopPreview()
        }
        _uiState.value = HomeUiState(
            trendingItems = data.trendingItems,
            activeTrendingIndex = previous.activeTrendingIndex
                .coerceIn(0, (data.trendingItems.size - 1).coerceAtLeast(0)),
            trendingPreferredLanguage = data.trendingPreferredLanguage,
            trendingSeasonCounts = data.trendingSeasonCounts,
            heroItems = data.heroItems,
            activeHeroIndex = retainedItemIndex(previous.heroItems.map { it.homeKey },
                previous.activeHeroIndex, data.heroItems.map { it.homeKey }),
            continueMovies = data.continueMovies,
            continueSeries = data.continueSeries,
            heroMetadata = previous.heroMetadata.filterKeys { key -> data.heroItems.any { it.homeKey == key } },
            continuationArtwork = previous.continuationArtwork
                .filterKeys { key -> data.continueSeries.any { it.stableKey == key } },
            recentLive = data.recentLive,
            favoriteLive = data.favoriteLive,
            config = data.config,
            recentGuide = data.recentGuide,
            favoriteGuide = data.favoriteGuide,
            isLoading = false,
        )
        tv.own.owntv.core.util.Perf.stamp("home-data")
    }

    private fun resolveHeroMetadata(index: Int) {
        val item = _uiState.value.heroItems.getOrNull(index) ?: return
        if (item is HeroItem.LiveHero) return

        val key = item.homeKey
        if (_uiState.value.heroMetadata.containsKey(key)) return
        if (!resolvingHeroKeys.add(key)) return

        viewModelScope.launch {
            try {
                delay(250)
                val current = _uiState.value.heroItems.getOrNull(_uiState.value.activeHeroIndex)
                if (current == null || current.homeKey != key) return@launch

                val resolved = withContext(Dispatchers.IO) { heroMetadata(item) } ?: return@launch
                _uiState.value = _uiState.value.copy(
                    heroMetadata = _uiState.value.heroMetadata + (key to resolved),
                )
            } finally {
                resolvingHeroKeys.remove(key)
            }
        }
    }

    private suspend fun heroMetadata(item: HeroItem): HomeHeroMetadata? = when (item) {
        is HeroItem.MovieHero -> metadata.resolveMovie(item.movie)?.let { cache ->
            HomeHeroMetadata(
                backdropUrl = MetadataImages.backdrop(cache.backdropPath, size = "w1280"),
                logoUrl = MetadataImages.logo(cache.logoPath),
                plot = cache.overview?.takeIf { it.isNotBlank() },
            )
        }
        is HeroItem.SeriesHero -> {
            val show = metadata.resolveSeries(item.series)
            val episode = if (show?.overview.isNullOrBlank()) metadata.resolveEpisode(item.series, item.episode) else null
            when {
                show != null || episode != null -> HomeHeroMetadata(
                    backdropUrl = MetadataImages.backdrop(show?.backdropPath, size = "w1280")
                        ?: MetadataImages.backdrop(episode?.backdropPath ?: episode?.posterPath, size = "w1280"),
                    logoUrl = MetadataImages.logo(show?.logoPath),
                    plot = show?.overview?.takeIf { it.isNotBlank() } ?: episode?.overview?.takeIf { it.isNotBlank() },
                )
                else -> null
            }
        }
        is HeroItem.LiveHero -> null
    }

    private suspend fun seriesContinuationArtwork(item: LauncherContinuationItem): String? {
        val episode = seriesDao.getEpisodeById(item.targetItemId) ?: return null
        val series = seriesDao.getSeriesById(episode.seriesId) ?: return null
        val episodeMeta = metadata.resolveEpisode(series, episode)
        val showMeta = if (episodeMeta == null) metadata.resolveSeries(series) else null
        return MetadataImages.backdrop(episodeMeta?.backdropPath ?: episodeMeta?.posterPath, size = "w780")
            ?: MetadataImages.backdrop(showMeta?.backdropPath, size = "w780")
            ?: series.backdropUrl?.takeIf { it.isNotBlank() }
            ?: series.posterUrl?.takeIf { it.isNotBlank() }
    }

    private suspend fun currentProfileId(): Long? {
        val preferred = settings.activeProfileId.first()
        return if (preferred >= 0) profileDao.resolveExistingProfileId(preferred) else null
    }

    companion object {
        const val PREVIEW_DWELL_MS = 520L
    }
}
