@file:OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)

package tv.own.owntv.features.live

import tv.own.owntv.core.R as CoreR
import tv.own.owntv.features.epg.EpgEditSession

import tv.own.owntv.core.epg.displayLogoUrl
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.cachedIn
import tv.own.owntv.core.network.StreamHeaders
import tv.own.owntv.core.player.enginePinKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.paging.filter
import androidx.paging.map
import tv.own.owntv.core.customize.CustomizationStore
import tv.own.owntv.core.customize.CustomizeKeys
import tv.own.owntv.features.customize.MoveTarget
import tv.own.owntv.core.live.StreamGrant
import tv.own.owntv.core.recording.RecordingSchedule
import tv.own.owntv.core.customize.SectionCustomizations
import tv.own.owntv.core.customize.applyCustomizations
import tv.own.owntv.core.customize.CategoryMove
import tv.own.owntv.core.customize.CategoryRailEditor
import tv.own.owntv.core.customize.MoveKind
import tv.own.owntv.core.customize.railCategories
import tv.own.owntv.core.customize.renamedChannels
import tv.own.owntv.core.content.SearchText
import tv.own.owntv.core.database.dao.CategoryDao
import tv.own.owntv.core.database.dao.ChannelDao
import tv.own.owntv.core.database.dao.ContentOrderDao
import tv.own.owntv.core.database.dao.CustomCategoryDao
import tv.own.owntv.core.database.dao.FavoriteDao
import tv.own.owntv.core.database.dao.HistoryDao
import tv.own.owntv.core.database.dao.ProfileDao
import tv.own.owntv.core.database.dao.SourceDao
import tv.own.owntv.core.database.dao.resolveExistingProfileId
import tv.own.owntv.core.database.transaction
import tv.own.owntv.core.database.entity.ChannelEntity
import tv.own.owntv.core.database.entity.CategoryEntity
import tv.own.owntv.core.database.entity.ContentOrderEntity
import tv.own.owntv.core.database.entity.FavoriteEntity
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.database.entity.WatchHistoryEntity
import tv.own.owntv.core.database.entity.playStreamUrl
import tv.own.owntv.core.launcher.LauncherIntegrationRepository
import tv.own.owntv.core.model.MediaType
import tv.own.owntv.core.util.throttleLatest
import tv.own.owntv.core.parser.XtEpgEntry
import tv.own.owntv.core.parser.XtreamClient
import tv.own.owntv.core.repository.activeSourceIds
import tv.own.owntv.core.repository.activeProfileSources
import tv.own.owntv.core.settings.LiveInitialFormat
import tv.own.owntv.core.settings.SettingsRepository
import tv.own.owntv.player.LiveProgramme
import tv.own.owntv.player.LiveStreamQuirks
import tv.own.owntv.player.OwnTVPlayer
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.core.live.LiveTimeshift
import tv.own.owntv.core.live.LiveKey
import tv.own.owntv.core.live.isChannelVisible
import tv.own.owntv.core.live.liveCountFlow
import tv.own.owntv.core.live.livePagingSource
import tv.own.owntv.core.live.parseLiveKey
import tv.own.owntv.core.live.serialize
import tv.own.owntv.core.live.EpgNowNext
import tv.own.owntv.core.live.LiveEpgReader
import tv.own.owntv.core.live.LiveArchiveUrls

/** A rail entry. Favorites/History carry an [icon] rendered inline before the title. */
@Immutable
data class LiveRailItem(
    val key: LiveKey,
    val title: String? = null,
    val icon: OwnTVIcon? = null,
    val providerName: String? = null,
)

class LiveViewModel(
    private val appContext: Context,
    private val channelDao: ChannelDao,
    private val categoryDao: CategoryDao,
    private val favoriteDao: FavoriteDao,
    private val historyDao: HistoryDao,
    private val userDataWriter: tv.own.owntv.core.backup.UserDataWriter,
    private val profileDao: ProfileDao,
    private val sourceDao: SourceDao,
    private val settings: SettingsRepository,
    private val xtreamClient: XtreamClient,
    private val customize: CustomizationStore,
    private val launcherIntegrationRepository: LauncherIntegrationRepository,
    private val epgDao: tv.own.owntv.core.database.dao.EpgDao,
    private val epgSourceStore: tv.own.owntv.core.epg.EpgSourceStore,
    val player: OwnTVPlayer,
    val previewEngine: tv.own.owntv.player.LivePreviewEngine,
    private val forceMpvStore: tv.own.owntv.core.player.ForceMpvStore,
    private val contentOrderDao: ContentOrderDao,
    private val customCategoryDao: CustomCategoryDao,
    private val streamUrlResolver: tv.own.owntv.core.stalker.StreamUrlResolver,
    private val epgRepository: tv.own.owntv.core.repository.EpgRepository,
    private val externalPlayerLauncher: tv.own.owntv.core.player.ExternalPlayerLauncher,
    private val recordings: tv.own.owntv.core.recording.RecordingManager,
    private val httpClient: okhttp3.OkHttpClient,
    private val streams: tv.own.owntv.core.live.OpenStreamRegistry,
    private val epgReader: LiveEpgReader,
    private val connectivity: tv.own.owntv.core.network.ConnectivityObserver,
    private val database: tv.own.owntv.core.database.OwnTVDatabase,
) : ViewModel() {
    // Construct before any initializer can create a controller or receive an opening callback.
    private val recoveryAttempts = ChannelAttemptSignal()

    private var localSession: tv.own.owntv.core.timeshift.LocalTimeshiftSession? = null
    private var localOwner: CatchupOwner? = null
    private var localClaim: tv.own.owntv.core.live.OpenStreamRegistry.Claim? = null
    private var localCleanup: Job? = null
    private val _localTimeshift = MutableStateFlow(false)
    val localTimeshift = _localTimeshift.asStateFlow()
    private data class LocalCopy(val session: tv.own.owntv.core.timeshift.LocalTimeshiftSession,
        val bookmark: tv.own.owntv.core.timeshift.LocalTimeshiftBookmark)
    private var retainedLocalCopy: LocalCopy? = null
    private var localCopyExpiry: Job? = null
    private var appForeground = false
    private data class BackgroundMpvTune(val owner: CatchupOwner, val requested: Boolean)
    private var backgroundMpvTune: BackgroundMpvTune? = null
    private var expiredLocalPrompt: Pair<Long, ChannelEntity>? = null
    private var localAbsolutePositionMs: Long? = null
    private var skipLocalResumeId: Long? = null
    private val _localCopyPlayback = MutableStateFlow(false)
    val localCopyPlayback = _localCopyPlayback.asStateFlow()
    private val _localResumeChannel = MutableStateFlow<ChannelEntity?>(null)
    val localResumeChannel = _localResumeChannel.asStateFlow()

    private fun rememberLocalPosition() {
        val session = localSession ?: return
        localAbsolutePositionMs = if (_localCopyPlayback.value) session.startOffsetMs() + player.position.value
            else previewEngine.localHlsResumePoint()?.let { session.absolutePosition(it.first, it.second) }
                ?: localAbsolutePositionMs
    }

    private suspend fun closeLocalTimeshift() {
        disposeLocalTimeshift()
        localCleanup?.join()
    }

    private fun disposeLocalTimeshift(expected: CatchupOwner? = null, retain: Boolean = true) {
        if (expected != null && localOwner != expected) return
        rememberLocalPosition()
        val session = localSession
        val claim = localClaim
        val owner = localOwner
        val position = localAbsolutePositionMs
        val oldCopy = retainedLocalCopy
        val copy = if (retain && session != null && owner != null && position != null && session.retainedDurationMs() > 0 &&
            session.status.value in listOf(tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.READY,
                tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.RECONNECTING,
                tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.ENDED)) LocalCopy(session,
            tv.own.owntv.core.timeshift.LocalTimeshiftBookmark(owner.profileId, owner.sourceId, owner.channelId,
                position, oldCopy?.takeIf { it.session === session }?.bookmark?.savedAtMs
                    ?: android.os.SystemClock.elapsedRealtime())) else null
        if (session == null && retain) return
        retainedLocalCopy = copy ?: if (retain) oldCopy else null
        val retainedAfterCleanup = retainedLocalCopy
        _localTimeshift.value = false; _localCopyPlayback.value = false
        localSession = null; localClaim = null; localOwner = null
        localAbsolutePositionMs = null
        localCopyExpiry?.cancel()
        val previous = localCleanup
        localCleanup = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            previous?.join()
            try {
                if (oldCopy != null && oldCopy.session !== retainedAfterCleanup?.session && oldCopy.session !== session) oldCopy.session.close()
                if (copy != null) session?.retainCopy() else session?.close()
            } finally { claim?.let(streams::release) }
        }
        retainedLocalCopy?.let { retained ->
            localCopyExpiry = viewModelScope.launch {
                // delay uses an awake clock; recheck elapsedRealtime and foreground also expires it.
                while (retainedLocalCopy === retained && localSession !== retained.session) {
                    val left = retained.bookmark.remainingLifetimeMs(android.os.SystemClock.elapsedRealtime())
                    if (left == 0L) { expireLocalCopy(resumePrompt = true); break }
                    delay(minOf(left, 60_000L))
                }
            }
        }
    }

    /** Only the parked temporary copy is disposable. Stored recordings are never visited here. */
    private fun expireLocalCopy(resumePrompt: Boolean = false) {
        val copy = retainedLocalCopy ?: return
        if (localSession === copy.session || copy.bookmark.remainingLifetimeMs(android.os.SystemClock.elapsedRealtime()) > 0) return
        retainedLocalCopy = null
        val prompted = _localResumeChannel.value
        _localResumeChannel.value = null
        if (resumePrompt && !appForeground && prompted != null) expiredLocalPrompt = copy.bookmark.profileId to prompted
        localCopyExpiry?.cancel()
        val previous = localCleanup
        localCleanup = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            previous?.join()
            copy.session.close()
        }
        if (resumePrompt && appForeground && prompted != null &&
            copy.bookmark.profileId == ctx.value.profileId && prompted.sourceId in ctx.value.sourceIds &&
            _previewChannel.value?.id == prompted.id) goLiveFromLocalCopy(prompted)
    }

    /** True when the live tuner owns this return, so ExoPlayer skips its independent restore. */
    fun onForeground(suppressResume: Boolean): Boolean {
        appForeground = true
        expireLocalCopy(resumePrompt = !suppressResume)
        // Never open a replacement stream in the background or for a different active profile.
        val expired = expiredLocalPrompt
        expiredLocalPrompt = null
        if (expired != null && !suppressResume && expired.first == ctx.value.profileId &&
            expired.second.sourceId in ctx.value.sourceIds && _previewChannel.value?.id == expired.second.id) {
            goLiveFromLocalCopy(expired.second)
        }
        val resume = backgroundMpvTune ?: return false
        if (suppressResume || !ownsBackgroundMpvTune(resume)) {
            backgroundMpvTune = null
            return false
        }
        if (channelRecoveryJob?.isActive != true) resumeMpv(resume)
        return true
    }

    private fun ownsBackgroundMpvTune(resume: BackgroundMpvTune): Boolean =
        backgroundMpvTune === resume && fullscreenTuneRequested && acceptsCatchup(resume.owner) &&
            _playingChannel.value?.let { it.id == resume.owner.channelId && it.sourceId == resume.owner.sourceId } == true

    private fun resumeMpv(resume: BackgroundMpvTune) {
        val owner = resume.owner
        val foregroundRevision = player.playbackRequestRevision.value
        channelRecoveryJob = liveTuner.launch {
            suspend fun stillSelected(): Boolean =
                currentProfileId() == owner.profileId && appForeground && ownsBackgroundMpvTune(resume)

            try {
                if (!stillSelected()) return@launch
                val requestBeforeRelease = if (player.playbackRequestRevision.value == foregroundRevision) {
                    resume.requested
                } else {
                    player.playbackRequested.value
                }
                val shouldPlay = coroutineScope {
                    val retirement = async(start = CoroutineStart.UNDISPATCHED) { player.stopAndAwaitRelease() }
                    val retirementRevision = player.playbackRequestRevision.value
                    if (!retirement.await()) null
                    else if (player.playbackRequestRevision.value == retirementRevision) requestBeforeRelease
                    else player.playbackRequested.value
                }
                if (!stillSelected()) return@launch
                if (shouldPlay == null) {
                    _failedLiveTuneId.value = owner.generation
                    return@launch
                }
                // Keep a deliberate Pause on screen without opening a new provider stream.
                if (!shouldPlay) player.playbackRequested.first { it }
                if (!stillSelected()) return@launch
                val channel = channelDao.getById(owner.channelId)?.takeIf { it.sourceId == owner.sourceId }
                val source = sourceDao.getById(owner.sourceId)
                if (channel == null || source == null || !isVisibleToActiveProfile(channel) ||
                    (settings.externalPlayerLive.first() && channel.drmConfig == null)) {
                    if (stillSelected()) _failedLiveTuneId.value = owner.generation
                    return@launch
                }
                if (!stillSelected()) return@launch
                _playingChannel.value = channel
                _previewChannel.value = channel
                start(channel, source, choiceId = owner.generation, resumeOnMpv = true)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (appForeground && ownsBackgroundMpvTune(resume)) _failedLiveTuneId.value = owner.generation
            } finally {
                if (appForeground && backgroundMpvTune === resume) backgroundMpvTune = null
            }
        }
    }

    private suspend fun offerLocalCopy(channel: ChannelEntity): Boolean {
        expiredLocalPrompt = null
        expireLocalCopy()
        if (skipLocalResumeId == channel.id) { skipLocalResumeId = null; return false }
        localCleanup?.join()
        val copy = retainedLocalCopy ?: return false
        val mode = settings.localTimeshiftResumeMode.first()
        if (mode == tv.own.owntv.core.settings.SettingsRepository.ResumeMode.NEVER || externalPlayerOn.value) return false
        if (copy.bookmark.positionInCopy(ctx.value.profileId, channel.sourceId, channel.id,
                copy.session.startOffsetMs(), copy.session.retainedDurationMs(), android.os.SystemClock.elapsedRealtime()) == null) return false
        liveTuner.releaseForArchive()
        player.stop()
        if (mode == tv.own.owntv.core.settings.SettingsRepository.ResumeMode.ASK) _localResumeChannel.value = channel
        else resumeLocalCopy(channel)
        return true
    }

    fun resumeLocalCopy(channel: ChannelEntity? = _localResumeChannel.value) {
        channel ?: return
        _localResumeChannel.value = null
        cancelChannelRecovery()
        val owner = catchupOwner(channel)
        liveTuner.releaseForArchive()
        viewModelScope.launch {
            try {
                localCleanup?.join()
                checkCatchup(owner)
                if (!isVisibleToActiveProfile(channel)) return@launch
                val copy = retainedLocalCopy
                if (copy == null) { goLiveFromLocalCopy(channel); return@launch }
                check(player.stopAndAwaitRelease())
                player.awaitPlaybackSettings()
                checkCatchup(owner)
                val position = copy.bookmark.positionInCopy(owner.profileId, channel.sourceId, channel.id,
                    copy.session.startOffsetMs(), copy.session.retainedDurationMs(), android.os.SystemClock.elapsedRealtime())
                if (retainedLocalCopy !== copy || position == null) {
                    expireLocalCopy()
                    goLiveFromLocalCopy(channel)
                    return@launch
                }
                localSession = copy.session; localOwner = owner
                localAbsolutePositionMs = copy.session.startOffsetMs() + position
                localCopyExpiry?.cancel()
                _playingChannel.value = channel; _previewChannel.value = channel
                fullscreenTuneRequested = true
                clearTimeshift()
                playingCatchupProgramme = null
                _localTimeshift.value = true; _localCopyPlayback.value = true; _catchupActive.value = true
                player.play(copy.session.url, title = channel.name, logoUrl = channel.displayLogoUrl,
                    isLive = false, startPositionMs = position, manifestType = "HLS",
                    enginePreferenceOverride = tv.own.owntv.core.player.EnginePreference.EXO_ONLY)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                disposeLocalTimeshift(owner, retain = false)
                if (acceptsCatchup(owner)) goLiveFromLocalCopy(channel)
            }
        }
    }

    fun goLiveFromLocalCopy(channel: ChannelEntity? = _localResumeChannel.value ?: _playingChannel.value) {
        channel ?: return
        _localResumeChannel.value = null
        skipLocalResumeId = channel.id
        ensurePlaying(channel, explicitVersion = true)
    }

    /** Explicit session-only opt-in; normal channel selection returns to ordinary playback. */
    fun watchWithLocalTimeshift(channel: ChannelEntity) {
        if (channel.drmConfig != null) {
            android.widget.Toast.makeText(appContext, CoreR.string.local_timeshift_failed, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        cancelChannelRecovery()
        liveTuner.releaseForArchive()
        fullscreenTuneRequested = true
        _playingChannel.value = channel
        _previewChannel.value = channel
        zapList.armFor(channel)
        val owner = catchupOwner(channel)
        liveTuner.launch {
            try {
                checkCatchup(owner)
                closeLocalTimeshift()
                retainedLocalCopy?.session?.close()
                retainedLocalCopy = null
                localCopyExpiry?.cancel()
                if (channel.drmConfig != null ||
                    !tv.own.owntv.core.content.AdultCategoryClassifier.allows(owner.profileId, channel.categoryId, profileDao, categoryDao)) return@launch
                val source = getSource(channel.sourceId) ?: return@launch
                checkCatchup(owner)
                check(liveTuner.releaseAndAwaitForArchive())
                checkCatchup(owner)
                val grant = tv.own.owntv.core.live.connectionBudget(source, streams.openOn(source.id), tv.own.owntv.core.live.StreamPurpose.WATCHING)
                check(grant is StreamGrant.Allowed)
                val raw = if (streamUrlResolver.needsResolve(source)) streamUrlResolver.resolve(source, channel.streamUrl)
                    else channel.playStreamUrl(source)
                checkCatchup(owner)
                check(!raw.isNullOrBlank())
                val directory = withContext(Dispatchers.IO) {
                    val root = java.io.File(appContext.cacheDir, "local-timeshift")
                    root.mkdirs()
                    root.listFiles()?.filter { it.isFile }?.forEach { check(it.delete()) }
                    root
                }
                checkCatchup(owner)
                val headers = StreamHeaders.decode(StreamHeaders.forSource(source, channel.httpHeaders)).toMutableMap()
                if (headers.keys.none { it.equals("User-Agent", true) }) source.userAgent?.let { headers["User-Agent"] = it }
                localOwner = owner
                localClaim = requireNotNull(streams.tryClaim(source, tv.own.owntv.core.live.StreamPurpose.WATCHING))
                val session = tv.own.owntv.core.timeshift.LocalTimeshiftSession(directory, httpClient, raw, headers,
                    networkAvailable = { connectivity.isOnlineNow() },
                    awaitNetwork = { connectivity.isOnline.first { it } })
                localSession = session
                checkCatchup(owner)
                session.awaitReady()
                checkCatchup(owner)
                _localTimeshift.value = true
                clearTimeshift()
                liveTuner.startLocalHls(channel, session.url, owner.generation)
                checkCatchup(owner)
                viewModelScope.launch {
                    session.status.first { it == tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.FAILED ||
                        it == tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.ENDED ||
                        it == tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.CLOSED }
                    if (session.status.value == tv.own.owntv.core.timeshift.LocalTimeshiftSession.Status.FAILED) {
                        finishLocalTimeshiftFailure(
                            isCurrent = { localSession === session && localOwner == owner && acceptsCatchup(owner) },
                            // Keep complete local segments available to the current reader, without an upstream claim.
                            stopCapture = { session.retainCopy() },
                            releaseClaim = {
                                val claim = localClaim
                                localClaim = null
                                claim?.let(streams::release)
                            },
                            notifyFailure = {
                                android.widget.Toast.makeText(appContext, CoreR.string.local_timeshift_failed, android.widget.Toast.LENGTH_LONG).show()
                            },
                        )
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                disposeLocalTimeshift(owner)
                throw cancelled
            } catch (_: Exception) {
                disposeLocalTimeshift(owner)
                localCleanup?.join()
                if (acceptsCatchup(owner)) android.widget.Toast.makeText(appContext, CoreR.string.local_timeshift_failed, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun onBackground() {
        appForeground = false
        val channel = _playingChannel.value
        val saved = when {
            channel != null && fullscreenTuneRequested && !_catchupActive.value &&
                localSession == null && player.isLiveContent && liveTuner.ownsMpvPlayback(channel) ->
                BackgroundMpvTune(catchupOwner(channel), player.foregroundRestorePlaybackRequested)
            else -> backgroundMpvTune?.takeIf(::ownsBackgroundMpvTune)
        }
        clearPlaybackOnExit()
        backgroundMpvTune = saved?.let { it.copy(owner = it.owner.copy(generation = tuneSelection.current)) }
    }

    fun onProfilePickerOpened() {
        expiredLocalPrompt = null
        liveTuner.clearFormatSelection()
        clearPlaybackOnExit()
    }

    private fun clearPlaybackOnExit() {
        epgEdits.invalidate()
        if (!externalHandedOff) cancelExternalLaunch()
        // Search filters belong to this foreground session, not the next app opening.
        _search.value = ""
        _categoryQuery.value = ""
        lastZapPressMs = null
        tv.own.owntv.player.ZapTiming.shared.clear()
        rememberLocalPosition()
        cancelChannelRecovery()
        if (localSession != null) { disposeLocalTimeshift(); liveTuner.stopExo(); player.stop() }
    }

    override fun onCleared() {
        disposeLocalTimeshift(retain = false)
        player.onArchiveStopped = null
        player.onArchiveSeek = null
        liveTuner.stop()
        super.onCleared()
    }

    // --- Recording controls -----------------------------------------

    private val recordingActionMutex = kotlinx.coroutines.sync.Mutex()
    /** Observe the actual job for this profile/channel, including recordings started in the guide. */
    val playerRecording by lazy { combine(recordings.observeRunning(), settings.activeProfileId, _playingChannel) { rows, pid, ch ->
        rows.firstOrNull { ch != null && it.profileId == pid && it.channelId == ch.id && it.sourceId == ch.sourceId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null) }

    /**
     * Start or stop recording the channel on screen, from its start time of *now*.
     *
     * **This fetches the channel itself rather than copying the open stream, and that is deliberate.**
     * The original design tapped mpv's `stream-record`, which costs no second connection — but that
     * copies bytes as they pass through mpv's stream layer, and an HLS channel never puts them there:
     * FFmpeg's `hls` demuxer opens each segment on its own. mpv accepted the instruction
     * (`Set property: stream-record="…" -> 1`) and wrote nothing, every time, on every HLS channel —
     * which on a normal IPTV playlist is all of them. Proven on the television's own mpv log.
     *
     * So it goes through the same engine as a scheduled recording, and inherits its behaviour: it
     * costs one of the playlist's connections, it **keeps running** when the channel is changed or the
     * player is left, and the Recordings screen can stop it. The connection is why
     * [RecordingManager.canRecordOn] is asked first — a refusal is a sentence, not a failed recording.
     */
    fun togglePlayerRecording(channel: ChannelEntity) {
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            recordingActionMutex.lock()
            try {
                runOwnedRecordingAction(pid, channel.sourceId) {
                    val open = recordings.observeRunning().first().firstOrNull {
                        it.profileId == pid && it.channelId == channel.id && it.sourceId == channel.sourceId
                    }
                    if (currentProfileId() != pid) return@runOwnedRecordingAction tv.own.owntv.core.model.RecordingFailure.NONE
                    if (open != null) { recordings.stopAndAwait(open); tv.own.owntv.core.model.RecordingFailure.NONE }
                    else startRecordingNow(channel, pid, epgReader.nowNext(channel, custom.value, epgOffset.value)?.now)

                }
            } finally { recordingActionMutex.unlock() }
        }
    }

    /**
     * Record this channel from now, whether or not it is the one on screen.
     *
     * The guide's Record needs a programme to record, so a channel the provider publishes no guide
     * for cannot be recorded from there at all — and those are exactly the channels a user is most
     * likely to want kept. This is the same recording by another door: long-press the channel in the
     * list. With a programme on screen it ends when that programme does; with none it runs for
     * [RecordingSchedule.NO_GUIDE_RUNTIME_MINUTES] and is stopped from Downloads → Live TV.
     */
    suspend fun scheduleManualRecording(channel: ChannelEntity, startMs: Long, stopMs: Long): Boolean {
        val profileId = currentProfileId() ?: return false
        recordingActionMutex.lock()
        return try {
            val result = tv.own.owntv.core.recording.runRecordingAction(
                isCurrent = { ctx.value.profileId == profileId && channel.sourceId in ctx.value.sourceIds }) {
                val row = recordings.scheduleManual(profileId, channel, startMs, stopMs)
                row?.failure ?: tv.own.owntv.core.model.RecordingFailure.UNKNOWN
            }
            if (result == tv.own.owntv.core.recording.RecordingActionResult.Superseded)
                throw kotlinx.coroutines.CancellationException()
            result == tv.own.owntv.core.recording.RecordingActionResult.Done
        } finally { recordingActionMutex.unlock() }
    }

    fun recordNow(channel: ChannelEntity) {
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            recordingActionMutex.lock()
            try {
                runOwnedRecordingAction(pid, channel.sourceId) {
                    startRecordingNow(channel, pid, epgReader.nowNext(channel, custom.value, epgOffset.value)?.now)

                }
            } finally { recordingActionMutex.unlock() }
        }
    }

    private suspend fun runOwnedRecordingAction(profileId: Long, sourceId: Long,
        operation: suspend () -> tv.own.owntv.core.model.RecordingFailure) {
        val result = tv.own.owntv.core.recording.runRecordingAction(
            isCurrent = { ctx.value.profileId == profileId && sourceId in ctx.value.sourceIds }, operation = operation)
        if (result is tv.own.owntv.core.recording.RecordingActionResult.Failed) {
            val text = tv.own.owntv.core.recording.RecordingRules.displayTextOf(result.reason, appContext.resources)
            if (text != null) android.widget.Toast.makeText(appContext, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private suspend fun startRecordingNow(
        channel: ChannelEntity,
        profileId: Long,
        programme: tv.own.owntv.core.parser.XtEpgEntry?,
    ): tv.own.owntv.core.model.RecordingFailure {
        if (currentProfileId() != profileId) return tv.own.owntv.core.model.RecordingFailure.NONE
        val now = System.currentTimeMillis()
        recordings.observe(profileId).first().firstOrNull {
            it.channelId == channel.id && it.sourceId == channel.sourceId &&
                it.status in setOf(tv.own.owntv.core.model.RecordingStatus.SCHEDULED, tv.own.owntv.core.model.RecordingStatus.RECORDING) &&
                it.startMs <= now && it.stopMs > now
        }?.let { return tv.own.owntv.core.model.RecordingFailure.NONE }
        if (recordings.canRecordOn(channel.sourceId) !is StreamGrant.Allowed)
            return tv.own.owntv.core.model.RecordingFailure.NO_CONNECTION
        val startMs = System.currentTimeMillis()
        // Start now: the programme is already under way and a live edge cannot be rewound, so the
        // pre-roll has nothing to reach back to. The end is the programme's own, padding included.
        val stopMs = programme
            ?.let { recordings.windowFor(it.startMs, it.stopMs).last }
            ?.takeIf { it > startMs }
            ?: (startMs + RecordingSchedule.NO_GUIDE_RUNTIME_MINUTES * 60_000L)
        if (currentProfileId() != profileId) return tv.own.owntv.core.model.RecordingFailure.NONE
        return recordings.schedule(
            tv.own.owntv.core.database.entity.RecordingEntity(
                profileId = profileId,
                sourceId = channel.sourceId,
                channelId = channel.id,
                channelName = channel.name,
                channelIconUrl = channel.logoUrl,
                epgChannelId = channel.epgChannelId,
                streamUrl = channel.streamUrl,
                httpHeaders = channel.httpHeaders,
                title = programme?.title ?: channel.name,
                description = programme?.description,
                programmeStartMs = programme?.startMs ?: startMs,
                programmeStopMs = programme?.stopMs ?: stopMs,
                startMs = startMs,
                stopMs = stopMs,
            ),
        ).failure
    }


    data class ChannelMoveState(val items: List<ChannelEntity>, val activeIndex: Int, val contextKey: String, val profileId: Long, val saving: Boolean = false, val saveFailed: Boolean = false)
    private val _moveState = MutableStateFlow<ChannelMoveState?>(null)
    val moveState: StateFlow<ChannelMoveState?> = _moveState.asStateFlow()
    private val moveCommitter = OrderDraftCommitter(_moveState, { it.saving }) { draft, saving, failed ->
        draft.copy(saving = saving, saveFailed = failed)
    }

    /** Hide and reorder a category from the rail — the same editor Settings → Customize writes through. */
    private val categoryEditor = CategoryRailEditor(customize, categoryDao, profileDao)

    private val _categoryMoveState = MutableStateFlow<CategoryMove?>(null)
    val categoryMoveState: StateFlow<CategoryMove?> = _categoryMoveState.asStateFlow()

    val livePreviewEnabled: StateFlow<Boolean> = settings.livePreviewEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Channels pinned to mpv ("compatibility mode") — opened straight on mpv, bypassing ExoPlayer. Eagerly
     *  collected so the routing decision in [ensurePlaying] always sees the current set. Keyed by
     *  [enginePinKey], with legacy stream-URL entries still honoured (P6). */
    val forceMpvUrls: StateFlow<Set<String>> = forceMpvStore.urls
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** UI-facing engine preference; the controller awaits persisted settings before tuning. */
    val liveEnginePreference: StateFlow<tv.own.owntv.core.player.EnginePreference> = settings.liveEnginePreference
        .stateIn(viewModelScope, SharingStarted.Eagerly, tv.own.owntv.core.player.EnginePreference.EXO_FIRST)

    /** List ordering for this section (Playlist order vs A–Z), persisted in DataStore. */
    val sortMode: StateFlow<SettingsRepository.SortMode> = settings.sortLive
        .stateIn(viewModelScope, SharingStarted.Eagerly, SettingsRepository.SortMode.PLAYLIST)

    fun toggleSort() {
        viewModelScope.launch {
            settings.setSortLive(
                when (sortMode.value) {
                    SettingsRepository.SortMode.PLAYLIST -> SettingsRepository.SortMode.ALPHA
                    SettingsRepository.SortMode.ALPHA -> SettingsRepository.SortMode.CUSTOM
                    else -> SettingsRepository.SortMode.PLAYLIST
                },
            )
        }
    }

    private val livePreviewAudio: StateFlow<Boolean> = settings.livePreviewAudio
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Settings → "Channel numbers": shows the provider number in the lists and the player, and enables
     *  typing one to tune. Off hides every number without touching the stored data. Eager so a playback
     *  path can read [StateFlow.value] synchronously when building its [tv.own.owntv.player.MediaMeta]. */
    val showChannelNumbers: StateFlow<Boolean> = settings.directTune
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** The "#123" the player shows under the channel name, in the top bar and on the channel card.
     *  Gating it here rather than at each call site means every playback path — Exo, mpv, Stalker —
     *  is covered by the one check, and a null simply omits the line as it did before numbers existed. */
    private fun channelNumberLabel(channel: ChannelEntity): String? =
        channel.number?.takeIf { showChannelNumbers.value }?.let { "#$it" }

    private data class Ctx(
        val profileId: Long,
        val sourceIds: List<Long>,
        val sourceNames: Map<Long, String>,
    )

    // Observe the active profile's sources REACTIVELY so adding/removing a playlist refreshes Live TV
    // immediately (it used to be read once at startup, so a new playlist showed nothing until restart).
    // Full sources by id — lets the synchronous play() paths tell a Stalker source (needs play-time
    // create_link resolution) from M3U/Xtream (final URL already stored) without a DB round-trip.
    private var sourceById: Map<Long, tv.own.owntv.core.database.entity.SourceEntity> = emptyMap()

    private val ctx: StateFlow<Ctx> = activeProfileSources(settings, sourceDao)
        .map { aps ->
            sourceById = aps.sources.associateBy { it.id }
            val liveIds = aps.liveSourceIds
            Ctx(
                aps.profileId,
                liveIds,
                aps.sources.filter { it.id in liveIds }.associate { it.id to it.name },
            )
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, Ctx(-1L, emptyList(), emptyMap()))

    private val epgEdits = EpgEditSession()
    init {
        viewModelScope.launch {
            combine(ctx, settings.restoreInProgress) { c, restoring ->
                epgEdits.update(c.profileId, c.sourceIds, restoring)
            }.collect { }
        }
    }

    internal fun captureEpgEdit(channel: ChannelEntity): EpgEditSession.Owner =
        epgEdits.capture(ctx.value.profileId, channel.sourceId)

    private suspend fun acceptsEpgEdit(owner: EpgEditSession.Owner): Boolean {
        val pid = settings.activeProfileId.first()
        val sources = activeSourceIds(settings, sourceDao, pid, MediaType.LIVE)
        if (pid != settings.activeProfileId.first()) return false
        epgEdits.update(pid, sources, settings.restoreInProgress.first())
        return epgEdits.accepts(owner)
    }

    /** Empty for zero/one active Live source so single-playlist layouts stay unchanged. */
    val providerNames: StateFlow<Map<Long, String>> = ctx
        .map { c -> c.sourceNames.takeIf { it.size > 1 } ?: emptyMap() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val folderContextKeys: StateFlow<Map<Long, String>> = ctx
        .flatMapLatest { c ->
            if (c.profileId < 0) flowOf(emptyMap())
            else categoryDao.observe(c.sourceIds, MediaType.LIVE).map { cats ->
                cats.associateBy({ it.id }, { CustomizeKeys.category(it) })
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Contexts that actually have manual-order rows (C3): only those folders pay the
     *  unindexable content_order join-sort; everything else stays on the plain indexed query. */
    private val orderedContexts: StateFlow<Set<String>> = ctx
        .flatMapLatest { c ->
            if (c.profileId < 0) flowOf(emptySet())
            else contentOrderDao.observeContextKeys(c.profileId, MediaType.LIVE).map { it.toSet() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val _selected = MutableStateFlow<LiveKey>(LiveKey.All)
    val selectedKey: StateFlow<LiveKey> = _selected.asStateFlow()

    private val _search = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _search.asStateFlow()
    private val _categoryQuery = MutableStateFlow("")
    val categoryQuery: StateFlow<String> = _categoryQuery.asStateFlow()
    fun setCategoryQuery(query: String) { _categoryQuery.value = query }

    init {
        ctx.map { it.profileId to it.sourceIds }.distinctUntilChanged().onEach {
            _categoryQuery.value = ""
            cancelExternalLaunch()
            tv.own.owntv.player.FailedChannelAttempts.clear()
        }.launchIn(viewModelScope)
    }

    private val _previewChannel = MutableStateFlow<ChannelEntity?>(null)
    val previewChannel: StateFlow<ChannelEntity?> = _previewChannel.asStateFlow()

    private val _playingChannel = MutableStateFlow<ChannelEntity?>(null)
    val playingChannel: StateFlow<ChannelEntity?> = _playingChannel.asStateFlow()

    /** Every guide read this screen makes, and the now/next cache that used to live here — see
     *  [LiveEpgReader]. The shift it applies is passed in at each call, so this view model stays the
     *  single place that knows a customization changed. */

    /** Metadata only: browsing never touches the tuning controller or playback engine. */
    suspend fun miniGuideProgrammes(channel: ChannelEntity, from: Long, to: Long): List<tv.own.owntv.core.database.entity.EpgProgrammeEntity> {
        val owner = catchupOwner(channel)
        val rows = tv.own.owntv.core.live.GuideReader(epgDao, epgSourceStore, sourceDao, epgReader)
            .row(channel, custom.value, epgOffset.value, from, to)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!acceptsCatchup(owner)) throw kotlinx.coroutines.CancellationException()
        return rows
    }

    /** The same candidate set the Guide's picker uses — filtered by no source. */
    private val guideCandidates = tv.own.owntv.core.epg.GuideCandidates(epgDao)

    /** Catch-up and live-rewind archive URL construction — see [LiveArchiveUrls]. */
    private val archiveUrls = LiveArchiveUrls(sourceDao, xtreamClient, streamUrlResolver, settings)

    /** Bumped when a channel's EPG mapping changes so [nowNext] reloads for the same focused channel. */
    private val epgRefresh = MutableStateFlow(0)


    // ---- Live rewind / timeshift -------------------------------------------------------------------
    // Watch a catch-up-capable live channel a few minutes behind the live edge (a missed goal, etc.) using
    // the provider's rolling archive (Xtream timeshift / M3U catchup), then jump back to live. The archive
    // is a VOD-style stream on mpv (isArchive, mid-GOP tolerant); "Go to live" returns to ExoPlayer.
    //
    // How far back the user is, when to reload and the counters that run while an archive plays all live
    // in [LiveTimeshift]. This view model keeps only what opening a stream needs.
    private val timeshift = LiveTimeshift(
        scope = viewModelScope,
        playback = object : LiveTimeshift.Playback {
            override val positionMs: Long get() = player.position.value
            override val hasError: Boolean get() = player.error.value != null
            override val hasActiveStream: Boolean get() = player.hasActiveStream
        },
        loadArchive = ::loadArchiveStream,
        onLiveEdge = { goToLive() },
        onUnavailable = { reportCatchupFailure() },
    )

    /** "Watching" clock: the wall-clock instant actually on screen. During archive playback the HUD
     *  clock alone is misleading — it reads 10:00 while the picture is yesterday at 13:00. Null
     *  whenever the picture IS the present (live edge, or a movie/episode). */
    val watchingWallMs: StateFlow<Long?> = timeshift.watchingWallMs


    private data class GuideRead(val channel: ChannelEntity?, val offset: Int, val minute: Long, val revision: Int)
    // Cold clock: it runs only while one of these UI flows has a subscriber.
    private val guideMinute = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now / 60_000L)
            delay(60_000L - now % 60_000L)
        }
    }
    private val guideRead = combine(_previewChannel, settings.epgOffsetMinutes, guideMinute, epgRefresh) { ch, offset, minute, revision ->
        GuideRead(ch, offset, minute, revision)
    }.distinctUntilChanged()

    /** Delay detailed guide requests while the remote is moving; use the persisted offset immediately. */
    val browseNowNext: StateFlow<Pair<Long?, EpgNowNext?>> =
        combine(guideRead, settings.liveGuideDelayMs) { read, delayMs -> read to delayMs }
            .mapLatest { (read, delayMs) ->
                if (read.channel != null && delayMs > 0) delay(delayMs.toLong())
                read.channel?.id to read.channel?.let { epgReader.nowNext(it, custom.value, read.offset) }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null to null)

    /** Keep the owner with the result so an opening channel cannot show the previous channel's guide.
     * Refresh at minute boundaries while visible; both presentations share the same reader work. */
    val channelNowNext: StateFlow<Pair<Long?, EpgNowNext?>> = guideRead
        .debounce(350)
        .mapLatest { read -> read.channel?.id to read.channel?.let { epgReader.nowNext(it, custom.value, read.offset) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null to null)

    val nowNext: StateFlow<EpgNowNext?> = channelNowNext.map { it.second }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    /**
     * "PLAYING / THEN" — what was on air at the moment being replayed. Null unless an archive is on
     * screen, so the HUD simply omits the card the rest of the time.
     *
     * Keyed on the watched instant rounded to the minute, not the raw value: [watchingWallMs] ticks
     * every second, and the answer can only change when a programme boundary is crossed. Without that
     * rounding this would hit the guide database once a second for the whole of a replay.
     */
    val channelArchiveNowNext: StateFlow<Pair<Long?, EpgNowNext?>> = combine(
        _previewChannel,
        // The minutes before the programme belong to its margin, not to a choice of the one before it.
        watchingWallMs.map { ms -> ms?.let { maxOf(it, playingCatchupProgramme?.startMs ?: it) / 60_000L } }.distinctUntilChanged(),
        epgRefresh,
        settings.epgOffsetMinutes,
    ) { ch, minute, _, offset -> (ch to minute) to offset }
        .mapLatest { (target, offset) ->
            val (ch, minute) = target
            ch?.id to if (ch == null || minute == null) null
                else epgReader.nowNextAt(ch, minute * 60_000L, custom.value, offset)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null to null)

    val archiveNowNext: StateFlow<EpgNowNext?> = channelArchiveNowNext.map { it.second }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    /**
     * The playing channel's guide entries, for the player's live timeline: they become the programme
     * boundary ticks drawn on the bar and the name the scrub bubble reads out. Active only while the
     * player consumes them; a compact window refreshes every five minutes, independently of row focus.
     * The archive picker retains its separate full-history query.
     */
    val timelineProgrammes: StateFlow<List<LiveProgramme>> =
        combine(combine(_playingChannel, epgRefresh, kotlinx.coroutines.flow.flow {
            while (true) {
                val now = System.currentTimeMillis()
                emit(now / 300_000L)
                kotlinx.coroutines.delay(300_000L - now % 300_000L)
            }
        }) { ch, tick, block -> Triple(ch, tick, block) }, settings.epgOffsetMinutes) { read, offset -> read to offset }
            .debounce(200)
            .distinctUntilChanged()
            .mapLatest { (read, offset) ->
                val ch = read.first
                ch?.let {
                    val now = System.currentTimeMillis()
                    epgReader.timelineProgrammes(it, custom.value, offset,
                        now - 2 * 3_600_000L, now + 3_600_000L)
                        .map { p -> LiveProgramme(p.startMs, p.stopMs, p.title) }
                }.orEmpty()
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyList())

    /**
     * The focused channel's REAL category name — resolved from its `categoryId`, NOT from whatever rail
     * item the user is currently browsing (Favorites / History / All are browse contexts, not the
     * channel's actual category). Null when the channel has no category or it can't be resolved.
     * Drives the category chip + genre-dot in the preview pane's metadata row.
     */
    val previewCategoryName: StateFlow<String?> = _previewChannel
        .map { it?.categoryId }
        .distinctUntilChanged()
        .debounce(150)
        .mapLatest { id -> id?.let { categoryDao.getById(it)?.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** This profile's hide/rename/reorder customizations for Live TV. */
    private val custom: StateFlow<SectionCustomizations> = ctx
        .flatMapLatest { c ->
            if (c.profileId < 0) flowOf(SectionCustomizations())
            else customize.observe(c.profileId, MediaType.LIVE)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SectionCustomizations())

    // Initialized before the guide-offset observer, which can invalidate during construction.
    private val _nowPlaying = MutableStateFlow<Map<Long, String>>(emptyMap())
    private val nowPlayingTitles = NowPlayingTitleLoader(
        scope = viewModelScope,
        maximumSize = MAX_NOW_PLAYING,
        load = ::nowPlayingFor,
        publish = { _nowPlaying.value = it },
    )

    /** Global guide shift (minutes); a per-channel override in [custom] wins over it. Changing it
     *  drops the now/next cache so the details pane reflects the new offset straight away. */
    init {
        custom.map { Triple(it.epgMatches, it.epgFallbacks, it.epgShifts) }
            .distinctUntilChanged().drop(1).onEach {
                _previewChannel.value?.let { channel -> epgReader.invalidate(channel.id); nowPlayingTitles.invalidate(channel) }
                epgRefresh.value++
            }.launchIn(viewModelScope)
    }

    init {
        epgRepository.observeGuideChanges().debounce(750).onEach {
            epgReader.clearCache()
            epgRefresh.value++
            clearNowPlaying()
        }.launchIn(viewModelScope)
    }

    // The first value is the stored one, not a change; subsequent values invalidate old reads.
    private val epgOffset: StateFlow<Int> = settings.epgOffsetMinutes
        .withIndex()
        .onEach { if (it.index > 0) { epgReader.clearCache(); epgRefresh.value++; clearNowPlaying() } }
        .map { it.value }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** The user's custom combined categories with live member counts — the "Move to…" dialog's list. */
    val moveTargets: StateFlow<List<MoveTarget>> = combine(ctx, custom) { c, cust -> c to cust }
        .flatMapLatest { (c, cust) ->
            if (c.profileId < 0 || cust.customCategories.isEmpty()) flowOf(emptyList())
            else customCategoryDao.observeCountsByContexts(
                c.profileId,
                MediaType.LIVE,
                cust.customCategories.map { it.id },
                c.sourceIds.ifEmpty { listOf(-1L) },
            ).map { counts ->
                cust.customCategories.map { cc ->
                    MoveTarget(
                        id = cc.id,
                        displayName = cust.categoryNames[cc.id] ?: cc.name,
                        count = counts.firstOrNull { it.contextKey == cc.id }?.count ?: 0,
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The stable key of a provider folder ([null] when the folder vanished) — the Move dialog's origin. */
    fun folderKey(id: Long): String? = folderContextKeys.value[id]

    /** Creates a custom category (issue #87) — the Move dialog's "＋ New category…" flow. */
    fun createCustomCategory(name: String) {
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            customize.createCustomCategory(pid, MediaType.LIVE, name)
        }
    }

    /**
     * Moves (or copies, [keepInOrigin]) one channel into a custom category (issue #87). The item is
     * appended at the category's tail (maxPosition + 1). Without [keepInOrigin] the item leaves its
     * origin: a favorite row is deleted, a custom-category membership row is deleted, and a provider
     * folder is marked in movedFromOrigin — the pager chain then drops it from that folder while
     * keeping it in All / search / recent.
     */
    fun moveToCategory(itemKey: String, itemId: Long, originKey: String, targetId: String, keepInOrigin: Boolean) {
        if (targetId == originKey) return
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            customCategoryDao.appendItem(pid, MediaType.LIVE, targetId, itemId)
            if (!keepInOrigin) {
                when {
                    originKey == ContentOrderEntity.FAV_CONTEXT -> userDataWriter.removeFavorite(pid, MediaType.LIVE, itemId)
                    CustomizeKeys.isCustom(originKey) -> userDataWriter.removeCustomCategoryMember(pid, MediaType.LIVE, originKey, itemId)
                    else -> customize.setItemMovedFromOrigin(pid, MediaType.LIVE, itemKey, originKey, moved = true)
                }
            }
        }
    }

    /**
     * Category DB ids of the profile's hidden categories. Hiding a category used to only drop its rail
     * folder — its channels still showed in "All Channels", search and recently-watched (so hiding the
     * adult groups left them all visible under ALL). Resolving the hidden category keys to ids here lets
     * those lists filter the channels out, so ordinary provider lists honor category hides. Custom membership remains explicit.
     */
    private data class CategoryVisibility(val hidden: Set<Long> = emptySet(), val restricted: Set<Long> = emptySet())
    private val categoryVisibility: StateFlow<CategoryVisibility> = ctx
        .flatMapLatest { c ->
            if (c.profileId < 0) {
                flowOf(CategoryVisibility())
            } else {
                combine(categoryDao.observe(c.sourceIds, MediaType.LIVE), custom, profileDao.observeById(c.profileId)) { cats, cust, profile ->
                    CategoryVisibility(
                        hidden = tv.own.owntv.core.content.AdultCategoryClassifier.hiddenCategoryIds(cats, cust.hiddenCategories, profile?.isKids == true),
                        restricted = tv.own.owntv.core.content.AdultCategoryClassifier.hiddenCategoryIds(cats, emptySet(), profile?.isKids == true),
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CategoryVisibility())
    private val hiddenCategoryIds = categoryVisibility.map { it.hidden }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Customizations + resolved hidden-category ids, bundled so the list pipeline takes one flow. */
    private data class CustState(val cust: SectionCustomizations, val hiddenCats: Set<Long>, val restrictedCats: Set<Long> = emptySet())
    private val custResolved: StateFlow<CustState> = combine(custom, categoryVisibility) { c, h -> CustState(c, h.hidden, h.restricted) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CustState(SectionCustomizations(), emptySet()))

    val railItems: StateFlow<List<LiveRailItem>> = ctx
        .flatMapLatest { c ->
            if (c.profileId < 0) flowOf(defaultRail)
            else combine(
                categoryDao.observe(c.sourceIds, MediaType.LIVE),
                custom,
                sortMode,
                // Catch-up sits between History and All, but ONLY when the provider actually advertises
                // an archive — otherwise every user without catch-up gets a folder that can never fill.
                channelDao.observeCatchupCount(c.sourceIds.ifEmpty { listOf(-1L) }).distinctUntilChanged(),
                profileDao.observeById(c.profileId),
            ) { cats, cust, sort, catchupCount, profile ->
                // A–Z also sorts the category folders (custom categories included); manually moved
                // categories stay pinned first. Custom categories ride the SAME customization keys,
                // so renames/hides/reorders apply to them with no extra code (#87).
                val folders = cats.railCategories(
                    cust,
                    kids = profile?.isKids == true,
                    alphaRest = sort == SettingsRepository.SortMode.ALPHA,
                )
                val multiSourceNames = c.sourceNames.takeIf { it.size > 1 }.orEmpty()
                val categoriesById = cats.associateBy { it.id }
                railWithCatchup(catchupCount > 0) + folders.map { e ->
                    LiveRailItem(
                        key = e.categoryId?.let { LiveKey.Folder(it) } ?: LiveKey.Custom(e.customId!!),
                        title = e.displayName,
                        providerName = e.categoryId
                            ?.let(categoriesById::get)
                            ?.sourceId
                            ?.let(multiSourceNames::get),
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), defaultRail)

    private val groupedCount = MutableStateFlow<Int?>(null)
    private val catalogRevision = MutableStateFlow(0L)
    /** The list on screen and the catalogue revision it was opened at. */
    @Volatile private var openChannelList: Pair<Long, PagingSource<Int, ChannelEntity>>? = null
    @Volatile private var activeBrowseArgs: Args? = null
    @Volatile private var groupedBrowseIds: Triple<Args, Long, LongArray>? = null
    val channels: Flow<PagingData<ChannelEntity>> = combine(
        _selected,
        ctx,
        _search.map { it.trim() }.debounce(300).distinctUntilChanged(),
        sortMode,
        custResolved,
    ) { key, c, query, sort, cs -> Args(key, c, query, sort, cs) }
        .mapLatest { args -> args.copy(renamed = renamedMatches(args)) }
        // Rebuild the pager when a folder gains/loses manual order (C3): the fast-path plain
        // PagingSource doesn't observe content_order, so the switch must recreate it.
        .combine(orderedContexts) { args, _ -> args }
        .flatMapLatest { args ->
            val (key, c, query, sort, cs) = args
            activeBrowseArgs = args
            // Customizations are applied to each fresh PagingData inside the pager chain — a PagingData
            // that the UI already collected must never be re-transformed (Paging forbids re-collection,
            // which is why hiding a channel used to crash). A customization change re-creates the pager.
            Pager(
                PagingConfig(
                    pageSize = 80,
                    prefetchDistance = 40,
                    initialLoadSize = 300,
                    maxSize = PagingConfig.MAX_SIZE_UNBOUNDED,
                ),
            ) {
                val pageRevision = catalogRevision.value
                val base = pagingSource(key, c, query, sort, args.renamed)
                groupedCount.value = null
                val opened = if (!cs.cust.groupChannelVersions) base else GroupedChannelPagingSource(
                    delegate = base,
                    include = { ch -> isChannelVisible(ch, cs.cust, cs.hiddenCats, key, cs.restrictedCats) &&
                        (cs.cust.movedFromOrigin[CustomizeKeys.channel(ch)]?.let { origin ->
                            key !is LiveKey.Folder || origin != folderContextKeys.value[key.id]
                        } ?: true) },
                    identity = { ChannelVersionPolicy.groupKey(it, cs.cust) },
                    preferred = { previous, next -> ChannelVersionPolicy.ordered(listOf(previous, next), cs.cust).first() },
                    onReady = { grouped ->
                        if (_selected.value == key && ctx.value == c && custom.value == cs.cust) {
                            groupedCount.value = grouped.size
                            groupedBrowseIds = Triple(args, pageRevision, grouped.map { it.id }.toLongArray())
                        }
                    },
                )
                opened.also { openChannelList = pageRevision to it }
            }.flow.map { paging ->
                val cust = cs.cust
                val hiddenCats = cs.hiddenCats
                val movedFrom = cust.movedFromOrigin
                if (cust.hiddenItems.isEmpty() && cust.itemNames.isEmpty() && hiddenCats.isEmpty() && movedFrom.isEmpty()) paging
                else paging
                    .filter { ch ->
                        isChannelVisible(ch, cust, hiddenCats, key, cs.restrictedCats) &&
                            // Moved-out items leave ONLY their origin folder (they stay in All/search).
                            (movedFrom[CustomizeKeys.channel(ch)]?.let { origin ->
                                key !is LiveKey.Folder || origin != folderContextKeys.value[key.id]
                            } ?: true)
                    }
                    .map { ch -> cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
            }
        }
        .cachedIn(viewModelScope)

    private val categoryScrollPositions = java.util.concurrent.ConcurrentHashMap<LiveKey, Int>()

    fun getSavedScrollIndex(key: LiveKey): Int = categoryScrollPositions[key] ?: 0

    fun saveScrollIndex(key: LiveKey, index: Int) {
        if (index >= 0) categoryScrollPositions[key] = index
    }

    private data class Args(val key: LiveKey, val ctx: Ctx, val query: String, val sort: SettingsRepository.SortMode, val cs: CustState,
        /** Channels the user renamed to something the query matches; the database only has the provider's names. */
        val renamed: List<Long> = emptyList())

    private suspend fun renamedMatches(args: Args): List<Long> =
        if (args.query.isBlank()) emptyList()
        else channelDao.renamedChannels(args.cs.cust.itemNames, args.ctx.sourceIds, MAX_RENAMED_MATCHES) { SearchText.contains(it, args.query) }.map { it.id }

    /** Hide the focused channel from all lists (undo via Settings → Customize → Hidden channels). */
    fun hideChannel(channel: ChannelEntity) {
        if (_previewChannel.value?.id == channel.id) stopPreview()
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            customize.setItemHidden(pid, MediaType.LIVE, CustomizeKeys.channel(channel), channel.name, true)
        }
    }

    /** Rename the channel for this profile (blank restores the provider's name). */
    fun renameChannel(channel: ChannelEntity, newName: String?) {
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            customize.renameItem(pid, MediaType.LIVE, CustomizeKeys.channel(channel), newName)
        }
    }

    /** Manually map a channel to an EPG channel id (null clears the override → auto-match). */
    internal fun setEpgMatch(channel: ChannelEntity, epgChannelId: String?, owner: EpgEditSession.Owner) {
        viewModelScope.launch {
            if (owner.source != channel.sourceId || !acceptsEpgEdit(owner)) return@launch
            val pid = owner.profile
            customize.setEpgMatch(pid, MediaType.LIVE, CustomizeKeys.channel(channel), epgChannelId)
            // The matched id may have no stored programmes yet (bulk sync only keeps ids in use) —
            // top it up from the cached XMLTV, then drop the channel's stale now/next and re-fetch,
            // so the details pane reflects the new match immediately instead of after a restart.
            val id = epgChannelId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (id != null) runCatching { epgRepository.storeProgrammesForIdsFromCache(setOf(id)) }
            if (!acceptsEpgEdit(owner)) return@launch
            epgReader.invalidate(channel.id)
            nowPlayingTitles.invalidate(channel)
            epgRefresh.value++
        }
    }

    /** Hide a category by its rail key (undo via Settings → Customize). */
    fun hideCategory(key: LiveKey) {
        viewModelScope.launch {
            categoryEditor.hide(currentProfileId() ?: return@launch, MediaType.LIVE, key)
        }
    }

    fun enterCategoryMoveMode(key: LiveKey) {
        if (key !is LiveKey.Folder && key !is LiveKey.Custom) return
        viewModelScope.launch {
            val c = ctx.first { it.profileId >= 0 }
            _categoryMoveState.value = categoryEditor.beginMove(
                profileId = c.profileId,
                sourceIds = c.sourceIds,
                type = MediaType.LIVE,
                alphaRest = sortMode.value == SettingsRepository.SortMode.ALPHA,
                key = key,
            )
        }
    }

    fun moveCategoryUp() {
        _categoryMoveState.value = _categoryMoveState.value?.moved(MoveKind.UP) ?: return
    }

    fun moveCategoryDown() {
        _categoryMoveState.value = _categoryMoveState.value?.moved(MoveKind.DOWN) ?: return
    }

    fun commitCategoryMove() {
        val s = _categoryMoveState.value ?: return
        _categoryMoveState.value = null
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            customize.setCategoryOrder(pid, MediaType.LIVE, s.keys)
        }
    }

    fun cancelCategoryMove() {
        _categoryMoveState.value = null
    }

    /** The current manual EPG id for a channel, or null if auto-matched. */
    fun currentEpgMatch(channel: ChannelEntity): String? = custom.value.epgMatchResolver.epgIdFor(channel)

    fun usesSharedGuide(channel: ChannelEntity, programme: tv.own.owntv.core.database.entity.EpgProgrammeEntity): Boolean =
        tv.own.owntv.core.epg.GuideInheritance.fallback(channel, custom.value) == programme.epgChannelId

    /** Shift this channel's guide by [minutes] (null → follow the global EPG offset). */
    internal fun setEpgShift(channel: ChannelEntity, minutes: Int?, owner: EpgEditSession.Owner) {
        viewModelScope.launch {
            if (owner.source != channel.sourceId || !acceptsEpgEdit(owner)) return@launch
            val pid = owner.profile
            val key = CustomizeKeys.channel(channel)
            customize.setEpgShift(pid, MediaType.LIVE, key, minutes)
            // The guide read takes the shift off `custom` — let the DataStore edit reach it before refreshing.
            kotlinx.coroutines.withTimeoutOrNull(1_000) { custom.first { it.epgShifts[key]?.toIntOrNull() == minutes } }
            if (!acceptsEpgEdit(owner)) return@launch
            epgReader.invalidate(channel.id) // the cached now/next was built on the old shift
            nowPlayingTitles.invalidate(channel)
            epgRefresh.value++
        }
    }

    /** The channel's own guide shift in minutes, or null when it follows the global offset. */
    fun currentEpgShift(channel: ChannelEntity): Int? =
        tv.own.owntv.core.epg.EpgShift.overrideFor(custom.value, channel)

    /** The global guide shift, shown as the per-channel dialog's "follow global" default. */
    fun globalEpgShift(): Int = epgOffset.value

    /** Distinct EPG channels for the "Match EPG" picker (across the profile's playlists + EPG feeds),
     *  ranked so guide channels resembling [channelName] come first instead of a plain A-Z list. */
    suspend fun availableEpgChannels(channelName: String, query: String): List<tv.own.owntv.core.epg.GuideCandidate> {
        if (currentProfileId() == null) return emptyList()
        return guideCandidates.forPicker(channelName, query)
    }

    private val rawCount: StateFlow<Int> = combine(_selected, ctx, custResolved) { key, c, cs -> Triple(key, c, cs) }
        .flatMapLatest { (key, c, cs) -> countFlow(key, c, cs).throttleLatest() } // C2: cap live COUNT re-runs during bulk sync
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val count = combine(rawCount, custom, groupedCount) { raw, cust, grouped ->
        if (cust.groupChannelVersions) grouped ?: 0 else raw
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val favoriteIds: StateFlow<Set<Long>> = ctx
        .flatMapLatest { favoriteDao.observeFavoriteIds(it.profileId, MediaType.LIVE) }
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val recentlyWatched: StateFlow<List<ChannelEntity>> = ctx
        .flatMapLatest { channelDao.recentlyWatched(it.profileId, 20) }
        .combine(custResolved) { list, cs ->
            list.filter {
                CustomizeKeys.channel(it) !in cs.cust.hiddenItems &&
                    (it.categoryId == null || it.categoryId !in cs.hiddenCats)
            }
                .map { ch -> cs.cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Set while this view model is serving More -> Favourites or More -> History rather than the
     * browse section. Those screens are one folder each: the selection is theirs to fix, and it must
     * not be persisted as the remembered category.
     */
    private var lockedKey: LiveKey? = null

    /** What the browse section was showing before the pin, so [unlock] can put it back. */
    private var previousKey: LiveKey? = null

    fun lock(key: LiveKey) {
        if (lockedKey == null) previousKey = _selected.value
        lockedKey = key
        _selected.value = key
    }

    /**
     * Release the pin and put the browse section back where it was.
     *
     * **This is not optional bookkeeping.** On the television this view model is a single instance
     * shared between the browse section and the More screens, so a pin that outlived the screen that
     * took it froze the section's category rail — focusable, but every click a no-op. The screen that
     * locks therefore unlocks on dispose.
     */
    fun unlock() {
        val previous = previousKey ?: return
        lockedKey = null
        previousKey = null
        _selected.value = previous
    }

    fun select(key: LiveKey) {
        if (lockedKey != null) return
        _selected.value = key
    }

    private val initialCategoryRestore: Job

    internal suspend fun awaitInitialCategoryRestore() = initialCategoryRestore.join()

    init {
        // Persist the selected category (debounced — the rail fires select() on focus as you scroll).
        viewModelScope.launch {
            _selected.drop(1).debounce(800).distinctUntilChanged().collect {
                if (lockedKey == null) settings.setLastLiveCategory(it.serialize())
            }
        }
        // Restore it once at startup — but only while still on the default (don't yank a user who already
        // navigated). A saved folder is honoured only once it actually exists in this profile's rail.
        // Gated by "Remember last category — Live TV" (Settings → Browsing & lists), on by default.
        initialCategoryRestore = viewModelScope.launch {
            if (!settings.rememberCategoryLive.first()) return@launch
            val saved = parseLiveKey(settings.lastLiveCategory.first()) ?: return@launch
            // A saved Folder/Custom is honoured only while it still exists in this profile's rail —
            // a deleted custom category or a re-synced-away folder must not resurrect on restart.
            if (saved is LiveKey.Folder || saved is LiveKey.Custom) {
                val ok = kotlinx.coroutines.withTimeoutOrNull(5_000) {
                    railItems.first { list -> list.any { it.key == saved } }
                } != null
                if (ok && _selected.value == LiveKey.All) _selected.value = saved
            } else if (_selected.value == LiveKey.All) {
                _selected.value = saved
            }
        }
        // Persist the last focused/interacted channel (debounced), and restore it once at startup so opening
        // Live TV lands focus back on it. Restore leaves the preview disarmed (no auto-preview on launch).
        // The restore is gated by the "Remember last item — Live TV" setting so users who want each category
        // to start at the top don't also get yanked to a saved channel on re-entry. The category restore
        // above is a separate toggle ("Remember last category — Live TV").
        viewModelScope.launch {
            _previewChannel.drop(1).filterNotNull().map { it.id }.debounce(800).distinctUntilChanged()
                .collect { settings.setLastLiveChannelId(it) }
        }
        viewModelScope.launch {
            if (!settings.rememberLastLive.first()) return@launch
            val savedId = settings.lastLiveChannelId.first()
            if (savedId > 0 && _previewChannel.value == null) {
                ctx.first { it.profileId >= 0 }
                channelDao.getById(savedId)?.let { if (_previewChannel.value == null) _previewChannel.value = it }
            }
        }
    }

    fun setSearchQuery(query: String) {
        _search.value = query
    }

    fun onChannelFocused(channel: ChannelEntity, armPreview: Boolean = true) {
        _previewArmed.value = armPreview
        _previewChannel.value = channel
    }

    /** The stored row of the channel in the details pane changed (a refresh renamed or moved it). */
    fun onShownChannelChanged(channel: ChannelEntity) {
        if (_previewChannel.value?.id == channel.id) _previewChannel.value = channel
    }

    // The in-pane preview only plays once the user has actually focused a channel — so restoring the last
    // focused channel on startup positions focus & the details pane WITHOUT auto-previewing on launch (#6).
    private val _previewArmed = MutableStateFlow(false)
    val previewArmed: StateFlow<Boolean> = _previewArmed.asStateFlow()


    /** In-pane preview playback (no history) — triggered by the UI after the focus settles. Runs on the
     *  lightweight ExoPlayer engine (fast HLS start), not mpv; the full/fullscreen player stays on mpv. */
    // Core owns tuning jobs and engine handovers; this view model owns browsing and alternatives.
    private val liveTuner: tv.own.owntv.player.LiveTuneController by lazy {
        tv.own.owntv.player.LiveTuneController(
            viewModelScope,
            tv.own.owntv.player.EnginePair(previewEngine, player),
            tv.own.owntv.player.LiveTuneController.CoreHost(
                context = appContext, settings = settings, sourceDao = sourceDao,
                resolver = streamUrlResolver, forceMpvStore = forceMpvStore,
                label = ::channelNumberLabel, sourceLookup = ::getSource,
                backToLiveEdge = ::clearTimeshift,
                connectivity = connectivity,
                liveFormatGroup = { ChannelAlternatives.key(it.name) },
                formatRecoveryExhausted = ::recoverExhaustedVersion,
                recoveryStopped = { channel, choice ->
                    if (choice != null && tuneSelection.owns(choice)) {
                        tv.own.owntv.player.FailedChannelAttempts.record(channel.name,
                            if (liveTuner.liveOnExo.value) previewEngine.errorInfo.value?.raw else player.errorInfo.value?.raw)
                        recoveryAttempts.cancel()
                        _failedLiveTuneId.value = choice
                    }
                },
                openedOwned = { channel, choice -> recoveryAttempts.complete(choice, channel.sourceId, channel.id, true) },
                abandoned = { channel, choice ->
                    if (choice != null && tuneSelection.owns(choice)) {
                        tv.own.owntv.player.FailedChannelAttempts.record(channel.name,
                            if (liveTuner.liveOnExo.value) previewEngine.errorInfo.value?.raw else player.errorInfo.value?.raw)
                        recoveryFailedId = channel.id
                        recoveryAttempts.complete(choice, channel.sourceId, channel.id, false)
                        if (!tryingChannelVersions && (liveInitialFormat.value == LiveInitialFormat.HLS_ONLY ||
                                liveTuner.temporaryFormat(channel) == null)) _failedLiveTuneId.value = choice
                    }
                },
                reopenRefused = { channel, choice, _, seconds ->
                    if (choice != null && tuneSelection.owns(choice)) {
                        _playingChannel.value = channel
                        recoveryAttempts.cancel()
                        _failedLiveTuneId.value = choice
                        android.widget.Toast.makeText(appContext,
                            appContext.getString(tv.own.owntv.R.string.player_reopen_wait, seconds),
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
            ),
        )
    }
    val previewBlockedSingleSession: StateFlow<Boolean> = liveTuner.previewBlockedSingleSession

    fun playPreview(channel: ChannelEntity) {
        if (_localTimeshift.value) return
        if (!isChannelVisible(channel, custom.value, hiddenCategoryIds.value, _selected.value, categoryVisibility.value.restricted)) return
        if (fullscreenTuneRequested || liveOnExo.value) return
        cancelChannelRecovery()
        liveTuner.preview(channel, muted = !livePreviewAudio.value)
    }

    // The ordered channel list the player zaps within (CH+/CH-, D-pad up/down) and shows in the
    // left-hand overlay. This is playback CONTEXT: the Favorites/History/All/folder/custom rail that
    // launched the channel, or a provider category explicitly selected in the in-player browser.
    // `channel.categoryId` remains metadata and is used only when a caller has no browse context.
    //
    // Which list is armed, where CH± lands and which background rebuild may publish all live in
    // [LiveZapList]. What stays here is the querying: the loaders below, because the hide/rename rules
    // they apply are shared with the browse lists and belong beside them.
    internal val channelVersionSettings: StateFlow<SectionCustomizations> get() = custom

    private fun groupedChannels(rows: List<ChannelEntity>, cust: SectionCustomizations): List<ChannelEntity> {
        if (!cust.groupChannelVersions) return rows
        val grouped = ChannelVersionPolicy.grouped(rows, cust)
        return grouped
    }

    /** Fixed startup owns foreground tuning; do not briefly reconnect the previously watched stream. */
    internal suspend fun hasFixedStartupChannel(): Boolean {
        val pid = profileDao.resolveExistingProfileId(settings.activeProfileId.first()) ?: return false
        return pid >= 0 && settings.startupMode(pid).first() == tv.own.owntv.core.settings.StartupMode.SPECIFIC_CHANNEL &&
            settings.startupChannel(pid).first() != null
    }

    internal suspend fun channelVersions(channel: ChannelEntity, includeHidden: Boolean = false): List<ChannelEntity> {
        val original = channelDao.getById(channel.id) ?: return emptyList()
        val profile = ctx.first { it.profileId >= 0 }
        if (original.sourceId !in profile.sourceIds) return emptyList()
        val profileEntity = profileDao.getById(profile.profileId) ?: return emptyList()
        val isKids = profileEntity.isKids
        val cust = customize.observe(profile.profileId, MediaType.LIVE).first()
        val rows = loadVersionGroup(original, cust)
        val customKey = (zapList.key.value as? LiveKey.Custom) ?: (_selected.value as? LiveKey.Custom)
        val customMember = customKey?.takeIf { it.id !in cust.hiddenCategories }?.let { key ->
            val ids = customCategoryDao.itemIds(profile.profileId, MediaType.LIVE, key.id).toSet()
            rows.any { it.id in ids }
        } == true
        val catIds = rows.mapNotNull { it.categoryId }.distinct()
        val categoriesById = if (catIds.isNotEmpty()) {
            catIds.chunked(400).flatMap { categoryDao.getByIds(it) }.associateBy { it.id }
        } else emptyMap()
        val originalGroupKey = ChannelVersionPolicy.groupKey(original, cust)
        val filtered = rows.filter { candidate ->
            ChannelVersionPolicy.groupKey(candidate, cust) == originalGroupKey &&
                tv.own.owntv.core.content.AdultCategoryClassifier.allows(isKids, candidate.categoryId?.let { categoriesById[it]?.name }) &&
                (customMember || candidate.categoryId?.let { categoriesById[it] }?.let { CustomizeKeys.category(it) !in cust.hiddenCategories } != false) &&
                (includeHidden || CustomizeKeys.channel(candidate) !in cust.hiddenItems)
        }
        if (ctx.value.profileId != profile.profileId || original.sourceId !in ctx.value.sourceIds) return emptyList()
        return ChannelVersionPolicy.ordered(filtered, if (includeHidden) cust.copy(prioritizeChannelVersions = true) else cust, includeHidden = includeHidden)
    }

    private suspend fun loadVersionGroup(channel: ChannelEntity, cust: SectionCustomizations): List<ChannelEntity> {
        val group = ChannelVersionPolicy.groupKey(channel, cust)
        val automatic = channelDao.searchList(ChannelAlternatives.searchTerm(group.substringAfter(':')), listOf(channel.sourceId), 2_000)
        val explicitKeys = cust.channelVersionGroups.filterValues { it == group }.keys
            .filter { it.startsWith("${channel.sourceId}:") }
        val explicit = if (explicitKeys.isEmpty()) {
            emptyList()
        } else {
            val tails = explicitKeys.map { CustomizeKeys.tailOf(it) }.distinct().filter { it.isNotBlank() }
            val byRemote = if (tails.isNotEmpty()) {
                tails.chunked(400).flatMap { channelDao.findByRemoteIds(channel.sourceId, it) }.associateBy { it.remoteId }
            } else {
                emptyMap()
            }
            val missingTails = tails.filter { it !in byRemote.keys }
            val byName = if (missingTails.isNotEmpty()) {
                missingTails.chunked(400).flatMap { channelDao.findByNames(channel.sourceId, it) }.associateBy { it.name }
            } else {
                emptyMap()
            }
            explicitKeys.mapNotNull { key ->
                val tail = CustomizeKeys.tailOf(key)
                byRemote[tail] ?: byName[tail]
            }
        }
        return (automatic + explicit + channel).distinctBy { it.id }
            .filter { ChannelVersionPolicy.groupKey(it, cust) == group }
    }

    internal suspend fun channelVersionCandidates(channel: ChannelEntity, query: String): List<ChannelEntity> {
        if (query.isBlank()) return emptyList()
        val profile = ctx.first { it.profileId >= 0 }
        if (channel.sourceId !in profile.sourceIds) return emptyList()
        val profileEntity = profileDao.getById(profile.profileId) ?: return emptyList()
        val isKids = profileEntity.isKids
        val cust = customize.observe(profile.profileId, MediaType.LIVE).first()
        val group = ChannelVersionPolicy.groupKey(channel, cust)
        val raw = channelDao.searchList(query.trim(), listOf(channel.sourceId), 200)
        if (raw.isEmpty()) return emptyList()
        val preFiltered = raw.filter { candidate ->
            ChannelVersionPolicy.groupKey(candidate, cust) != group &&
                candidate.sourceId in profile.sourceIds &&
                CustomizeKeys.channel(candidate) !in cust.hiddenItems
        }
        if (preFiltered.isEmpty()) return emptyList()
        val catIds = preFiltered.mapNotNull { it.categoryId }.distinct()
        val categoriesById = if (catIds.isNotEmpty()) {
            catIds.chunked(400).flatMap { categoryDao.getByIds(it) }.associateBy { it.id }
        } else emptyMap()
        val result = preFiltered.filter { candidate ->
            tv.own.owntv.core.content.AdultCategoryClassifier.allows(isKids, candidate.categoryId?.let { categoriesById[it]?.name }) &&
                (candidate.categoryId?.let { categoriesById[it] }?.let { CustomizeKeys.category(it) !in cust.hiddenCategories } != false)
        }
        if (ctx.value.profileId != profile.profileId || channel.sourceId !in ctx.value.sourceIds) return emptyList()
        return result
    }

    internal suspend fun addChannelVersion(owner: ChannelEntity, candidate: ChannelEntity): Boolean {
        val pid = ctx.value.profileId
        if (pid < 0 || owner.sourceId != candidate.sourceId) return false
        val original = channelDao.getById(owner.id) ?: return false
        if (ctx.value.profileId != pid || !isVisibleToActiveProfile(original) || !isVisibleToActiveProfile(candidate)) return false
        return runCatching {
            customize.update(pid, MediaType.LIVE) { current ->
                val group = ChannelVersionPolicy.groupKey(original, current)
                current.copy(channelVersionGroups = current.channelVersionGroups + (CustomizeKeys.channel(candidate) to group))
            }
            true
        }.getOrDefault(false)
    }

    internal suspend fun removeManualChannelVersion(channel: ChannelEntity): Boolean {
        val pid = ctx.value.profileId
        if (pid < 0 || channel.sourceId !in ctx.value.sourceIds) return false
        return try {
            val original = channelDao.getById(channel.id) ?: return false
            if (ctx.value.profileId != pid || original.sourceId !in ctx.value.sourceIds) return false
            customize.update(pid, MediaType.LIVE) { current ->
                current.copy(channelVersionGroups = current.channelVersionGroups - CustomizeKeys.channel(original))
            }
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    internal suspend fun saveChannelVersionOrder(channel: ChannelEntity, rows: List<ChannelEntity>?): Boolean {
        val pid = ctx.value.profileId
        if (pid < 0) return false
        try {
            val original = channelDao.getById(channel.id) ?: return false
            if (ctx.value.profileId != pid || original.sourceId !in ctx.value.sourceIds) return false
            val group = ChannelVersionPolicy.groupKey(original, custom.value)
            customize.update(pid, MediaType.LIVE) { current ->
                if (rows == null) current.copy(channelVersionOrders = current.channelVersionOrders - group)
                else {
                    val newOrder = rows.map(ChannelVersionPolicy::versionKey).distinct()
                    val old = ChannelVersionPolicy.manualOrder(original, current)
                    val pending = newOrder.toMutableList()
                    val merged = old.map { if (it in newOrder) pending.removeAt(0) else it } + pending
                    current.copy(channelVersionOrders = current.channelVersionOrders + (group to org.json.JSONArray(merged).toString()))
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { return false }
        return true
    }

    internal fun playChannelVersion(channel: ChannelEntity) {
        _previewChannel.value = channel
        ensurePlaying(channel, explicitVersion = true)
    }

    private val zapList = LiveZapList(
        scope = viewModelScope,
        playingChannelId = { _previewChannel.value?.id },
        loadForChannel = ::channelsAroundChannel,
        loadForCategory = ::channelsInCategory,
        loadWindowAround = ::buildZapList,
        categoryName = { id -> categoryDao.getById(id)?.name },
        matchesPlaying = { item, id ->
            val playing = _previewChannel.value
            item.id == id || (custom.value.groupChannelVersions &&
                ChannelVersionPolicy.groupKey(item, custom.value) ==
                    playing?.takeIf { it.id == id }?.let { ChannelVersionPolicy.groupKey(it, custom.value) })
        },
    )
    val canZap: StateFlow<Boolean> = zapList.canZap
    init {
        viewModelScope.launch {
            database.invalidationTracker.createFlow(
                "channels", "categories", "content_order", "custom_category_members",
                emitInitialState = false,
            ).collect {
                catalogRevision.value += 1
                zapList.catalogChanged()
                // The list itself can miss a change that lands right behind its first read, and then never hears of
                // it: a refresh inserts and then deletes, and the deleted channels stayed on screen.
                openChannelList?.let { (revision, list) -> if (revision < catalogRevision.value) list.invalidate() }
            }
        }
    }
    val recentChannelWaitSeconds: StateFlow<Int> = liveTuner.recentChannelWaitSeconds
    val waitingForRecentChannel: StateFlow<Boolean> = liveTuner.waitingForRecentChannel
    val requestedLiveFormat = liveTuner.requestedFormat
    val liveInitialFormat = settings.liveInitialFormat.stateIn(viewModelScope, SharingStarted.Eagerly, LiveInitialFormat.DEFAULT)
    val silentFormatOpening = liveTuner.silentFormatOpening
    val tryingFormats = liveTuner.tryingFormats

    private val exhaustedPlaybackVersions = mutableSetOf<Long>()
    private val _alternativeVersionNotice = MutableStateFlow<Long?>(null)
    val alternativeVersionNotice = _alternativeVersionNotice.asStateFlow()

    private fun recoverExhaustedVersion(channel: ChannelEntity, choice: Long?): Boolean {
        if (choice == null || !tuneSelection.owns(choice) || !fullscreenTuneRequested || !appForeground) return false
        viewModelScope.launch {
            kotlinx.coroutines.yield()
            if (!tuneSelection.owns(choice) || !fullscreenTuneRequested) return@launch
            val selection = liveChannelSelection
            cancelChannelRecovery()
            playChannel(channel, explicitVersion = selection?.explicitVersion == true,
                forceExo = selection?.forceExo == true, skipInitial = true)
        }
        return true
    }

    suspend fun hasLiveFormatChoice(channel: ChannelEntity): Boolean =
        liveTuner.offersManualFormat(channel, getSource(channel.sourceId))

    fun chooseLiveFormat(channel: ChannelEntity, format: tv.own.owntv.core.settings.ChannelStreamFormat) {
        if (!fullscreenTuneRequested || _playingChannel.value?.let { it.id == channel.id && it.sourceId == channel.sourceId } != true ||
            _localTimeshift.value || _catchupActive.value || timeshift.isRewound ||
            liveInitialFormat.value == LiveInitialFormat.HLS_ONLY) return
        if (waitingForRecentChannel.value && liveTuner.temporaryFormat(channel) == format) return
        val currentFormat = requestedLiveFormat.value ?: liveTuner.temporaryFormat(channel)
        val selection = liveChannelSelection
        cancelChannelRecovery()
        playChannel(channel, explicitVersion = selection?.explicitVersion == true, forceExo = selection?.forceExo == true,
            format = format, immediateFormatSwitch = format != currentFormat)
    }
    /** Repeating only the format that just failed could never reach the one that works. */
    fun retryLive(channel: ChannelEntity) =
        chooseLiveFormat(channel, liveTuner.temporaryFormat(channel) ?: tv.own.owntv.core.settings.ChannelStreamFormat.AUTO)
    internal fun hasReopenRetry(channel: ChannelEntity): Boolean = liveTuner.hasReopenRetry(channel)
    val zapChannels: StateFlow<List<ChannelEntity>> = zapList.channels
    val zapListTitle: StateFlow<String?> = zapList.title
    val zapListKey: StateFlow<LiveKey?> = zapList.key

    /** The quick list shares the main list's sorting query, including persisted manual positions. */
    fun prepareChannelList() {
        val channel = _playingChannel.value ?: _previewChannel.value ?: return
        val key = zapList.key.value ?: when (val selected = _selected.value) {
            is LiveKey.Folder -> selected.takeIf { it.id == channel.categoryId } ?: LiveKey.All
            LiveKey.Catchup -> if (channel.catchup) selected else LiveKey.All
            else -> selected
        }
        val args = Args(key, ctx.value, "", sortMode.value, custResolved.value)
        if (args.ctx.profileId < 0 || channel.sourceId !in args.ctx.sourceIds) return
        fun current() = ctx.value == args.ctx && custResolved.value == args.cs && sortMode.value == args.sort
        val heading = railItems.value.firstOrNull { it.key == args.key }?.title
            ?: zapList.title.value.takeIf { zapList.key.value == args.key }
        zapList.refreshFromBrowse(heading, args.key, (args.key as? LiveKey.Folder)?.id,
            load = {
                withContext(Dispatchers.IO) {
                    if (!current()) return@withContext emptyList()
                    val include: (ChannelEntity) -> Boolean = { ch ->
                        isChannelVisible(ch, args.cs.cust, args.cs.hiddenCats, args.key, args.cs.restrictedCats) &&
                            (args.cs.cust.movedFromOrigin[CustomizeKeys.channel(ch)]?.let { origin ->
                                args.key !is LiveKey.Folder || origin != folderContextKeys.value[args.key.id]
                            } ?: true)
                    }
                    val ids = if (args.cs.cust.groupChannelVersions) {
                        groupedBrowseIds?.takeIf { it.first == args && it.second == catalogRevision.value }?.third
                            ?: collectZapIds(GroupedChannelPagingSource(pagingSource(args.key, args.ctx, args.query, args.sort, args.renamed), include,
                                { ChannelVersionPolicy.groupKey(it, args.cs.cust) },
                                { previous, next -> ChannelVersionPolicy.ordered(listOf(previous, next), args.cs.cust).first() },
                            )) { true }
                    } else collectZapIds(pagingSource(args.key, args.ctx, args.query, args.sort, args.renamed), include)
                    if (!current() || ids.isEmpty()) return@withContext emptyList()
                    val candidates = ids.toHashSet()
                    val anchor = channel.id.takeIf { it in candidates }
                        ?: zapList.channels.value.firstOrNull { it.id in candidates && matchesChannelRow(it, channel) }?.id
                        ?: if (args.cs.cust.groupChannelVersions) loadVersionGroup(channel, args.cs.cust)
                            .firstOrNull { it.id in candidates }?.id else null
                    val window = if (anchor != null) zapWindowIds(ids, anchor, 0, ZAP_LIST_LIMIT) else ids.take(ZAP_LIST_LIMIT)
                    val rows = window.chunked(400).flatMap { channelDao.getByIds(it) }.associateBy { it.id }
                    if (!current()) return@withContext emptyList()
                    window.mapNotNull { rows[it] }.map { row ->
                        args.cs.cust.itemNames[CustomizeKeys.channel(row)]?.let { row.copy(name = it) } ?: row
                    }
                }
            }, adjacent = browseWindowLoader(args), revision = { catalogRevision.value }, isCurrent = ::current)
    }

    // --- Category browser (second Left press shows all categories) ---
    private val _showCategoryBrowser = MutableStateFlow(false)
    val showCategoryBrowser: StateFlow<Boolean> = _showCategoryBrowser.asStateFlow()

    /** Same visible provider/custom categories and ordering as the browse rail. */
    val browserCategories: StateFlow<List<LiveRailItem>> = railItems
        .map { rows -> rows.filter { it.key is LiveKey.Folder || it.key is LiveKey.Custom } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun showCategories() { _showCategoryBrowser.value = true }
    fun hideCategoryBrowser() { _showCategoryBrowser.value = false }

    fun loadChannelsForCategory(key: LiveKey) {
        when (key) {
            is LiveKey.Folder -> zapList.armForCategory(key.id) { _showCategoryBrowser.value = false }
            is LiveKey.Custom -> {
                val owner = ctx.value
                val title = browserCategories.value.firstOrNull { it.key == key }?.title ?: return
                zapList.armForCustom(key, title, load = {
                    channelsInCustomCategory(key, owner).takeIf { ctx.value == owner }.orEmpty()
                }) { _showCategoryBrowser.value = false }
            }
            else -> Unit
        }
    }

    private suspend fun channelsInCustomCategory(key: LiveKey.Custom, owner: Ctx): List<ChannelEntity> {
        if (owner.profileId < 0) return emptyList()
        val raw = withContext(Dispatchers.IO) {
            customCategoryDao.snapshotChannels(owner.profileId, key.id, owner.sourceIds.ifEmpty { listOf(-1L) }, ZAP_LIST_LIMIT)
        }
        val state = custResolved.value
        return groupedChannels(raw.filter { isChannelVisible(it, state.cust, state.hiddenCats, key, state.restrictedCats) }, state.cust)
            .map { ch -> state.cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
    }

    /** One provider category, in its manual order — the in-player category browser's pick. */
    private suspend fun channelsInCategory(categoryId: Long): List<ChannelEntity> {
        val pid = currentProfileId() ?: return emptyList()
        val ctxKey = folderContextKeys.value[categoryId] ?: ""
        val raw = withContext(Dispatchers.IO) {
            channelDao.snapshotByCategoryManual(categoryId, pid, ctxKey, ZAP_LIST_LIMIT)
        }
        val cust = custom.value
        val hiddenCats = hiddenCategoryIds.value
        return groupedChannels(raw
            .filter { CustomizeKeys.channel(it) !in cust.hiddenItems && (it.categoryId == null || it.categoryId !in hiddenCats) }, cust)
            .map { ch -> cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
    }

    /** [channel]'s own provider category, with the same hide/rename treatment the browsing lists get,
     *  so the in-player overlay matches what the user sees everywhere else. */
    private suspend fun channelsAroundChannel(channel: ChannelEntity): List<ChannelEntity> {
        val catId = channel.categoryId
        val pid = currentProfileId()
        val raw = withContext(Dispatchers.IO) {
            if (catId != null && pid != null) {
                channelDao.snapshotByCategoryManual(catId, pid, folderContextKeys.value[catId] ?: "", ZAP_LIST_LIMIT)
            } else {
                // No category on this row (hand-made M3U entries) — fall back to All Channels.
                channelDao.snapshotAll(ctx.value.sourceIds.ifEmpty { listOf(-1L) }, ZAP_LIST_LIMIT)
            }
        }
        val cust = custom.value
        val hiddenCats = hiddenCategoryIds.value
        return groupedChannels(raw
            .filter { CustomizeKeys.channel(it) !in cust.hiddenItems && (it.categoryId == null || it.categoryId !in hiddenCats) }, cust)
            .map { ch -> cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
    }

    /** The profile's recently-watched channels, for the right-hand in-player history overlay. */
    suspend fun historyChannels(limit: Int = HISTORY_LIST_LIMIT): List<ChannelEntity> {
        val pid = currentProfileId() ?: return emptyList()
        val cust = custom.value
        val hiddenCats = hiddenCategoryIds.value
        return channelDao.recentlyWatched(pid, limit).first()
            .filter { CustomizeKeys.channel(it) !in cust.hiddenItems && (it.categoryId == null || it.categoryId !in hiddenCats) }
            .map { ch -> cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
    }

    /** True when full-screen is running on the **ExoPlayer** engine (a promoted preview) rather than mpv.
     *  The shell renders the ExoPlayer surface instead of mpv's when this is set. */
    // Engine routing can suspend. A delayed browse preview must not overtake a fullscreen choice.
    private var fullscreenTuneRequested = false
    val liveOnExo: StateFlow<Boolean> = liveTuner.liveOnExo
    val liveVideoEngine = liveTuner.videoEngine
    // The startup uses ExoPlayer and rejects an engine toggle until the tune is routed.
    private val _startupExoSelection = MutableStateFlow<Long?>(null)

    // Apply the "Preview audio" toggle to a preview that is ALREADY playing — it used to take effect only
    // on the next tune, so turning it off left the current channel audible until focus moved. Never while
    // promoted to full-screen (_liveOnExo): that stream is meant to be heard.
    // Declared HERE, below _liveOnExo/previewEngine: viewModelScope is Main.immediate, so this collector
    // starts inline during construction and must not touch a property initialized further down the class.
    init {
        viewModelScope.launch {
            livePreviewAudio.collect { on ->
                if (!liveOnExo.value && previewEngine.currentUrl != null) previewEngine.setMuted(!on)
            }
        }
        viewModelScope.launch { player.archiveEnded.collect { continueAfterCatchup() } }
        player.onArchiveStopped = ::continueArchive
        player.onArchiveSeek = ::seekArchive
        viewModelScope.launch { player.error.collect { if (it != null) onArchiveError(it) } }
        if (tv.own.owntv.core.player.PlayerBudget.of(appContext).lowSpec) {
            viewModelScope.launch {
                liveOnExo.collect { fullScreen -> previewEngine.setMaxVideoHeight(if (fullScreen) null else PREVIEW_MAX_HEIGHT) }
            }
        }
    }

    /** Stable return target, independent of incidental browsing focus during the screen transition. */
    var fullscreenReturnChannel: ChannelEntity? = null
        private set

    fun finishFullscreenFocusRestore() {
        fullscreenReturnChannel = null
    }

    fun matchesChannelRow(row: ChannelEntity, channel: ChannelEntity): Boolean {
        val current = custom.value
        return row.id == channel.id || (current.groupChannelVersions &&
            ChannelVersionPolicy.groupKey(row, current) == ChannelVersionPolicy.groupKey(channel, current))
    }

    fun onFullscreenExited() {
        // Snapshot before shell/list focus can change the browsing preview (or clear playback).
        fullscreenReturnChannel = _playingChannel.value ?: _previewChannel.value
        if (localSession != null) { disposeLocalTimeshift(); liveTuner.stopExo(); player.stop() }
        fullscreenTuneRequested = false
        cancelChannelRecovery()
        liveTuner.detach(keepPreview = livePreviewEnabled.value)
        // Leaving full-screen ends the rewind: the archive stream is torn down with the player, and the
        // 1 Hz "behind live" ticker would otherwise keep running against nothing for the rest of the session.
        clearTimeshift()
    }

    fun clearLiveOnExo() {
        disposeLocalTimeshift()
        fullscreenTuneRequested = false
        cancelChannelRecovery()
        liveTuner.releaseForArchive()
    }

    /** The most-recently-watched live channel for the active profile (for "resume last channel"). Waits
     *  for the profile to be known, then reads the newest watch-history row. Null if there is none. */
    suspend fun lastWatchedLiveChannel(): ChannelEntity? {
        val pid = ctx.first { it.profileId >= 0 }.profileId
        return channelDao.recentlyWatched(pid, 1).first().firstOrNull()
    }

    /** Final startup/deep-entry visibility check, including profile source and Customize policy. */
    suspend fun isVisibleToActiveProfile(channel: ChannelEntity): Boolean {
        val current = ctx.first { it.profileId >= 0L }
        if (channel.sourceId !in current.sourceIds) return false
        val profile = profileDao.getById(current.profileId) ?: return false
        val customizations = customize.observe(current.profileId, MediaType.LIVE).first()
        if (CustomizeKeys.channel(channel) in customizations.hiddenItems) return false
        val category = channel.categoryId?.let { categoryDao.getById(it) }
        if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(profile.isKids, category?.name)) return false
        return category == null || CustomizeKeys.category(category) !in customizations.hiddenCategories
    }

    private suspend fun filterVisibleChannels(
        rows: List<ChannelEntity>,
        profile: Ctx,
        cust: SectionCustomizations,
    ): List<ChannelEntity> {
        if (rows.isEmpty()) return emptyList()
        val candidateRows = rows.filter { it.sourceId in profile.sourceIds && CustomizeKeys.channel(it) !in cust.hiddenItems }
        if (candidateRows.isEmpty()) return emptyList()
        val profileEntity = profileDao.getById(profile.profileId)
        val isKids = profileEntity?.isKids == true
        val catIds = candidateRows.mapNotNull { it.categoryId }.distinct()
        val categoriesById = if (catIds.isNotEmpty()) {
            catIds.chunked(400).flatMap { categoryDao.getByIds(it) }.associateBy { it.id }
        } else emptyMap()
        return candidateRows.filter { candidate ->
            tv.own.owntv.core.content.AdultCategoryClassifier.allows(isKids, candidate.categoryId?.let { categoriesById[it]?.name }) &&
                (candidate.categoryId?.let { categoriesById[it] }?.let { CustomizeKeys.category(it) !in cust.hiddenCategories } != false)
        }
    }

    private suspend fun fallbackPlaybackKeys(
        channels: List<ChannelEntity>,
        profileId: Long,
        forceExo: Boolean,
    ): Map<Long, ChannelFallbackPlayback> {
        val source = getSource(channels.first().sourceId) ?: return emptyMap()
        // A portal command can resolve to a new URL at tune time.
        if (streamUrlResolver.needsResolve(source)) return emptyMap()
        val configs = settings.channelPlaybackConfigs.first()
        val legacyTs = settings.manualTsChannels.first()
        val mpvPins = if (forceExo) emptySet() else forceMpvStore.urls.first()
        val exoPins = if (forceExo) emptySet() else forceMpvStore.exoUrls.first()
        val prefs = database.playbackPrefsDao()
        return channels.associate { channel ->
            val options = configs.firstOrNull { it.channel.matches(channel) }?.options
            val savedTs = legacyTs.any { it.matches(channel) }
            val manualTs = options?.directTs(savedTs) ?: savedTs
            val contentKey = enginePinKey(channel.sourceId, MediaType.LIVE.name, channel.remoteId) ?: channel.streamUrl
            val pin = when {
                forceExo || options?.engine != null || manualTs -> null
                contentKey in mpvPins -> true
                contentKey in exoPins -> false
                channel.streamUrl in mpvPins -> true
                channel.streamUrl in exoPins -> false
                else -> null
            }
            val remembered = prefs.get(profileId, contentKey)
            channel.id to ChannelFallbackPlayback(
                url = channel.streamUrl,
                headers = StreamHeaders.decode(StreamHeaders.forSource(source, channel.httpHeaders)),
                drm = channel.drmConfig,
                manifest = channel.manifestType,
                directSource = channel.directSource,
                options = options,
                manualTs = manualTs,
                enginePin = pin,
                audioDelayMs = options?.audioDelayMs ?: remembered?.audioDelayMs,
                zoomMode = remembered?.zoomMode,
            )
        }
    }

    /** Open a channel fullscreen, preserving the browse context it was launched from. The channel's
     *  provider category is metadata (used by [previewCategoryName]); it must not replace Favorites,
     *  History, All, a custom category, or the provider folder the user is actually browsing. */
    fun watchFullscreen(channel: ChannelEntity, list: List<ChannelEntity>, explicitVersion: Boolean = false,
        pagedBrowse: Boolean = false, forceExo: Boolean = false) {
        _previewChannel.value = channel
        // Opened with no browse list behind it — the catch-up programme dialog does exactly this. Without
        // a zap list, CH+/CH− and the channel-list button are dead for the rest of the session, so rebuild
        // the channel's own category the way the Guide/Search path does.
        if (list.none { matchesChannelRow(it, channel) }) {
            zapList.armFor(channel)
            ensurePlaying(channel, explicitVersion, forceExo)
            return
        }
        val key = _selected.value
        zapList.armFromBrowse(
            channels = list,
            title = railItems.value.firstOrNull { it.key == key }?.title,
            // Built-in rails (Favorites / History / All) carry no title — their labels are UI strings.
            // Hand the key out so the overlay can name them properly instead of "All channels".
            key = key,
            categoryId = (key as? LiveKey.Folder)?.id,
            adjacent = if (pagedBrowse) activeBrowseArgs?.let(::browseWindowLoader) else null,
            revision = { catalogRevision.value },
        )
        ensurePlaying(channel, explicitVersion, forceExo)
    }

    /** Tune a channel picked outside the Live TV list — the Guide, or a Search result (F05). Same as
     *  [ensurePlaying] except history is written straight away: this is a deliberate one-shot pick (you
     *  chose a channel, or "Watch channel" in a programme dialog), not the zap-through-a-category flow
     *  the history debounce exists to filter, and such a channel was not reliably landing in History.
     *
     *  Every live entry point funnels through here into [playChannel], so Prefer HLS, the
     *  ExoPlayer→mpv ladder, compatibility-mode pins, learned stream quirks, the per-playlist
     *  pre-buffer and the external-player toggle apply however the channel was found. */
    fun watchFromGuide(channel: ChannelEntity) {
        val owner = ctx.value.profileId
        zapList.armFor(channel)
        ensurePlaying(channel)
        recordLiveHistory(channel, owner, immediate = true)
    }

    /** A CH+/CH− step may suspend at the edge of the current list window. */
    private var adjacentZapJob: Job? = null
    fun zap(delta: Int) {
        if (!appForeground) return
        cancelChannelRecovery()
        adjacentZapJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val next = try {
                    zapList.nextAvailable(delta)
                } finally {
                    // Hand off before zapTo can cancel pending work as part of starting the tune.
                    if (adjacentZapJob === coroutineContext[Job]) adjacentZapJob = null
                }
                ensureActive()
                if (appForeground && next != null) zapTo(next)
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                ensureActive()
                if (appForeground) android.widget.Toast.makeText(appContext, tv.own.owntv.R.string.channel_recovery_failed,
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }
        adjacentZapJob?.start()
    }

    private fun browseWindowLoader(args: Args): suspend (Long, Int) -> ZapWindow? {
        val mutex = kotlinx.coroutines.sync.Mutex()
        var ids: LongArray? = null
        var indexedRevision = -1L
        fun current() = ctx.value == args.ctx && custResolved.value == args.cs
        return loader@{ anchor, delta ->
            mutex.lock()
            try {
                if (!current()) return@loader null
                repeat(2) {
                    val revision = catalogRevision.value
                    val previousOrder = ids ?: zapList.channels.value.map { it.id }.toLongArray()
                    if (indexedRevision != revision) ids = null
                    val order = ids ?: withContext(Dispatchers.IO) {
                        val include: (ChannelEntity) -> Boolean = { ch ->
                            isChannelVisible(ch, args.cs.cust, args.cs.hiddenCats, args.key, args.cs.restrictedCats) &&
                                (args.cs.cust.movedFromOrigin[CustomizeKeys.channel(ch)]?.let { origin ->
                                    args.key !is LiveKey.Folder || origin != folderContextKeys.value[args.key.id]
                                } ?: true)
                        }
                        if (args.cs.cust.groupChannelVersions) {
                            groupedBrowseIds?.takeIf { it.first == args && it.second == revision }?.third
                                ?: collectZapIds(GroupedChannelPagingSource(
                                    pagingSource(args.key, args.ctx, args.query, args.sort, args.renamed), include,
                                    { ch -> ChannelVersionPolicy.groupKey(ch, args.cs.cust) },
                                    { previous, next -> ChannelVersionPolicy.ordered(listOf(previous, next), args.cs.cust).first() },
                                )) { true }
                        } else collectZapIds(pagingSource(args.key, args.ctx, args.query, args.sort, args.renamed), include)
                    }.also { ids = it; indexedRevision = revision }
                    if (!current()) return@loader null
                    if (catalogRevision.value != revision) { ids = null; return@repeat }
                    val actualAnchor = order.firstOrNull { it == anchor } ?: zapList.channels.value
                        .firstOrNull { it.id in order && _previewChannel.value?.let { playing -> matchesChannelRow(it, playing) } == true }?.id
                        ?: replacementZapAnchor(order, previousOrder, anchor, delta)
                        ?: return@loader null
                    val position = order.indexOf(actualAnchor)
                    if (position < 0 || order.size < 2) return@loader null
                    val targetId = order[Math.floorMod(position + delta, order.size)]
                    val windowIds = zapWindowIds(order, actualAnchor, delta)
                    val rows = withContext(Dispatchers.IO) { channelDao.getByIds(windowIds).associateBy { it.id } }
                    if (!current()) return@loader null
                    if (catalogRevision.value != revision) { ids = null; return@repeat }
                    val ordered = windowIds.mapNotNull { rows[it] }.map { ch ->
                        args.cs.cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch
                    }
                    val target = ordered.firstOrNull { it.id == targetId }
                    if (target == null) { ids = null; groupedBrowseIds = null; return@repeat }
                    return@loader ZapWindow(target, ordered)
                }
                null
            } finally { mutex.unlock() }
        }
    }

    /**
     * CH+/- step: show the channel at once, open the stream once the user stops moving.
     *
     * Holding the channel key steps roughly every 170 ms, and every step used to open a stream —
     * thirteen opens in 3.6 s on a real remote. Providers answer that as abuse: a one-session Xtream
     * panel locks the account for ~2 minutes (HTTP 458, every channel refused until it clears), and a
     * Stalker portal returns 429 for the duration of the burst. Neither is a playback problem, and no
     * fallback ladder can help, because the stream the user actually wants is refused too.
     *
     * So the *decision* stays instant — the channel changes on screen, history and the zap anchor move,
     * and the next press steps from here. An isolated press starts immediately; subsequent rapid
     * presses wait [ZAP_TUNE_DELAY_MS] and cancel the pending tune. A burst opens its first and final
     * selection instead of opening a stream for every channel crossed.
     *
     * Deliberately NOT applied to deliberate picks ([ensurePlaying] from the channel list, Guide, Home
     * or a deep link): those are a single considered choice and must open immediately.
     */
    private var lastZapPressMs: Long? = null
    private fun zapTo(channel: ChannelEntity) {
        val now = android.os.SystemClock.elapsedRealtime()
        val tuneDelay = zapTuneDelayMs(lastZapPressMs, now)
        lastZapPressMs = now
        tv.own.owntv.player.ZapTiming.shared.mark(
            tv.own.owntv.core.player.enginePinKey(channel.sourceId, "LIVE", channel.remoteId), now)

        rememberLocalPosition()
        if (liveOnExo.value) previewEngine.deferCurrentTune()
        _previewChannel.value = channel
        _playingChannel.value = channel
        pendingZapTuneJob?.cancel()
        if (tuneDelay == 0L) {
            pendingZapTuneJob = null
            startSelectedChannel(channel)
            return
        }
        pendingZapTuneJob = viewModelScope.launch {
            delay(tuneDelay)
            // Cleared before handing over, so [startSelectedChannel] does not cancel its own job
            // it is running inside.
            pendingZapTuneJob = null
            startSelectedChannel(channel)
        }
    }

    private var pendingZapTuneJob: Job? = null

    /**
     * Direct-tune: resolve a provider channel number to a channel and tune it.
     *
     * Two-stage lookup: the playing channel's source first, then other active Live sources only when
     * the current source has zero visible matches. Duplicate numbers are resolved via zap-context
     * tiebreaker. Hidden channels/categories are excluded.
     *
     * What happens after resolution — immediate playback, the guarded background rebuild of the
     * bounded window, and the CH+/- anchor that covers the gap — is [LiveZapList.directTune].
     */
    suspend fun tuneByNumber(number: Int): tv.own.owntv.player.DirectTuneResult {
        cancelChannelRecovery()
        val tuneId = tuneSelection.current
        try {
            val currentChannel = _previewChannel.value ?: return tv.own.owntv.player.DirectTuneResult.NotFound(number)
            val snapshotSourceIds = ctx.value.sourceIds
            // Snapshot the zap list at lookup START so the resolver's zap-context tiebreaker is
            // stable for the duration of the IO query. After the lookup completes and context
            // validity is verified we re-read zapList: a previous background rebuild may have
            // published during the IO window, and the new tune must use the freshest view of the
            // list for anchor selection and the "already present, skip rebuild" check. Using the
            // stale snapshot there would lose the fallback anchor or incorrectly skip rebuilding.
            val snapshotZapList = zapList.channels.value
            val snapshotZapKey = zapList.key.value

            // DB queries on IO; playback on Main (ExoPlayer/mpv require main thread).
            val resolved = withContext(Dispatchers.IO) {
                // Resolve hidden categories for sources not in the active set (source may have been removed).
                val activeHiddenCats = hiddenCategoryIds.value.toMutableSet()
                if (currentChannel.sourceId !in snapshotSourceIds) {
                    val cats = categoryDao.observe(listOf(currentChannel.sourceId), MediaType.LIVE).first()
                    val cust = custom.value
                    if (cust.hiddenCategories.isNotEmpty()) {
                        cats.filter { CustomizeKeys.category(it) in cust.hiddenCategories }.forEach { activeHiddenCats += it.id }
                    }
                }
                val currentCustom = custom.value

                // Stage 1: query the currently playing source.
                val currentSourceCandidates = channelDao.findByNumber(
                    listOf(currentChannel.sourceId), number,
                ).filter { isChannelVisible(it, currentCustom, activeHiddenCats,
                    snapshotZapKey.takeIf { key -> key is LiveKey.Custom && snapshotZapList.any { member -> matchesChannelRow(member, it) } },
                    categoryVisibility.value.restricted) }

                if (currentSourceCandidates.isNotEmpty()) {
                    val resolvedId = tv.own.owntv.player.resolveDirectTuneCandidate(
                        currentSourceCandidates.map { it.id },
                        snapshotZapList.map { it.id }.toSet(),
                    )
                    val r = resolvedId?.let { id -> currentSourceCandidates.first { it.id == id } }
                        ?: return@withContext ChannelNumberLookupResult.Ambiguous(currentSourceCandidates.size)
                    val customName = currentCustom.itemNames[CustomizeKeys.channel(r)]
                    return@withContext ChannelNumberLookupResult.Found(customName?.let { r.copy(name = it) } ?: r)
                }

                // Stage 2: fallback to other active Live sources.
                val fallbackSourceIds = snapshotSourceIds.filter { it != currentChannel.sourceId }
                if (fallbackSourceIds.isEmpty()) return@withContext ChannelNumberLookupResult.NotFound

                val fallbackCandidates = channelDao.findByNumber(fallbackSourceIds, number)
                    .filter { isChannelVisible(it, currentCustom, activeHiddenCats,
                    snapshotZapKey.takeIf { key -> key is LiveKey.Custom && snapshotZapList.any { member -> matchesChannelRow(member, it) } },
                    categoryVisibility.value.restricted) }
                if (fallbackCandidates.isEmpty()) return@withContext ChannelNumberLookupResult.NotFound

                val r = tv.own.owntv.player.resolveDirectTuneCandidate(
                    fallbackCandidates.map { it.id },
                    snapshotZapList.map { it.id }.toSet(),
                )?.let { id -> fallbackCandidates.first { it.id == id } }
                    ?: return@withContext ChannelNumberLookupResult.Ambiguous(fallbackCandidates.size)
                val customName = currentCustom.itemNames[CustomizeKeys.channel(r)]
                ChannelNumberLookupResult.Found(customName?.let { r.copy(name = it) } ?: r)
            }

            if (!tuneSelection.owns(tuneId)) return tv.own.owntv.player.DirectTuneResult.Cancelled
            tuneSelection.check(tuneId)
            // Dispatch the lookup outcome.
            val tuned = when (val lookup = resolved) {
                is ChannelNumberLookupResult.Found -> lookup.channel
                is ChannelNumberLookupResult.Ambiguous ->
                    return tv.own.owntv.player.DirectTuneResult.Ambiguous(number, lookup.matchCount)
                ChannelNumberLookupResult.NotFound ->
                    return tv.own.owntv.player.DirectTuneResult.NotFound(number)
            }

            // Verify context hasn't changed during lookup. If the playing channel or active source
            // set moved, the resolved channel is stale — return Cancelled and do nothing.
            if (_previewChannel.value?.id != currentChannel.id ||
                ctx.value.sourceIds != snapshotSourceIds
            ) return tv.own.owntv.player.DirectTuneResult.Cancelled

            // If the tuned channel is already playing, skip playback + rebuild to avoid a stream
            // restart. Still return Found so the HUD shows normal success feedback.
            if (tuned.id == currentChannel.id) {
                return tv.own.owntv.player.DirectTuneResult.Found(
                    tv.own.owntv.player.DirectTuneChannelInfo(
                        tuned.number, tuned.name, tuned.logoUrl, restarted = false,
                        channelId = tuned.id, sourceId = tuned.sourceId,
                    ),
                )
            }

            // Playback starts IMMEDIATELY — the rebuild that follows it is the zap list's business.
            if (liveOnExo.value) previewEngine.deferCurrentTune()
            zapList.directTune(currentChannel.id, tuned) { playChannel(it) }

            return tv.own.owntv.player.DirectTuneResult.Found(
                tv.own.owntv.player.DirectTuneChannelInfo(
                    tuned.number, tuned.name, tuned.logoUrl, restarted = true,
                    channelId = tuned.id, sourceId = tuned.sourceId,
                ),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "tuneByNumber($number) failed", e)
            return tv.own.owntv.player.DirectTuneResult.Failed(number)
        }
    }

    /** Leaf outcome of the IO database lookup inside [tuneByNumber]. */
    private sealed interface ChannelNumberLookupResult {
        data class Found(val channel: ChannelEntity) : ChannelNumberLookupResult
        data class Ambiguous(val matchCount: Int) : ChannelNumberLookupResult
        data object NotFound : ChannelNumberLookupResult
    }

    /** The bounded provider-order window around a channel, so CH+/- and the channel-list overlay work
     *  after a numeric tune jumped outside the original list (half before, half after), with
     *  hidden-channel/category filtering and custom names applied. Pure builder: it mutates nothing,
     *  so [LiveZapList] can discard a stale or cancelled result. */
    private suspend fun buildZapList(channel: ChannelEntity): List<ChannelEntity> = withContext(Dispatchers.IO) {
        val cust = custom.value
        val hiddenCats = hiddenCategoryIds.value
        val half = ZAP_WINDOW_HALF
        val afterRaw: List<ChannelEntity>
        val beforeRaw: List<ChannelEntity>
        val categoryId = channel.categoryId
        if (categoryId != null) {
            afterRaw = channelDao.channelsAfterCategory(categoryId, channel.sortOrder, channel.id, half)
            beforeRaw = channelDao.channelsBeforeCategory(categoryId, channel.sortOrder, channel.id, half)
        } else {
            afterRaw = channelDao.channelsAfterSource(channel.sourceId, channel.sortOrder, channel.id, half)
            beforeRaw = channelDao.channelsBeforeSource(channel.sourceId, channel.sortOrder, channel.id, half)
        }
        // beforeRaw is in reverse order; combine: before(reversed) + tuned + after
        val raw = beforeRaw.asReversed() + channel + afterRaw
        groupedChannels(raw
            .filter { isChannelVisible(it, cust, hiddenCats) }, cust)
            .map { ch -> cust.itemNames[CustomizeKeys.channel(ch)]?.let { ch.copy(name = it) } ?: ch }
    }

    /** "External player" is on for Live TV — the screen must NOT open the fullscreen in-app player
     *  (mounting it spins up an engine even though the channel went to the external app). */
    val externalPlayerOn: StateFlow<Boolean> = settings.externalPlayerLive
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Hand [channel] to an external app (VLC, MX Player). Used by the Live TV long-press menu, and by
     *  [playChannel] when Live TV's external-player default is on. Stalker channels store a portal
     *  cmd rather than a URL, so it's resolved first — an external app can't mint one. */
    private var externalLaunchJob: Job? = null
    private var externalLaunchRevision = 0L
    private var externalHandedOff = false

    private fun cancelExternalLaunch() {
        externalLaunchRevision++
        externalLaunchJob?.cancel()
        externalLaunchJob = null
        externalHandedOff = false
    }

    suspend fun restoreExternalChannelFocus(channelId: Long) {
        cancelExternalLaunch()
        fullscreenTuneRequested = false
        cancelChannelRecovery()
        liveTuner.stop()
        clearTimeshift()
        _playingChannel.value = null
        _previewArmed.value = false
        val channel = channelDao.getById(channelId)?.takeIf { isVisibleToActiveProfile(it) }
        fullscreenReturnChannel = channel
        _previewChannel.value = channel
    }

    fun playExternal(channel: ChannelEntity) {
        cancelExternalLaunch()
        val revision = externalLaunchRevision
        val profileId = ctx.value.profileId
        externalLaunchJob = viewModelScope.launch {
            fun ownsLaunch(): Boolean = revision == externalLaunchRevision &&
                profileId >= 0 && profileId == ctx.value.profileId && channel.sourceId in ctx.value.sourceIds
            liveTuner.stop()
            if (localSession != null) {
                liveTuner.stopExo()
                closeLocalTimeshift()
            }
            val pid = currentProfileId() ?: return@launch
            if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, channel.categoryId, profileDao, categoryDao)) return@launch
            val source = withContext(Dispatchers.IO) { sourceDao.getById(channel.sourceId) }
            val url = if (streamUrlResolver.needsResolve(source)) {
                withContext(Dispatchers.IO) {
                    runCatching { streamUrlResolver.resolve(source!!, channel.streamUrl) }
                        .onFailure { Log.w(TAG, "stalker resolve failed channelId=${channel.id}", it) }
                        .getOrNull()
                } ?: return@launch
            } else {
                channel.streamUrl
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!ownsLaunch()) return@launch
            val exoReleased = previewEngine.stopAndAwaitDrain()
            val mpvReleased = player.stopAndAwaitRelease()
            if (!exoReleased || !mpvReleased) {
                if (ownsLaunch()) android.widget.Toast.makeText(appContext, tv.own.owntv.R.string.playback_retirement_failed,
                    android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!ownsLaunch()) return@launch
            externalHandedOff = true
            val opened = externalPlayerLauncher.launch(
                url = url,
                title = channel.name,
                userAgent = source?.userAgent,
                httpHeaders = tv.own.owntv.core.network.StreamHeaders.forSource(source, channel.httpHeaders),
                returnChannelId = channel.id,
            )
            if (!opened) externalHandedOff = false
            if (opened && ownsLaunch()) {
                fullscreenReturnChannel = channel
                _previewChannel.value = channel
                _previewArmed.value = false
                recordLiveHistory(channel, profileId, immediate = true)
            }
        }
    }

    /** Go full-screen on [channel]. Cancels any pending direct-tune zap rebuild first, so normal
     *  navigation always wins over an in-flight rebuild. ExoPlayer is the **primary** live engine
     *  (instant for HLS, and it plays the channels mpv struggles to open): promote the running
     *  preview if it's already this channel, else (re)start ExoPlayer on it. We fall back to the
     *  full **mpv** player ONLY if ExoPlayer **errors** (a stream it can't open) — never just
     *  because it's still loading (clicking OK before the preview is ready used to drop to mpv and
     *  stick on a black screen for HLS). */
    fun ensurePlaying(channel: ChannelEntity, explicitVersion: Boolean = false, forceExo: Boolean = false) {
        tv.own.owntv.player.ZapTiming.shared.clear()
        startSelectedChannel(channel, explicitVersion, forceExo)
    }

    private fun startSelectedChannel(
        channel: ChannelEntity,
        explicitVersion: Boolean = false,
        forceExo: Boolean = false,
        returnFromArchive: Boolean = false,
    ) {
        val selection = LiveChannelSelection(channel.sourceId, channel.id, explicitVersion, forceExo)
        if (liveChannelSelection == selection && waitingForRecentChannel.value) return
        rememberLocalPosition()
        if (liveOnExo.value) previewEngine.deferCurrentTune()
        fullscreenTuneRequested = true
        cancelChannelRecovery()
        zapList.cancelPendingRebuild()
        // A deliberate pick supersedes a CH+/- step still waiting out its delay — otherwise the deferred
        // tune would land half a second later and drag the user off the channel they just chose.
        pendingZapTuneJob?.cancel()
        pendingZapTuneJob = null
        playChannel(channel, explicitVersion, forceExo, returnFromArchive = returnFromArchive)
    }

    private suspend fun getSource(sourceId: Long): tv.own.owntv.core.database.entity.SourceEntity? =
        sourceById[sourceId] ?: sourceDao.getById(sourceId)

    private val tuneSelection = TuneSelection()
    private data class LiveChannelSelection(
        val sourceId: Long,
        val channelId: Long,
        val explicitVersion: Boolean,
        val forceExo: Boolean,
    )
    private var liveChannelSelection: LiveChannelSelection? = null
    val catchupContext = combine(ctx, tuneSelection.revision) { c, generation -> Triple(c.profileId, generation, c.sourceIds) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Triple(ctx.value.profileId, tuneSelection.current, ctx.value.sourceIds))

    internal fun catchupOwner(ch: ChannelEntity): CatchupOwner =
        CatchupOwner(ctx.value.profileId, tuneSelection.current, ch.id, ch.sourceId)

    internal fun acceptsCatchup(owner: CatchupOwner): Boolean =
        owner.accepts(ctx.value.profileId, tuneSelection.current, ctx.value.sourceIds)

    private suspend fun checkCatchup(owner: CatchupOwner) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!acceptsCatchup(owner)) throw kotlinx.coroutines.CancellationException()
    }
    private var channelRecoveryJob: Job? = null
    private var recoveryFailedId: Long? = null
    private var tryingChannelVersions = false
    private val _failedLiveTuneId = MutableStateFlow<Long?>(null)
    val failedLiveTuneId: StateFlow<Long?> = _failedLiveTuneId.asStateFlow()
    fun ownsFailedLiveTune(choice: Long): Boolean =
        fullscreenTuneRequested && tuneSelection.owns(choice) && _failedLiveTuneId.value == choice

    fun cancelChannelRecovery() {
        backgroundMpvTune = null
        adjacentZapJob?.cancel()
        adjacentZapJob = null
        liveChannelSelection = null
        _startupExoSelection.value = null
        _localResumeChannel.value = null
        _failedLiveTuneId.value = null
        _alternativeVersionNotice.value = null
        tryingChannelVersions = false
        recoveryFailedId = null
        recoveryAttempts.cancel()
        tuneSelection.next()
        timeshift.cancelPendingLoad()
        replayEvidenceJob?.cancel()
        replayEvidenceJob = null
        pendingCatchupFailure = null
        _catchupFailure.value = null
        pendingZapTuneJob?.cancel()
        pendingZapTuneJob = null
        channelRecoveryJob?.cancel()
        channelRecoveryJob = null
        liveTuner.cancelTune()
    }

    private fun cancelOpeningJobs() = liveTuner.cancelOpening()

    private fun playChannel(
        requestedChannel: ChannelEntity,
        explicitVersion: Boolean = false,
        forceExo: Boolean = false,
        format: tv.own.owntv.core.settings.ChannelStreamFormat? = null,
        returnFromArchive: Boolean = false,
        skipInitial: Boolean = false,
        immediateFormatSwitch: Boolean = false,
    ) {
        if (skipInitial) exhaustedPlaybackVersions.add(requestedChannel.id)
        else exhaustedPlaybackVersions.clear()
        liveChannelSelection = LiveChannelSelection(requestedChannel.sourceId, requestedChannel.id, explicitVersion, forceExo)
        cancelExternalLaunch()
        _playingChannel.value = requestedChannel
        fullscreenTuneRequested = true
        val tuneId = tuneSelection.current
        val historyOwner = ctx.value.profileId
        _startupExoSelection.value = tuneId.takeIf { forceExo }
        channelRecoveryJob?.cancel()
        cancelOpeningJobs()
        engineLog("choice tuneId=$tuneId channelId=${requestedChannel.id} timeMs=${android.os.SystemClock.elapsedRealtime()}")
        channelRecoveryJob = liveTuner.launch {
            tuneSelection.check(tuneId)
            val original = channelDao.getById(requestedChannel.id) ?: return@launch reportUnavailable(tuneId)
            tuneSelection.check(tuneId)
            val policy = customize.observe(ctx.first { it.profileId >= 0 }.profileId, MediaType.LIVE).first()
            val manualFormat = (format ?: liveTuner.temporaryFormat(original))
                .takeUnless { settings.liveInitialFormat.first() == LiveInitialFormat.HLS_ONLY }
            val quickFormatReturn = liveTuner.quickFormatReturn(original) &&
                liveTuner.automaticFormatsEnabled(original, getSource(original.sourceId))
            val channel = if (!skipInitial && policy.prioritizeChannelVersions && !explicitVersion && manualFormat == null &&
                !quickFormatReturn && !liveTuner.hasReopenRetry(original))
                channelVersions(original).firstOrNull() ?: return@launch reportUnavailable(tuneId) else original
            tuneSelection.check(tuneId)
            if (!isVisibleToActiveProfile(channel)) return@launch reportUnavailable(tuneId)
            val retryAfterRefusal = liveTuner.hasReopenRetry(channel)
            _playingChannel.value = channel
            closeLocalTimeshift()
            tuneSelection.check(tuneId)
            if (!skipInitial && !returnFromArchive && manualFormat == null && !forceExo && !retryAfterRefusal && offerLocalCopy(channel)) return@launch
            val options = tv.own.owntv.features.settings.SimpleModePreferences.observe(appContext).first()
            tuneSelection.check(tuneId)
            if (!options.channelRecovery || (!forceExo && externalPlayerOn.value && channel.drmConfig == null)) {
                if (skipInitial) _failedLiveTuneId.value = tuneId
                else tuneChannel(channel, forceExo, historyOwner, format = manualFormat, returnFromArchive = returnFromArchive,
                    immediateFormatSwitch = immediateFormatSwitch)
                return@launch
            }
            val profile = ctx.first { it.profileId >= 0 }
            tuneSelection.check(tuneId)
            tryingChannelVersions = true
            var attemptChannel = channel
            val usesFormats = liveTuner.usesFormatTimeout(channel, getSource(channel.sourceId))
            tuneSelection.check(tuneId)
            try {
                val opened = tryChannelAlternatives(
                    initial = channel,
                    skipInitial = skipInitial,
                    usesEngineDeadline = { candidate ->
                        liveTuner.usesFormatTimeout(candidate, getSource(candidate.sourceId))
                    },
                    initialUsesEngineDeadline = retryAfterRefusal || usesFormats || manualFormat != null,
                    timeoutMs = tv.own.owntv.features.settings.RecoveryTimeout.milliseconds(options.recoveryTimeoutSeconds),
                    alternatives = {
                        // Same source only: do not cross accounts, regions or playlist permissions.
                        val rows = loadVersionGroup(channel, policy)
                        tuneSelection.check(tuneId)
                        val visible = filterVisibleChannels(rows, profile, policy)
                        val ordered = ChannelVersionPolicy.fallbackOrder(channel, visible, policy, explicitVersion)
                        distinctChannelFallbacks(channel, ordered) { repeated ->
                            try {
                                fallbackPlaybackKeys(repeated, profile.profileId, forceExo)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Keep alternatives when their playback settings could not be compared.
                                emptyMap()
                            }
                        }
                    },
                    attempt = { candidate ->
                        attemptChannel = candidate
                        if (ctx.value != profile || !isVisibleToActiveProfile(candidate)) {
                            throw kotlinx.coroutines.CancellationException()
                        }
                        tuneSelection.check(tuneId)
                        recoveryFailedId = null
                        _playingChannel.value = candidate
                        val ticket = recoveryAttempts.begin(tuneId, candidate.sourceId, candidate.id)
                        try {
                            awaitChannelAttempt(ticket,
                                start = {
                                    val started = tuneChannel(candidate, forceExo, historyOwner, allowReopenCooldown = !skipInitial && candidate.id == channel.id,
                                        format = manualFormat.takeIf { candidate.id == channel.id },
                                        immediateFormatSwitch = immediateFormatSwitch && candidate.id == channel.id,
                                        returnFromArchive = returnFromArchive && candidate.id == channel.id)
                                    tuneSelection.check(tuneId)
                                    if (!started) throw kotlinx.coroutines.CancellationException()
                                },
                                observeErrors = {
                                    liveTuner.liveOnExo.flatMapLatest { if (it) previewEngine.errorInfo else player.errorInfo }.collect { info ->
                                        val session = tv.own.owntv.player.PlaybackSessionDiagnostics.state.value
                                        if (session.channelId == candidate.id && session.sourceId == candidate.sourceId &&
                                            session.phase == tv.own.owntv.player.PlaybackSessionDiagnostics.Phase.OPENING) {
                                            tv.own.owntv.player.FailedChannelAttempts.observe(session.owner, info?.raw)
                                        }
                                    }
                                })
                        } finally { recoveryAttempts.clear(ticket) }
                    },
                    failed = {
                        tuneSelection.requireCurrent(tuneId)
                        exhaustedPlaybackVersions.add(attemptChannel.id)
                        if (recoveryFailedId != attemptChannel.id) tv.own.owntv.player.FailedChannelAttempts.record(attemptChannel.name,
                            if (liveTuner.liveOnExo.value) previewEngine.errorInfo.value?.raw else player.errorInfo.value?.raw)
                        cancelOpeningJobs()
                        previewEngine.stop()
                        player.stop()
                    },
                    switching = { tuneSelection.requireCurrent(tuneId) },
                    isBackingOff = {
                        previewEngine.providerBackOff.value != null
                    },
                    backoffRemainingMs = {
                        (previewEngine.providerBackOff.value?.secondsLeft ?: 0) * 1000L
                    },
                    shouldSkipAlternative = { candidate ->
                        val inBackOff = previewEngine.providerBackOff.value != null
                        candidate.id in exhaustedPlaybackVersions ||
                            inBackOff || tv.own.owntv.player.LiveStreamQuirks.isHostBackingOff(candidate.streamUrl)
                    },
                    isWaitingForHandover = { liveTuner.waitingForRecentChannel.value },
                    playbackRequested = { liveTuner.playbackRequested() },
                    awaitPlaybackRequest = {
                        liveTuner.liveOnExo.flatMapLatest { if (it) previewEngine.playbackRequested else player.playbackRequested }.first { it }
                    },
                    startupProgress = {
                        if (!tuneSelection.owns(tuneId)) null
                        else if (liveOnExo.value) previewEngine.startupProgress()
                        else player.startupProgress()
                    },
                )
                tuneSelection.check(tuneId)
                if (opened && (skipInitial || attemptChannel.id != channel.id)) {
                    _alternativeVersionNotice.value = tuneId
                    viewModelScope.launch {
                        kotlinx.coroutines.delay(2_000L)
                        _alternativeVersionNotice.compareAndSet(tuneId, null)
                    }
                }
                if (!opened && skipInitial && liveTuner.resumeLater(channel, tuneId)) {
                    _playingChannel.value = channel // a provider outage: ask for the same channel again
                } else if (!opened) {
                    _failedLiveTuneId.value = tuneId
                    android.widget.Toast.makeText(appContext, tv.own.owntv.R.string.channel_recovery_failed, android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                tuneSelection.check(tuneId)
                cancelOpeningJobs()
                _failedLiveTuneId.value = tuneId
                android.widget.Toast.makeText(appContext, tv.own.owntv.R.string.channel_recovery_failed, android.widget.Toast.LENGTH_LONG).show()
            } finally {
                if (tuneSelection.owns(tuneId)) tryingChannelVersions = false
            }
        }.also { job ->
            if (forceExo) job.invokeOnCompletion { _startupExoSelection.compareAndSet(tuneId, null) }
        }
    }

    /** The channel is gone, or hidden from this profile: leave the player instead of loading for ever. */
    private fun reportUnavailable(tuneId: Long) {
        if (!tuneSelection.owns(tuneId)) return
        _failedLiveTuneId.value = tuneId
        android.widget.Toast.makeText(appContext, tv.own.owntv.R.string.channel_recovery_failed, android.widget.Toast.LENGTH_LONG).show()
    }

    private suspend fun tuneChannel(
        channel: ChannelEntity,
        forceExo: Boolean,
        historyOwner: Long,
        allowReopenCooldown: Boolean = true,
        format: tv.own.owntv.core.settings.ChannelStreamFormat? = null,
        returnFromArchive: Boolean = false,
        immediateFormatSwitch: Boolean = false,
    ): Boolean {
        closeLocalTimeshift()
        val tuneId = tuneSelection.current
        tuneSelection.check(tuneId)
        val pid = currentProfileId() ?: return false
        tuneSelection.check(tuneId)
        if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, channel.categoryId, profileDao, categoryDao)) return false
        tuneSelection.check(tuneId)
        // Live TV set to play externally: hand the channel over instead of tuning an in-app engine.
        // History is still recorded, so the channel shows up in History/Recently watched either way.
        // #115 — a protected channel stays in-app whatever this setting says: no standard intent extra
        // carries a licence URL, so the external player would open it and fail immediately.
        if (format == null && !forceExo && externalPlayerOn.value && channel.drmConfig == null) { playExternal(channel); return false }
        _previewChannel.value = channel
        clearTimeshift() // normal live = not timeshifted
        _catchupActive.value = false // tuning live ends any archive playback the HUD was showing
        val source = getSource(channel.sourceId)
        tuneSelection.check(tuneId)
        if (format != null && !liveTuner.canSwitchFormat(channel, source)) return false
        liveTuner.start(channel, source, choiceId = tuneId, forceExo = forceExo,
            allowReopenCooldown = allowReopenCooldown, format = format, returnFromArchive = returnFromArchive,
            immediateFormatSwitch = immediateFormatSwitch)
        tuneSelection.check(tuneId)
        recordLiveHistory(channel, historyOwner.takeIf { it >= 0L } ?: pid)
        return true
    }

    /** Live engine routing decisions go to Logcat (unconditionally, so a release build can be diagnosed
     *  from `adb logcat -s LiveEngine`) and to [LiveDiagnosticsLog]'s ring buffer. A report of "this
     *  channel starts on mpv but plays fine on ExoPlayer" then carries the reason it was routed there.
     *  Channel names only — never a stream URL. */
    private fun engineLog(message: String) {
        android.util.Log.i(ENGINE_TAG, message)
        tv.own.owntv.player.LiveDiagnosticsLog.event("engine: $message")
    }

    fun toggleForceMpv() {
        if (waitingForRecentChannel.value) return
        val channel = _previewChannel.value ?: return
        if (_startupExoSelection.value != null && !liveOnExo.value) return
        if (_localTimeshift.value || _catchupActive.value || timeshift.isRewound || channel.drmConfig != null) return
        cancelChannelRecovery()
        liveTuner.toggleEngine(channel)
    }

    fun ensurePlayingById(channelId: Long) {
        val wasFullscreenRequested = fullscreenTuneRequested
        fullscreenTuneRequested = true
        cancelChannelRecovery()
        val tuneId = tuneSelection.current
        channelRecoveryJob = viewModelScope.launch {
            tuneSelection.check(tuneId)
            val channel = channelDao.getById(channelId)
            tuneSelection.check(tuneId)
            if (channel == null) { fullscreenTuneRequested = wasFullscreenRequested; return@launch }
            zapList.armFor(channel)
            channelRecoveryJob = null
            if (liveOnExo.value) previewEngine.deferCurrentTune()
            playChannel(channel)
        }
    }

    /** Open a channel by id, from a reminder or a remote shortcut; CH+/CH− then follow its own category.
     *  Returns false when the channel is gone or a newer tune took over during the lookup. */
    suspend fun ensurePlayingByIdAsync(
        channelId: Long,
        skipLocalResume: Boolean = false,
    ): Boolean {
        val wasFullscreenRequested = fullscreenTuneRequested
        fullscreenTuneRequested = true
        cancelChannelRecovery()
        val tuneId = tuneSelection.current
        val channel = channelDao.getById(channelId)
        if (!tuneSelection.owns(tuneId)) return false
        tuneSelection.check(tuneId)
        if (channel == null) { fullscreenTuneRequested = wasFullscreenRequested; return false }
        zapList.armFor(channel)
        if (skipLocalResume) {
            _localResumeChannel.value = null
            skipLocalResumeId = channel.id
        }
        ensurePlaying(channel)
        return true
    }

    private var historyJob: Job? = null

    /**
     * Record [channel] in the profile's watch history.
     *
     * Normally deferred by [HISTORY_DEBOUNCE_MS] and cancelled by the next tune, so zapping through a
     * category doesn't fill History with channels the user only passed over. [immediate] skips that
     * wait for entry points where the tune is unambiguously deliberate and no zapping follows — the
     * Guide's "Watch channel", and handing a channel to an external player (where the user leaves the
     * app immediately and the delayed write would have nothing to protect against anyway).
     */
    private fun recordLiveHistory(channel: ChannelEntity, owner: Long, immediate: Boolean = false) {
        if (owner < 0 || ctx.value.profileId != owner) return
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            val pid = liveHistoryOwner(owner, if (immediate) 0L else HISTORY_DEBOUNCE_MS, ::currentProfileId)
                ?: return@launch
            if (ctx.value.profileId != pid) return@launch
            Log.d(TAG, "ensurePlaying history profile=$pid channelId=${channel.id}")
            try {
                database.transaction {
                    if (ctx.value.profileId != pid) return@transaction
                    historyDao.clearType(pid, MediaType.LIVE)
                    historyDao.record(WatchHistoryEntity(profileId = pid, mediaType = MediaType.LIVE, itemId = channel.id))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (t: Exception) {
                Log.w(TAG, "ensurePlaying history record failed channelId=${channel.id} profile=$pid", t)
            }
        }
    }

    // ---- Catch-up from Live TV: pick a recent programme to replay from the archive (#proposal) ----

    /** Recent (already-aired) programmes for a catch-up channel, newest first — drives the Live TV
     *  catch-up picker. Bounded to the retained EPG and the channel's archive window. */
    suspend fun catchupProgrammes(ch: ChannelEntity): List<tv.own.owntv.core.database.entity.EpgProgrammeEntity> =
        epgReader.catchupProgrammes(ch, custom.value, settings.epgOffsetMinutes.first())

    /** Full description for a programme picked in the catch-up dialog. The list query drops it to stay
     *  under the CursorWindow limit, so the detail popup fetches it on demand (same as the Guide). */
    suspend fun programmeDescription(programmeId: Long): String? = epgReader.programmeDescription(programmeId)

    /** True while a catch-up **archive programme** is what's on screen, rather than the live stream.
     *  The HUD keys off this: an archive is VOD-style playback, so it must offer the mpv/ExoPlayer VOD
     *  engine toggle (which reloads the SAME archive URL at the same position) instead of Live TV's
     *  compatibility toggle — the latter re-tunes the live stream and drops you onto the current
     *  programme, which is exactly the bug this flag exists to prevent. Live rewind/timeshift is NOT
     *  catch-up: that one is still the live channel and keeps the live controls. */
    private val _catchupActive = MutableStateFlow(false)
    val catchupActive: StateFlow<Boolean> = _catchupActive.asStateFlow()

    /** Which player takes a catch-up archive — read by the UI so "Watch from start" can route itself. */
    val catchupPlayer: StateFlow<SettingsRepository.CatchupPlayer> = settings.catchupPlayer
        .stateIn(viewModelScope, SharingStarted.Eagerly, SettingsRepository.CatchupPlayer.INTERNAL)

    /**
     * No archive URL could be built for what the user just picked.
     *
     * Every one of these paths used to `return@launch` in silence, so pressing "Watch from start" or
     * "Go back to…" on a provider that cannot serve the archive did *nothing at all* — no picture, no
     * message, nothing to tell the difference between a broken app and a provider without a recording.
     * The Guide has said [EpgMatchSummary.CatchupUnavailable] all along; Live TV now says it too.
     */
    private val _catchupFailure = MutableStateFlow<CatchupFailurePrompt?>(null)
    internal val catchupFailure = _catchupFailure.asStateFlow()
    private var pendingCatchupFailure: CatchupFailurePrompt? = null
    private var replayEvidenceJob: Job? = null

    private fun observeReplayStart(owner: CatchupOwner, programme: tv.own.owntv.core.database.entity.EpgProgrammeEntity) {
        replayEvidenceJob?.cancel()
        val key = tv.own.owntv.features.epg.ReplayEvidenceStore.Key(
            owner.profileId, owner.sourceId, owner.channelId, programme.startMs, programme.stopMs,
        )
        replayEvidenceJob = viewModelScope.launch {
            var lastPosition = player.position.value
            var advancingSamples = 0
            // No probes or extra connections: observe only the programme explicitly opened by the user.
            repeat(80) {
                delay(600)
                if (!acceptsCatchup(owner) || !_catchupActive.value || playingCatchupProgramme != programme) return@launch
                if (player.error.value != null) {
                    tv.own.owntv.features.epg.sessionReplayEvidence.record(key, tv.own.owntv.features.epg.ReplayEvidenceStore.Outcome.ATTEMPT_FAILED)
                    return@launch
                }
                val position = player.position.value
                if (player.isPlaying.value && !player.buffering.value && position > lastPosition) advancingSamples++
                else advancingSamples = 0
                lastPosition = position
                if (advancingSamples >= 2) {
                    // Confirms an observed start, never availability or integrity of the whole programme.
                    tv.own.owntv.features.epg.sessionReplayEvidence.record(key, tv.own.owntv.features.epg.ReplayEvidenceStore.Outcome.STARTED)
                    return@launch
                }
            }
        }
    }


    internal fun dismissCatchupFailure() { _catchupFailure.value = null }

    private fun prepareCatchupFailure(ch: ChannelEntity, retry: (CatchupOwner) -> Unit) {
        val owner = catchupOwner(ch)
        pendingCatchupFailure = CatchupFailurePrompt(owner, ch.name,
            retry = { if (acceptsCatchup(owner)) retry(owner) },
            live = { if (acceptsCatchup(owner)) { clearTimeshift(); watchFullscreen(ch, emptyList()) } },
        )
    }

    private fun reportCatchupFailure() {
        val request = pendingCatchupFailure
        if (request != null && acceptsCatchup(request.owner)) _catchupFailure.value = request
    }

    /** Hand an archive programme to an external app (VLC, MX Player). No HUD, resume or engine toggle
     *  once it leaves, but external players cope with mid-GOP archive segments some providers serve. */
    fun playCatchupExternal(ch: ChannelEntity, programme: tv.own.owntv.core.database.entity.EpgProgrammeEntity, expected: CatchupOwner? = null) {
        if (expected != null && (!acceptsCatchup(expected) || expected.channelId != ch.id || expected.sourceId != ch.sourceId)) return
        cancelChannelRecovery()
        val owner = catchupOwner(ch)
        clearTimeshift()
        prepareCatchupFailure(ch) { playCatchupExternal(ch, programme, it) }
        liveTuner.launch {
            try {
                val pid = owner.profileId.takeIf { it >= 0 } ?: return@launch
                checkCatchup(owner)
                if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, ch.categoryId, profileDao, categoryDao)) return@launch
                checkCatchup(owner)
                if (localSession != null) { liveTuner.stopExo(); closeLocalTimeshift(); checkCatchup(owner) }
                if (!tv.own.owntv.core.epg.GuideHistoryPolicy.canAttemptCatchup(ch.catchup, programme.startMs, System.currentTimeMillis())) {
                    reportCatchupFailure()
                    return@launch
                }
                val url = archiveUrls.forProgramme(ch, programme) ?: run {
                    checkCatchup(owner)
                    reportCatchupFailure()
                    return@launch
                }
                checkCatchup(owner)
                Log.i(ENGINE_TAG, "catch-up external '${ch.name}' prog='${programme.title}'")
                val source = getSource(ch.sourceId)
                checkCatchup(owner)
                if (!releaseAndAwaitArchive(owner)) {
                    checkCatchup(owner)
                    reportCatchupFailure()
                    return@launch
                }
                checkCatchup(owner)
                if (externalPlayerLauncher.launch(url, ch.name, programme.title,
                        userAgent = source?.userAgent, httpHeaders = tv.own.owntv.core.network.StreamHeaders.forSource(source, ch.httpHeaders), returnChannelId = ch.id)) {
                    recordLiveHistory(ch, owner.profileId, immediate = true)
                } else reportCatchupFailure()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                checkCatchup(owner)
                reportCatchupFailure()
            }
        }
    }

    /** The archive programme on screen, for [continueAfterCatchup] to find the one after it. Null
     *  whenever the picture is not a fixed catch-up programme. */
    private var playingCatchupProgramme: tv.own.owntv.core.database.entity.EpgProgrammeEntity? = null

    /** How far into the archive on screen the viewer has got. Null when no archive is. */
    private var archiveTrail: ArchiveContinuation.Trail? = null
    private var archiveContinueJob: Job? = null
    private val _archiveSpan = MutableStateFlow<tv.own.owntv.player.ArchiveSpan?>(null)
    /** Where the request on screen sits in the programme being replayed; null when nothing is. */
    val archiveSpan: StateFlow<tv.own.owntv.player.ArchiveSpan?> = _archiveSpan.asStateFlow()
    /** The archive being carried on is one plain file, so its rest is asked for as one straight away. */
    private var archiveRaw = false

    /**
     * Replay a past programme from the channel's archive (seekable, like the Guide's "Watch from start").
     * [resume] is the viewer's answer when it was already given: carry on (true) or start over (false);
     * null asks, when there is a place to carry on from.
     */
    fun playCatchupProgramme(ch: ChannelEntity, programme: tv.own.owntv.core.database.entity.EpgProgrammeEntity, expected: CatchupOwner? = null, resume: Boolean? = null) {
        if (expected != null && (!acceptsCatchup(expected) || expected.channelId != ch.id || expected.sourceId != ch.sourceId)) return
        val owner = catchupOwner(ch)
        _replayPrompt.value = null
        archiveContinueJob?.cancel()
        archiveContinueJob = viewModelScope.launch {
            val leftAt = replayPositions.find(owner.profileId, ch.id, programme.startMs)
            checkCatchup(owner)
            if (leftAt == null || resume == false) openCatchup(ch, programme, owner)
            else if (resume == true) openCatchup(ch, programme, owner, ArchiveContinuation.Trail(leftAt), leftAt)
            else _replayPrompt.value = ReplayPrompt.Resume(ch.name, programme.title, leftAt - programme.startMs,
                resume = { if (acceptsCatchup(owner)) openCatchup(ch, programme, owner, ArchiveContinuation.Trail(leftAt), leftAt) },
                restart = { if (acceptsCatchup(owner)) openCatchup(ch, programme, owner) })
        }
    }

    private val replayPositions by lazy { tv.own.owntv.features.epg.ReplayPositionStore(appContext) }
    private var replayPositionJob: Job? = null
    private val _replayPrompt = MutableStateFlow<ReplayPrompt?>(null)
    /** A question about a replay waiting for the viewer: carry on or start over, or what to do at its end. */
    internal val replayPrompt: StateFlow<ReplayPrompt?> = _replayPrompt.asStateFlow()
    internal fun dismissReplayPrompt() { _replayPrompt.value = null }

    /** Remembers how far the programme on screen has got, for as long as it is the one on screen. */
    private fun followReplayPosition(owner: CatchupOwner, programme: tv.own.owntv.core.database.entity.EpgProgrammeEntity) {
        replayPositionJob?.cancel()
        replayPositionJob = viewModelScope.launch {
            while (true) {
                delay(REPLAY_POSITION_EVERY_MS)
                if (playingCatchupProgramme != programme || !acceptsCatchup(owner)) return@launch
                val at = timeshift.instantAt(player.position.value) ?: continue
                if (player.isPlaying.value && player.archiveShown)
                    replayPositions.record(owner.profileId, owner.channelId, programme.startMs, programme.stopMs, at)
            }
        }
    }

    /** The viewer asked not to roll into what follows the programme on screen. */
    private var stopsAfterProgramme = false
    fun stayWithProgramme() { stopsAfterProgramme = true }

    val autoPlayNextProgramme: StateFlow<Boolean> = settings.autoPlayNext.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** The programme before or after the one on screen, whichever that is by the replayed clock. */
    fun stepProgramme(forward: Boolean) {
        val ch = _previewChannel.value ?: return
        val playing = playingCatchupProgramme ?: return
        val at = timeshift.instantAt(player.position.value) ?: playing.startMs
        val owner = catchupOwner(ch)
        archiveContinueJob?.cancel()
        archiveContinueJob = viewModelScope.launch {
            suspend fun onAir(ms: Long) = epgReader.programmeAt(ch, ms, custom.value, settings.epgOffsetMinutes.first())
            // Its leading margin still belongs to the programme that was chosen.
            val showing = if (at < playing.stopMs) playing else onAir(at) ?: playing
            val target = onAir(if (forward) showing.stopMs else showing.startMs - 60_000L)
            checkCatchup(owner)
            when {
                forward && (target == null || target.startMs <= showing.startMs || target.startMs > System.currentTimeMillis()) -> goToLive()
                target == null || (!forward && target.startMs >= showing.startMs) -> Unit
                // Already inside its margin: opening it with the margin again would go backwards.
                forward && at >= target.startMs - tv.own.owntv.core.epg.ArchiveWindow.LEAD_MS -> openCatchup(ch, target, owner, resumeAtMs = maxOf(at, target.startMs))
                else -> openCatchup(ch, target, owner)
            }
        }
    }

    /** [trail] and [resumeAtMs] carry a replay on from where its archive stopped. */
    private fun openCatchup(
        ch: ChannelEntity, programme: tv.own.owntv.core.database.entity.EpgProgrammeEntity, expected: CatchupOwner?,
        trail: ArchiveContinuation.Trail? = null, resumeAtMs: Long? = null, raw: Boolean = false, startPaused: Boolean = false,
        quickSkip: Boolean = false,
    ) {
        if (expected != null && (!acceptsCatchup(expected) || expected.channelId != ch.id || expected.sourceId != ch.sourceId)) return
        cancelChannelRecovery()
        val owner = catchupOwner(ch)
        fullscreenTuneRequested = true
        // What is on screen stays until its replacement has an address: clearing it here took the
        // picture away from a programme that was still playing when the new one could not be opened.
        timeshift.cancelPendingLoad()
        archiveContinueJob?.cancel()
        if (trail == null) stopsAfterProgramme = false
        prepareCatchupFailure(ch) { openCatchup(ch, programme, it) }
        liveTuner.launch {
            try {
                val pid = owner.profileId.takeIf { it >= 0 } ?: return@launch
                checkCatchup(owner)
                if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(pid, ch.categoryId, profileDao, categoryDao)) return@launch
                checkCatchup(owner)
                if (localSession != null) { liveTuner.stopExo(); closeLocalTimeshift(); checkCatchup(owner) }
                if (!tv.own.owntv.core.epg.GuideHistoryPolicy.canAttemptCatchup(ch.catchup, programme.startMs, System.currentTimeMillis())) {
                    reportCatchupFailure()
                    return@launch
                }
                val archive = archiveUrls.resolveProgramme(ch, programme, resumeAtMs, raw) ?: run {
                    checkCatchup(owner)
                    reportCatchupFailure()
                    return@launch
                }
                val url = archive.url
                tv.own.owntv.player.LiveDiagnosticsLog.event(
                    "archive_clock sourceId=${ch.sourceId} zone=${archive.clockZoneId} correctionMin=${archive.requestCorrectionMinutes} requestMs=${archive.requestStartMs} displayMs=${archive.displayStartMs}")
                checkCatchup(owner)
                val source = withContext(Dispatchers.IO) { sourceDao.getById(ch.sourceId) }
                checkCatchup(owner)
                player.awaitPlaybackSettings()
                checkCatchup(owner)
                if (!releaseAndAwaitArchive(owner)) { reportCatchupFailure(); return@launch }
                _previewChannel.value = ch
                _playingChannel.value = ch
                zapList.armFor(ch)
                // The archive URL shape decides whether ExoPlayer can take it at all (progressive .ts vs
                // .m3u8 vs an extension-less panel endpoint), so log it redacted — it's the first thing
                // needed when the HUD's engine toggle can't get a catch-up programme playing.
                Log.i(ENGINE_TAG, "catch-up '${ch.name}' prog='${programme.title}' -> ${tv.own.owntv.core.network.HttpClient.redactUrl(url)}")
                _previewChannel.value = ch
                // isLive=false → seekable archive; isArchive → mid-GOP tolerant (hardware first, software rescue).
                closeLocalTimeshift()
                checkCatchup(owner)
                clearTimeshift()                 // a fixed programme replaces any live rewind in progress
                val seenUntil = trail?.takeIf { resumeAtMs != null }
                    ?.let { it.reachedMs - ARCHIVE_SEEN_AGAIN_MS - (archive.displayStartMs ?: programme.startMs) }?.coerceAtLeast(0) ?: 0L
                player.play(url, title = ch.name, subtitle = programme.title, logoUrl = ch.displayLogoUrl,
                    // Segments can be entered anywhere; a plain file has to skip what was seen as it arrives.
                    startPositionMs = if (raw) 0L else seenUntil,
                    isLive = false, isArchive = true, startPaused = startPaused || liveTuner.archiveStartPaused, userAgent = source?.userAgent,
                    httpHeaders = StreamHeaders.forSource(source, ch.httpHeaders),
                    contentKey = tv.own.owntv.core.player.catchupPinKey(ch), reconnectProvider = archive.reconnect,
                    manifestType = archive.manifestTypes[url], archiveAlternatives = archive.alternatives,
                    archiveManifestTypes = archive.manifestTypes, sourceId = ch.sourceId)
                _catchupActive.value = true
                playingCatchupProgramme = programme
                observeReplayStart(owner, programme)
                // The picture is this programme's own airtime, not the present — drive the "watching" clock
                // from its start, exactly as the rewind path does from the archive's start. The offset stays
                // null: a fixed programme is not the live rewind, so the HUD keeps its VOD chrome.
                val startsAt = archive.displayStartMs ?: programme.startMs
                timeshift.followArchiveFrom(startsAt)
                if (archive.reconnect == null) { // a portal's archive is one whole programme
                    archiveTrail = trail ?: ArchiveContinuation.Trail(startsAt)
                    val whole = tv.own.owntv.core.epg.ArchiveWindow.forProgramme(programme.startMs, programme.stopMs, System.currentTimeMillis())
                    _archiveSpan.value = tv.own.owntv.player.ArchiveSpan(startsAt - whole.first, whole.last - whole.first)
                }
                if (seenUntil > 0) player.skipSeenArchive(seenUntil, patient = !quickSkip)
                followReplayPosition(owner, programme)
                // Watching a programme from a channel's archive is watching that channel — the external
                // catch-up path above has always recorded it, and this one silently did not, so the channel
                // never reached History or Recently watched when catch-up played in-app.
                recordLiveHistory(ch, owner.profileId, immediate = true)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                checkCatchup(owner)
                clearTimeshift()
                reportCatchupFailure()
            }
        }
    }

    /**
     * The archive on screen stopped — cut by the provider, or played out. Ask for what follows, so a
     * replay goes on as if nothing had happened: the rest of the programme, then the next one, then
     * live. See [ArchiveContinuation]. False when what is playing is not an archive of this screen's.
     */
    private fun continueArchive(stop: OwnTVPlayer.ArchiveStop): Boolean {
        val ch = _previewChannel.value ?: return false
        val programme = playingCatchupProgramme // null while rewinding a channel
        val before = archiveTrail ?: return false
        if (_localTimeshift.value || _catchupActive.value != (programme != null)) return false
        val trail = before.stoppedAt(timeshift.instantAt(stop.positionMs))
            .let { if (stop.requested) it.copy(failures = 0) else it }
        archiveTrail = trail
        archiveRaw = stop.raw
        val owner = catchupOwner(ch)
        archiveContinueJob?.cancel()
        archiveContinueJob = viewModelScope.launch {
            try {
                delay(trail.failures * ARCHIVE_RETRY_DELAY_MS)
                checkCatchup(owner)
                val autoNext = settings.autoPlayNext.first() && !stopsAfterProgramme
                if (archiveTrail !== trail) return@launch // something else was picked meanwhile
                when (val next = ArchiveContinuation.decide(trail, programme?.stopMs, autoNext, System.currentTimeMillis())) {
                    ArchiveContinuation.Next.Live -> goToLive()
                    ArchiveContinuation.Next.Stop -> endReplay(ch, programme?.stopMs ?: trail.reachedMs)
                    ArchiveContinuation.Next.GiveUp ->
                        if (trail.started) player.failArchive() else { player.finishArchive(); reportCatchupFailure() }
                    is ArchiveContinuation.Next.Resume -> if (programme == null) {
                        timeshift.beginAtInstant(ch, next.atMs)
                    } else {
                        val showing = if (trail.reachedMs < programme.stopMs) programme
                            else epgReader.programmeAt(ch, trail.reachedMs, custom.value, settings.epgOffsetMinutes.first())
                        checkCatchup(owner)
                        if (archiveTrail !== trail) return@launch
                        if (showing == null) endReplay(ch, programme.stopMs) // the guide ends here
                        else openCatchup(ch, showing, owner, trail, next.atMs, stop.raw, stop.paused)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                checkCatchup(owner)
                player.failArchive()
            }
        }
        return true
    }

    /** Nothing follows by itself: say so, with what can be done, instead of leaving the last picture frozen. */
    private suspend fun endReplay(ch: ChannelEntity, endedMs: Long) {
        val next = epgReader.programmeAt(ch, endedMs, custom.value, settings.epgOffsetMinutes.first())
            ?.takeIf { it.startMs <= System.currentTimeMillis() }
        player.finishArchive()
        val owner = catchupOwner(ch)
        _replayPrompt.value = ReplayPrompt.Ended(ch.name, next?.title,
            next = { if (next != null && acceptsCatchup(owner)) openCatchup(ch, next, owner) },
            live = { if (acceptsCatchup(owner)) goToLive() })
    }

    /**
     * An archive request that failed before showing anything. The first one says the recording is not
     * there, which is said in those words, with the ways out; a later one is retried like any other stop.
     */
    private fun onArchiveError(failure: tv.own.owntv.player.PlaybackFailure) {
        val trail = archiveTrail ?: return
        if (_localTimeshift.value || failure == tv.own.owntv.player.PlaybackFailure.NoInternet || player.archiveShown) return
        if (!trail.started) {
            archiveContinueJob?.cancel()
            archiveTrail = null
            player.finishArchive()
            reportCatchupFailure()
        } else if (trail.failures < ArchiveContinuation.MAX_FAILURES) {
            player.awaitArchive()
            if (!continueArchive(OwnTVPlayer.ArchiveStop(0L, archiveRaw, requested = false, paused = false))) player.failArchive()
        }
    }

    /** Fast forward or rewind in a replay whose server only sends it from the start: ask for that moment. */
    private fun seekArchive(positionMs: Long, fromMs: Long): Boolean {
        val ch = _previewChannel.value ?: return false
        if (_localTimeshift.value) return false
        val programme = playingCatchupProgramme ?: return seekRewind(ch, positionMs, fromMs)
        if (_archiveSpan.value == null) return false
        val now = System.currentTimeMillis()
        val wanted = timeshift.instantAt(positionMs) ?: return false
        if (wanted >= now - ArchiveContinuation.LIVE_EDGE_MS) { goToLive(); return true }
        val whole = tv.own.owntv.core.epg.ArchiveWindow.forProgramme(programme.startMs, programme.stopMs, now)
        val target = wanted.coerceIn(whole.first, whole.last - 10_000)
        // Archives are asked for by the minute. A step forward that stays inside the minute on screen
        // would be answered from the start of that minute, which lies behind the viewer.
        if (!ArchiveContinuation.worthAsking(timeshift.instantAt(fromMs), wanted, target)) return false
        openCatchup(ch, programme, catchupOwner(ch), ArchiveContinuation.Trail(target, started = true), target,
            raw = true, startPaused = !player.playbackRequested.value, quickSkip = true)
        return true
    }

    /** The same for a channel being rewound: no programme to stay inside, only what the archive keeps. */
    private fun seekRewind(ch: ChannelEntity, positionMs: Long, fromMs: Long): Boolean {
        if (!timeshift.isRewound) return false
        val now = System.currentTimeMillis()
        val wanted = timeshift.instantAt(positionMs) ?: return false
        if (wanted >= now - tv.own.owntv.core.live.CatchupJumps.MIN_OFFSET_SEC * 1000L) { goToLive(); return true }
        val target = wanted.coerceAtLeast(now - timeshift.windowSec(ch) * 1000L + 60_000L)
        if (!ArchiveContinuation.worthAsking(timeshift.instantAt(fromMs), wanted, target)) return false
        archiveContinueJob?.cancel()
        archiveTrail = null
        jumpBackTo(target, catchupOwner(ch))
        return true
    }

    /**
     * A catch-up programme played to its end and auto-play is on ("Auto-play next" in Settings, the
     * same switch that carries a series from one episode to the next). Continue down the guide instead
     * of leaving the black screen a finished archive used to leave.
     *
     * The player raises [OwnTVPlayer.archiveEnded] because it cannot know what "next" is — that lives
     * in the guide. [CatchupContinue] decides between the next programme, the live stream and stopping;
     * everything here is the lookup.
     *
     * Only for portals, whose archives are whole programmes; every other source goes on through
     * [continueArchive].
     *
     * Guarded on [_catchupActive] rather than on the remembered programme: that flag is the app's one
     * answer to "is a fixed archive programme on screen", and it is already cleared by every path that
     * puts something else there — tuning live, a rewind, leaving full-screen.
     */
    private fun continueAfterCatchup() {
        if (!_catchupActive.value) return
        val ch = _previewChannel.value ?: return
        val ended = playingCatchupProgramme ?: return
        val owner = catchupOwner(ch)
        viewModelScope.launch {
            try {
                val next = epgReader.programmeAt(ch, ended.stopMs, custom.value, settings.epgOffsetMinutes.first())
                checkCatchup(owner)
                if (!_catchupActive.value || playingCatchupProgramme != ended) return@launch
                when (CatchupContinue.decide(next?.startMs, next?.stopMs, System.currentTimeMillis())) {
                    is CatchupContinue.Next.Programme -> next?.let { openCatchup(ch, it, null) }
                    CatchupContinue.Next.Live -> {
                        _catchupActive.value = false
                        ensurePlaying(ch)
                    }
                    CatchupContinue.Next.Stop -> Unit
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                checkCatchup(owner)
                if (_catchupActive.value && playingCatchupProgramme == ended) reportCatchupFailure()
            }
        }
    }

    // ---- Live rewind / timeshift: the view model's half ---------------------------------------------
    // The state machine is [LiveTimeshift] (declared near the top, beside the other extracted helpers).
    // What is left here is what only this view model can do: turn an offset into an archive URL and put
    // it on screen, and the HUD-facing wrappers that add the channel currently being previewed.

    /** How far behind live the picture is. Null at the live edge. */
    val timeshiftOffsetSec: StateFlow<Int?> = timeshift.offsetSec

    /** True when the channel on screen records an archive — the HUD then offers "Rewind" on live. */
    val canRewindLive: StateFlow<Boolean> =
        combine(_previewChannel, _localTimeshift) { ch, local -> local || ch?.catchup == true }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Settings → Live rewind step (default 30 s), read live so a change applies without a restart. */
    private val rewindStepSec: StateFlow<Int> = settings.liveRewindStepSec
        .stateIn(
            viewModelScope, SharingStarted.Eagerly,
            tv.own.owntv.core.settings.SeekSteps.DEFAULT_LIVE_REWIND_STEP_SEC,
        )

    /** One press of the archive rewind/forward buttons. */
    fun rewindLive() = scrubLive(rewindStepSec.value)
    fun forwardLive() = scrubLive(-rewindStepSec.value)

    // ---- "Go back to…" — aim at a point in the archive instead of nudging toward it ----------------
    // The rewind button moves 30 s a press, so three hours back is a held key and a crawling counter.
    // These jump straight there. Same archive machinery, just a bigger offset, so nothing about how a
    // stream is opened changes.

    /** Offsets offered for [ch], nearest first. Empty when the channel has no archive. */
    fun catchupJumpOptions(ch: ChannelEntity): List<Int> = timeshift.jumpOptions(ch)

    /** Offsets for the channel on screen — the player HUD's "Go back to…" list. */
    fun currentJumpOptions(): List<Int> = _previewChannel.value?.let { catchupJumpOptions(it) } ?: emptyList()

    /** Archive depth of [ch] / of the channel on screen, in seconds — the bound the exact-time picker
     *  clamps its day and HH:MM wheels to. */
    fun catchupWindowOf(ch: ChannelEntity): Int = if (!ch.catchup) 0 else timeshift.windowSec(ch)
    fun currentCatchupWindowSec(): Int = _previewChannel.value?.let { catchupWindowOf(it) } ?: 0

    /** Jump the channel already on screen to the exact selected wall-clock instant. */
    internal fun jumpBackTo(startMs: Long, expected: CatchupOwner) {
        val ch = _previewChannel.value ?: return
        if (!ch.catchup || !acceptsCatchup(expected) || expected.channelId != ch.id || expected.sourceId != ch.sourceId) return
        _catchupActive.value = false // a live rewind, not a fixed programme: the HUD keeps its live chrome
        cancelChannelRecovery()
        fullscreenTuneRequested = true
        clearTimeshift()
        prepareCatchupFailure(ch) { jumpBackTo(startMs, it) }
        timeshift.beginAtInstant(ch, startMs)
    }

    /** Open [ch] straight into its archive at [startMs], from the browse list — the
     *  channel is not playing yet, so this also arms CH+/CH− and records the watch, exactly as tuning
     *  it live would. Without that the channel-list overlay and zapping stay dead for the session. */
    internal fun playCatchupAt(ch: ChannelEntity, startMs: Long, expected: CatchupOwner) {
        if (!ch.catchup || !acceptsCatchup(expected) || expected.channelId != ch.id || expected.sourceId != ch.sourceId) return
        if (!isChannelVisible(ch, custom.value, hiddenCategoryIds.value, _selected.value, categoryVisibility.value.restricted)) return
        _catchupActive.value = false
        cancelChannelRecovery()
        fullscreenTuneRequested = true
        clearTimeshift()
        prepareCatchupFailure(ch) { playCatchupAt(ch, startMs, it) }
        timeshift.beginAtInstant(ch, startMs)
    }

    /** Move [deltaSec] further back (+) or toward live (−) into the archive (also drives the timeline
     *  scrubber). */
    fun scrubLive(deltaSec: Int) {
        if (_localTimeshift.value) { previewEngine.seekLiveBy(-deltaSec * 1000L); return }
        val ch = _previewChannel.value ?: return
        // With an archive already on screen the step is made inside it, as in a replay. Asking the
        // provider again for every press began each time on a whole minute: one press back went back
        // most of a minute, and one press forward went back to the start of the minute it was in.
        if (timeshift.isRewound && timeshift.instantAt(player.position.value) != null && player.archiveSeeksAddUp) {
            player.seekBy(-deltaSec * 1000L)
            return
        }
        val targetOffset = ((timeshift.offsetSec.value ?: 0) + deltaSec).coerceIn(0, timeshift.windowSec(ch))
        val targetMs = System.currentTimeMillis() - targetOffset * 1000L
        cancelChannelRecovery()
        fullscreenTuneRequested = true
        archiveContinueJob?.cancel()
        archiveTrail = null
        prepareCatchupFailure(ch) { jumpBackTo(targetMs, it) }
        timeshift.scrub(ch, deltaSec)
    }

    /** Drop every trace of a live rewind. Anything that puts the channel back on a real-time stream has
     *  to call this — see [LiveTimeshift.clear]. */
    private fun clearTimeshift() {
        replayEvidenceJob?.cancel()
        replayEvidenceJob = null
        timeshift.clear()
        archiveContinueJob?.cancel()
        replayPositionJob?.cancel()
        archiveTrail = null
        _archiveSpan.value = null
        _catchupActive.value = false
        playingCatchupProgramme = null
    }

    /** Jump back to the real-time live edge (back on the fast ExoPlayer engine). */
    fun goToLive() {
        if (_localCopyPlayback.value) { goLiveFromLocalCopy(); return }
        if (_localTimeshift.value) { previewEngine.seekToLiveEdge(); return }
        cancelChannelRecovery()
        clearTimeshift()
        _previewChannel.value?.let { startSelectedChannel(it, explicitVersion = true, returnFromArchive = true) }
    }

    /**
     * Turn one point in [ch]'s archive into a playing stream — the "URL out" half of [LiveTimeshift],
     * and the only part of a rewind that needs this view model's collaborators.
     *
     * Returns false when no archive URL can be built, or when the user reached the live edge while it
     * was being resolved.
     */
    private suspend fun releaseAndAwaitArchive(owner: CatchupOwner): Boolean {
        checkCatchup(owner)
        val released = liveTuner.releaseAndAwaitForArchive(_playingChannel.value)
        checkCatchup(owner)
        if (!released) android.widget.Toast.makeText(appContext, tv.own.owntv.R.string.playback_retirement_failed,
            android.widget.Toast.LENGTH_LONG).show()
        return released
    }

    private suspend fun loadArchiveStream(ch: ChannelEntity, startMs: Long, offsetSec: Int): Long? {
        val owner = pendingCatchupFailure?.owner ?: return null
        if (owner.channelId != ch.id || owner.sourceId != ch.sourceId) return null
        checkCatchup(owner)
        if (!tv.own.owntv.core.content.AdultCategoryClassifier.allows(owner.profileId, ch.categoryId, profileDao, categoryDao)) return null
        checkCatchup(owner)
        val tz = withContext(Dispatchers.IO) { settings.resolveCatchupTimeZone() }
        val (archive, source) = withContext(Dispatchers.IO) {
            val source = sourceDao.getById(ch.sourceId) ?: return@withContext null
            archiveUrls.resolveTimeshift(ch, source, startMs, offsetSec, tz, preferRaw = archiveTrail != null && archiveRaw)?.let { it to source }
        } ?: run {
            checkCatchup(owner)
            return null
        }
        val url = archive.url
        tv.own.owntv.player.LiveDiagnosticsLog.event(
            "archive_clock sourceId=${ch.sourceId} zone=${archive.clockZoneId} correctionMin=${archive.requestCorrectionMinutes} requestMs=${archive.requestStartMs} displayMs=${archive.displayStartMs}")
        checkCatchup(owner)
        if (timeshift.offsetSec.value == null) return null // user jumped back to live meanwhile
        // Keep the rewind instant semantic. The player HUD formats it with the current
        // localized context, so an in-session locale switch updates an already-visible subtitle.
        player.awaitPlaybackSettings()
        checkCatchup(owner)
        closeLocalTimeshift()
        checkCatchup(owner)
        if (!releaseAndAwaitArchive(owner)) return null
        _previewChannel.value = ch
        _playingChannel.value = ch
        zapList.armFor(ch)
        player.play(
            url = url,
            title = ch.name,
            logoUrl = ch.displayLogoUrl,
            isArchive = true,
            startPaused = liveTuner.archiveStartPaused,
            userAgent = source.userAgent,
            httpHeaders = StreamHeaders.forSource(source, ch.httpHeaders),
            rewindStartMs = archive.displayStartMs ?: startMs,
            contentKey = tv.own.owntv.core.player.catchupPinKey(ch),
            reconnectProvider = archive.reconnect,
            manifestType = archive.manifestTypes[url],
            archiveAlternatives = archive.alternatives,
            archiveManifestTypes = archive.manifestTypes,
            sourceId = ch.sourceId,
        )
        recordLiveHistory(ch, owner.profileId, immediate = true)
        val startsAt = archive.displayStartMs ?: startMs
        val carriedOn = archiveTrail
        if (archive.reconnect != null) archiveTrail = null
        else if (carriedOn == null) {
            archiveTrail = ArchiveContinuation.Trail(startsAt)
            // The archive begins on a whole minute and the moment asked for lies somewhere inside it.
            if (startMs - startsAt >= ARCHIVE_SEEN_AGAIN_MS) player.skipSeenArchive(startMs - startsAt, patient = false)
        }
        else player.skipSeenArchive(carriedOn.reachedMs - ARCHIVE_SEEN_AGAIN_MS - startsAt)
        return startsAt
    }

    fun toggleFavorite(channel: ChannelEntity) {
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            if (favoriteIds.value.contains(channel.id)) {
                userDataWriter.removeFavorite(pid, MediaType.LIVE, channel.id)
            } else {
                favoriteDao.add(FavoriteEntity(profileId = pid, mediaType = MediaType.LIVE, itemId = channel.id))
            }
        }
    }

    /** Moving focus in the list stops only the pane; a channel already opening full screen is not its to stop. */
    fun stopBrowsePreview() {
        if (!fullscreenTuneRequested && !liveOnExo.value) stopPreview()
    }

    /** The list left the screen: its pane must not carry on as sound without a picture, holding the
     *  provider's connection. The channel stays selected, so coming back finds it. A tune on its way to
     *  full screen is not the pane's. */
    fun stopPreviewOutsideList() {
        if (fullscreenTuneRequested) return
        disposeLocalTimeshift()
        cancelChannelRecovery()
        clearTimeshift()
        liveTuner.stop()
        _playingChannel.value = null
    }

    fun stopPreview() {
        disposeLocalTimeshift()
        cancelChannelRecovery()
        clearTimeshift()
        fullscreenTuneRequested = false
        liveTuner.stop()
        _previewChannel.value = null
        _playingChannel.value = null
    }

    init {
        viewModelScope.launch {
            ctx.map { c -> if (c.profileId < 0) null else c.profileId to c.sourceIds.toSet() }
                .filterNotNull().distinctUntilChanged().drop(1).collect {
                    liveTuner.clearFormatSelection()
                    cancelChannelRecovery()
                    disposeLocalTimeshift(retain = false)
                    clearTimeshift()
                }
        }
    }

    /**
     * The programme currently airing on each of [channels] (channel id → title), looked up in ONE batch
     * against the stored bulk guide — same query the Home "On Now" rail uses. This powers the small
     * "current programme" subtitle under each channel row in the Live list and the in-player channel
     * overlay. Only the stored guide is consulted (no per-channel short-EPG API calls): a channel with no
     * guide simply has no entry here, and the row shows no second line. Returns only channels that
     * actually have something airing right now.
     */
    suspend fun nowPlayingFor(channels: List<ChannelEntity>): Map<Long, String> =
        epgReader.nowPlayingFor(channels, custom.value, epgOffset.value)

    /**
     * Channel id → the programme airing now, shared by the list and player overlays.
     *
     * The bounded loader caches blanks only after a successful read finds no guide. Failed and
     * cancelled reads do not replace titles or suppress later attempts. Hide blanks from the UI.
     */
    val nowPlaying: StateFlow<Map<Long, String>> = _nowPlaying
        .map { titles -> titles.filterValues { it.isNotBlank() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Forget every resolved title — the guide data or the offset moved underneath them. */
    private fun clearNowPlaying() {
        nowPlayingTitles.clear()
    }

    /**
     * Fill in "now playing" for [loaded], querying **only what is missing**.
     *
     * The Live screen used to key a producer on the whole paging snapshot, so every appended page
     * re-asked for every channel already on screen, and a 60-second timer then repeated that for the
     * full set. Scrolled deep into a large category that is a dozen chunked queries a minute to learn
     * almost nothing new. The phone has always done it this way; this is the television adopting it.
     */
    fun ensureNowPlaying(loaded: List<ChannelEntity>, includeStale: Boolean = false) {
        nowPlayingTitles.ensure(loaded, includeStale)
    }

    /**
     * Re-read [loaded] because the programmes have turned over.
     *
     * Called on the **minute boundary** by the screen, not 60 seconds after it opened: a programme
     * changes on the minute, so a timer started from mount shows rows changing up to 59 seconds late
     * and at different instants from one another.
     */
    fun refreshNowPlaying(loaded: List<ChannelEntity>) {
        nowPlayingTitles.refresh(loaded)
    }

    private suspend fun currentProfileId(): Long? {
        val preferred = settings.activeProfileId.first()
        return if (preferred >= 0) profileDao.resolveExistingProfileId(preferred) else null
    }

    private fun pagingSource(key: LiveKey, c: Ctx, query: String, sort: SettingsRepository.SortMode, renamed: List<Long>): PagingSource<Int, ChannelEntity> =
        livePagingSource(
            key = key,
            profileId = c.profileId,
            sourceIds = c.sourceIds,
            query = query,
            sort = sort,
            channelDao = channelDao,
            customCategoryDao = customCategoryDao,
            contextKey = { folderContextKeys.value[it] },
            hasManualOrder = { it in orderedContexts.value },
            renamed = renamed,
        )

    fun enterMoveMode(channel: ChannelEntity, key: LiveKey) {
        if (_moveState.value != null) return
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            val contextKey = when (key) {
                is LiveKey.Folder -> folderContextKeys.value[key.id] ?: return@launch
                is LiveKey.Custom -> key.id
                LiveKey.Favorites -> ContentOrderEntity.FAV_CONTEXT
                LiveKey.All, LiveKey.Catchup -> ContentOrderEntity.ALL_CONTEXT
                else -> return@launch
            }
            val items = when (key) {
                is LiveKey.Folder -> channelDao.snapshotByCategoryManual(key.id, pid, contextKey, 5000)
                is LiveKey.Custom -> customCategoryDao.snapshotChannels(pid, key.id, ctx.value.sourceIds.ifEmpty { listOf(-1L) }, 5000)
                LiveKey.Favorites -> channelDao.snapshotFavoritesManual(pid, contextKey, ctx.value.sourceIds.ifEmpty { listOf(-1L) }, 5000)
                // Edit the complete order even from catch-up so channels outside that filter retain their positions.
                LiveKey.All, LiveKey.Catchup -> channelDao.snapshotAllManual(ctx.value.sourceIds.ifEmpty { listOf(-1L) }, pid, contextKey)
                LiveKey.History -> return@launch
            }
            val idx = items.indexOfFirst { it.id == channel.id }
            if (idx < 0) return@launch
            if (currentProfileId() != pid) return@launch
            if (_moveState.value != null) return@launch
            moveUndo = null
            _moveState.value = ChannelMoveState(items, idx, contextKey, pid)
            // Preview the custom order while editing; Cancel restores the previous sort.
            sortBeforeMove = sortMode.value
            settings.setSortLive(SettingsRepository.SortMode.CUSTOM)
        }
    }

    /** The sort active before entering the reorder session. */
    private var sortBeforeMove: SettingsRepository.SortMode? = null

    private var moveUndo: ChannelMoveState? = null

    fun moveUp() { val state = _moveState.value ?: return; moveTo(state.activeIndex - 1) }
    fun moveDown() { val state = _moveState.value ?: return; moveTo(state.activeIndex + 1) }

    fun moveTo(position: Int) {
        val state = _moveState.value ?: return
        if (state.saving) return
        if (position !in state.items.indices || position == state.activeIndex) return
        val items = moveOrderItem(state.items, state.activeIndex, position)
        moveUndo = state
        _moveState.value = state.copy(items = items, activeIndex = position)
    }

    fun undoMove() {
        val previous = moveUndo ?: return
        if (_moveState.value?.saving == true || _moveState.value?.profileId != previous.profileId) return
        _moveState.value = previous
        moveUndo = null
    }

    fun restoreProviderOrder() {
        val state = _moveState.value ?: return
        if (state.saving) return
        val selected = state.items[state.activeIndex].id
        val ordered = state.items.sortedWith(compareBy<ChannelEntity> { it.sourceId }.thenBy { it.sortOrder }.thenBy { it.name })
        moveUndo = state
        _moveState.value = state.copy(items = ordered, activeIndex = ordered.indexOfFirst { it.id == selected })
    }

    fun commitMove() {
        moveCommitter.commit(
            scope = viewModelScope,
            ownerValid = { currentProfileId() == it.profileId },
            persist = { draft ->
                contentOrderDao.replaceEditedContext(draft.profileId, MediaType.LIVE, draft.contextKey, draft.items.map { it.id })
            },
            onCommitted = {
                moveUndo = null
                sortBeforeMove = null // Keep CUSTOM only after the database commit.
            },
        )
    }

    fun cancelMove() {
        if (_moveState.value?.saving == true) return
        _moveState.value = null
        moveUndo = null
        // Cancel means nothing changed — including the sort Move switched away from.
        val previous = sortBeforeMove ?: return
        sortBeforeMove = null
        if (previous != SettingsRepository.SortMode.CUSTOM) {
            viewModelScope.launch { settings.setSortLive(previous) }
        }
    }

    fun removeFromCustomCategory(channel: ChannelEntity, key: LiveKey.Custom) {
        val owner = ctx.value
        if (owner.profileId < 0 || channel.sourceId !in owner.sourceIds) return
        viewModelScope.launch {
            if (ctx.value != owner || _selected.value != key) return@launch
            userDataWriter.removeCustomCategoryMember(owner.profileId, MediaType.LIVE, key.id, channel.id)
            val itemKey = CustomizeKeys.channel(channel)
            val current = customize.observe(owner.profileId, MediaType.LIVE).first()
            val stillAssigned = customCategoryDao.contextsOf(owner.profileId, MediaType.LIVE, channel.id).isNotEmpty()
            if (!stillAssigned) current.movedFromOrigin[itemKey]?.let { origin ->
                customize.setItemMovedFromOrigin(owner.profileId, MediaType.LIVE, itemKey, origin, moved = false)
            }
        }
    }

    fun removeFromHistory(channelId: Long) {
        viewModelScope.launch {
            val pid = currentProfileId() ?: return@launch
            userDataWriter.removeHistory(pid, MediaType.LIVE, channelId)
        }
    }

    private fun countFlow(key: LiveKey, c: Ctx, cs: CustState): Flow<Int> =
        if (key is LiveKey.Custom && key.id in cs.cust.hiddenCategories) flowOf(0)
        else if (key is LiveKey.Custom) customCategoryDao.countVisibleLiveMembers(
            c.profileId, key.id, c.sourceIds.ifEmpty { listOf(-1L) },
            cs.restrictedCats.toList().ifEmpty { listOf(-1L) },
            cs.cust.hiddenItems.keys.toList().ifEmpty { listOf("") },
        ) else liveCountFlow(key, c.profileId, c.sourceIds, cs.hiddenCats, channelDao, customCategoryDao)

    private companion object {
        const val ARCHIVE_RETRY_DELAY_MS = 2_000L
        const val ARCHIVE_SEEN_AGAIN_MS = 2_000L
        const val REPLAY_POSITION_EVERY_MS = 10_000L
        const val ENGINE_TAG = "LiveEngine"

        /** How long a channel must stay tuned before it counts as watched — see [recordLiveHistory]. */
        const val HISTORY_DEBOUNCE_MS = 5_000L
        /** Renamed channels one search can bring in; far more than anyone types a name for. */
        const val MAX_RENAMED_MATCHES = 400
        /** The preview pane's video ceiling on a 2 GB TV (T17). */
        const val PREVIEW_MAX_HEIGHT = 720
        const val TAG = "OwnTVHome"
        // In-player channel lists: one category is normally far smaller, but cap the uncategorized
        // → All Channels fallback so a huge playlist can't be pulled into memory on every tune.
        const val ZAP_LIST_LIMIT = 2_000

        /** Upper bound for the retained history rail, independent of zapping timing. */
        const val HISTORY_LIST_LIMIT = 30
        val defaultRail = listOf(
            LiveRailItem(LiveKey.Favorites, icon = OwnTVIcon.FAVORITE),
            LiveRailItem(LiveKey.History, icon = OwnTVIcon.HISTORY),
            LiveRailItem(LiveKey.All),
        )

        /** [defaultRail] with the Catch-up entry inserted before All when [hasCatchup]. */
        fun railWithCatchup(hasCatchup: Boolean): List<LiveRailItem> =
            if (!hasCatchup) defaultRail
            // CATCHUP (a TV with a replay loop), not EPG or a calendar: this rail is the guide-free
            // route, and a calendar next to Favorites/History would read as "schedule" — the one thing
            // it deliberately is not.
            else defaultRail.dropLast(1) + LiveRailItem(LiveKey.Catchup, icon = OwnTVIcon.CATCHUP) + defaultRail.last()
        const val ZAP_WINDOW_HALF = 300 // channels loaded on each side of the tuned channel for CH+/-
        /** Resolved "now playing" titles kept at once. Big enough for a large category plus the
         *  overlays that share the map, small enough that it cannot grow with the catalogue. */
        const val MAX_NOW_PLAYING = 2_000

    }
}
