package tv.own.owntv.features.shell

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import tv.own.owntv.core.R as CoreR

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

import tv.own.owntv.ui.components.FocusRequestGuard
import tv.own.owntv.ui.components.cancelPendingFocusOnInput
import tv.own.owntv.ui.components.requestBoundedFocus

import tv.own.owntv.core.ui.findActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import tv.own.owntv.core.epg.displayLogoUrl
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import tv.own.owntv.core.database.entity.ChannelEntity
import tv.own.owntv.core.launcher.LauncherDeepLink
import tv.own.owntv.core.nav.MainSection
import tv.own.owntv.core.launcher.LauncherIntegrationRepository
import tv.own.owntv.core.launcher.LauncherLaunch
import tv.own.owntv.features.downloads.DownloadsScreen
import tv.own.owntv.features.epg.EpgScreen
import tv.own.owntv.features.home.HomeScreen
import tv.own.owntv.features.home.HomeViewModel
import tv.own.owntv.features.live.LiveScreen
import tv.own.owntv.features.live.LiveViewModel
import tv.own.owntv.features.movies.MovieViewModel
import tv.own.owntv.features.search.SearchScreen
import tv.own.owntv.features.search.SearchViewModel
import tv.own.owntv.core.home.TrendingHomeItem
import tv.own.owntv.features.series.SeriesViewModel
import tv.own.owntv.core.settings.RemoteShortcutAction
import tv.own.owntv.core.settings.RemoteShortcutBindings
import tv.own.owntv.player.MiniPlayer
import tv.own.owntv.player.MpvVideoSurface
import tv.own.owntv.player.StreamEngine
import tv.own.owntv.player.OwnTVPlayer
import tv.own.owntv.player.PlayerHud
import tv.own.owntv.features.shell.components.AvatarPickerDialog
import tv.own.owntv.features.shell.components.CategoryRail
import tv.own.owntv.features.shell.components.ContentPane
import tv.own.owntv.features.shell.components.ExitDialog
import tv.own.owntv.features.shell.components.IncompleteRestoreDialog
import tv.own.owntv.features.shell.components.PlaylistPickerDialog
import tv.own.owntv.features.shell.components.PreviewPane
import tv.own.owntv.features.shell.components.RailCategory
import tv.own.owntv.features.shell.components.SettingsScreen
import tv.own.owntv.features.shell.components.Sidebar
import tv.own.owntv.features.shell.components.TopBar
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.ui.res.stringResource
import tv.own.owntv.core.database.dao.ChannelDao
import tv.own.owntv.core.database.dao.ProfileDao
import tv.own.owntv.player.alignment
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.ui.components.LocalRemoteShortcuts
import tv.own.owntv.ui.components.RemoteShortcutEnvironment
import tv.own.owntv.ui.theme.Dimens
import tv.own.owntv.core.theme.GlassSurface
import tv.own.owntv.ui.theme.LocalContentScrolled
import tv.own.owntv.ui.theme.LocalGlass
import tv.own.owntv.ui.theme.OwnTVTheme
import tv.own.owntv.core.theme.ThemeMode
import tv.own.owntv.core.live.LiveKey

/** Which layer currently holds focus (drives Back navigation). */
private enum class ShellLayer { SIDEBAR, RAIL, CONTENT }

/** Player presentation: hidden, fullscreen, docked mini-player, or audio-only now-playing bar. */
private enum class PlayerMode { NONE, FULLSCREEN, MINI, AUDIO }

/**
 * The MD3 shell: a fixed navigation panel (Layer 1) plus the active destination. Settings is a
 * single-pane sectioned screen; browse sections keep the Folder Rail → Content → Preview layout.
 */
@Composable
fun OwnTVShell(
    selectedSection: MainSection,
    visibleSections: Set<MainSection>,
    onSelectSection: (MainSection) -> Unit,
    themeMode: ThemeMode,
    uiZoomPercent: Int,
    onSetZoom: (Int) -> Unit,
    fontCustomization: tv.own.owntv.core.theme.FontCustomization,
    onSetFontCustomization: (tv.own.owntv.core.theme.FontCustomization) -> Unit,
    avatarId: Int,
    onSetAvatar: (Int) -> Unit,
    // The active profile's own picture, and the two things that can be done to it. Blank = none.
    avatarPath: String = "",
    onSetCustomAvatar: (java.io.File) -> Unit = {},
    onClearCustomAvatar: () -> Unit = {},
    profileName: String,
    sourceSummary: String?,
    playlists: List<tv.own.owntv.core.database.entity.SourceEntity> = emptyList(),
    activePlaylistId: Long = -1L,
    onSelectPlaylist: (Long) -> Unit = {},
    activeProfileId: Long?,
    pendingDeepLink: LauncherDeepLink?,
    deepLinkRevision: Long = 0L,
    onDeepLinkConsumed: () -> Unit,
    isOffline: Boolean = false,
    onExitApp: () -> Unit,
    onSwitchProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val simpleContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val simpleFlow = remember(simpleContext) { tv.own.owntv.features.settings.SimpleModePreferences.observe(simpleContext) }
    val simpleOptions by simpleFlow.collectAsStateWithLifecycle(initialValue = null)
    // Do not flash the normal shell before the persisted options arrive.
    val simple = simpleOptions ?: return

    val sidebarHidden = (simple.hideSidebar && selectedSection == MainSection.LIVE_TV)
    val channelsOnly = simple.hideCategories && simple.hideSidebar && selectedSection == MainSection.LIVE_TV
    val colors = OwnTVTheme.colors
    val noSourceLabel = stringResource(CoreR.string.shell_no_source)
    val subtitleLoadFailed = stringResource(CoreR.string.content_subtitle_load_failed)
    val railSelection = remember { mutableStateMapOf<MainSection, Int>() }
    val selectedRail = railSelection[selectedSection] ?: 0
    val categories = remember(selectedSection) { railCategoriesFor(selectedSection) }
    // Each destination reports whether content has passed the 8 dp threshold. Keying this state to
    // the section prevents a scrolled screen from leaving the next destination's chrome condensed.
    var contentScrolled by remember(selectedSection) { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val sidebarFocus = remember { FocusRequester() }
    val homeFirstRowFocus = remember { FocusRequester() }
    var focusedLayer by remember { mutableStateOf(ShellLayer.SIDEBAR) }
    var showSimpleMenu by remember { mutableStateOf(false) }
    var showExit by remember { mutableStateOf(false) }
    var showAvatarPicker by remember { mutableStateOf(false) }
    var showAvatarChooser by remember { mutableStateOf(false) }
    var showAvatarFilePicker by remember { mutableStateOf(false) }
    var showAvatarRemote by remember { mutableStateOf(false) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    // These three describe a running session. A process Android closed in the background left none behind,
    // so the next one must start afresh and open the startup channel.
    var playerMode by rememberSaveable(saver = sameProcessSaver(PlayerMode.NONE, PlayerMode::name, PlayerMode::valueOf)) {
        mutableStateOf(PlayerMode.NONE)
    }
    // Deep-link: the Guide's "Add EPG" button switches to Settings and opens EPG Sources → add.
    var openEpgAdd by remember { mutableStateOf(false) }
    // One-shot: set when leaving the player so the returning browse screen re-focuses the item you played.
    var restoreFocus by remember { mutableStateOf(false) }
    var startupBrowseHandled by rememberSaveable(saver = sameProcessSaver(false, Boolean::toString, String::toBooleanStrict)) {
        mutableStateOf(false)
    }
    var startupFocusRevision by remember { mutableStateOf<Long?>(null) }
    val liveFocusPending = restoreFocus || startupFocusRevision != null
    var restoreTrendingSearchFocus by remember { mutableStateOf(false) }
    var trendingSearchActive by remember { mutableStateOf(false) }
    val player = koinInject<OwnTVPlayer>()
    // Docked mini-player size (% of screen width) + position, configurable in Settings and from the
    // mini-player's own controls. Read straight from settings so both entry points stay in sync.
    val settingsRepo = koinInject<tv.own.owntv.core.settings.SettingsRepository>()
    val remoteShortcutsEnabled by settingsRepo.chNavEnabled.collectAsStateWithLifecycle(initialValue = true)
    val remoteShortcutBindings by settingsRepo.remoteShortcutBindings.collectAsStateWithLifecycle(
        initialValue = RemoteShortcutBindings.defaults,
    )
    val miniSizePct by settingsRepo.miniPlayerSizePct.collectAsStateWithLifecycle(initialValue = tv.own.owntv.core.player.MiniPlayerSize.DEFAULT)
    val miniPosName by settingsRepo.miniPlayerPosition.collectAsStateWithLifecycle(initialValue = tv.own.owntv.core.player.MiniPlayerPosition.DEFAULT.name)
    val miniPos = tv.own.owntv.core.player.MiniPlayerPosition.fromName(miniPosName)
    // §8 "Reaching the mini player" — the mini window floats above the content panel, so D-pad focus
    // search has no spatial path into it from most screens. These are the three deliberate ways in:
    // the rail's Now Playing item, long-press Back, and the media keys.
    val miniEntryFocus = remember { FocusRequester() }
    val audioEntryFocus = remember { FocusRequester() }
    // The browse UI is one focus group with a restorer, so handing focus back to it after the mini
    // player returns to the exact control the user left rather than to the top of the screen.
    val shellContentFocus = remember { FocusRequester() }
    val shellFocusGuard = remember { FocusRequestGuard() }
    var shellFocusRequest by remember { mutableStateOf<Triple<Long, FocusRequester, Long>?>(null) }
    val requestShellFocus: (FocusRequester) -> Unit = { target ->
        shellFocusRequest = Triple((shellFocusRequest?.first ?: 0L) + 1L, target, shellFocusGuard.revision)
    }
    LaunchedEffect(shellFocusRequest) {
        shellFocusRequest?.let { it.second.requestBoundedFocus(shellFocusGuard, it.third) }
    }

    var miniHasFocus by remember { mutableStateOf(false) }
    val subtitleController = koinInject<tv.own.owntv.core.subtitles.SubtitleController>()
    val subtitleContext by subtitleController.current.collectAsStateWithLifecycle()
    // Local subtitle-file picker (plan §7) — the same TV-safe in-app browser local M3U import uses.
    var showLocalSubPicker by remember { mutableStateOf(false) }
    val localSubToast = tv.own.owntv.ui.components.rememberInAppToast()
    // Metadata allowance: tell the user ONCE per app start that their daily share of the shared
    // metadata service is gone, rather than letting posters and plots quietly stop appearing. Lives in
    // the shell because it can happen on any screen, and the shell is the one toast that is always
    // composed. `remember` (not rememberSaveable) is the once-per-launch scope we want.
    val metadataBudget = koinInject<tv.own.owntv.core.metadata.MetadataBudget>()
    val budgetRefusedAt by metadataBudget.refusedAt.collectAsStateWithLifecycle()
    var budgetNoticeShown by remember { mutableStateOf(false) }
    val budgetNotice = androidx.compose.ui.res.stringResource(CoreR.string.settings_metadata_limit_reached)
    LaunchedEffect(budgetRefusedAt) {
        if (budgetRefusedAt > 0L && !budgetNoticeShown) {
            budgetNoticeShown = true
            localSubToast.show(budgetNotice)
        }
    }
    val mpvEngine = remember(player) { tv.own.owntv.player.MpvPlaybackEngine(player) }
    // Audio focus + MediaSession (F27). This is the only place that knows which engine currently owns
    // the speaker, so it hands that engine over and takes it back when the player closes.
    val playbackSession = koinInject<tv.own.owntv.player.PlaybackSession>()
    val launcherIntegrationRepository = koinInject<LauncherIntegrationRepository>()
    val homeVm = org.koin.androidx.compose.koinViewModel<HomeViewModel>()
    val movieHolder = tv.own.owntv.ui.components.rememberLazyShellViewModel<MovieViewModel>()
    val seriesHolder = tv.own.owntv.ui.components.rememberLazyShellViewModel<SeriesViewModel>()
    val movieVm by movieHolder
    val seriesVm by seriesHolder
    val searchVm by tv.own.owntv.ui.components.rememberLazyShellViewModel<SearchViewModel>()
    // Same activity-scoped instances the Live/Guide screens use — lets the fullscreen HUD zap channels
    // up/down (CH+/CH-). Guide tunes start through LiveViewModel too (they set zapSource = LIVE_TV), so
    // there is exactly ONE zap path: liveVm's. The Guide keeps its own EpgViewModel only for the grid.
    val liveVm = org.koin.androidx.compose.koinViewModel<LiveViewModel>()
    val hostActivity = androidx.compose.ui.platform.LocalContext.current.findActivity()
    DisposableEffect(liveVm, hostActivity) {
        onDispose {
            // Profile/navigation teardown still cancels recovery; Activity recreation preserves it.
            if (hostActivity?.isChangingConfigurations != true) liveVm.cancelChannelRecovery()
        }
    }
    val epgVm = org.koin.androidx.compose.koinViewModel<tv.own.owntv.features.epg.EpgViewModel>()
    val guideLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var shellLifecycleState by remember(guideLifecycle) { mutableStateOf(guideLifecycle.currentState) }
    var startupForegroundEpoch by remember { mutableIntStateOf(0) }
    DisposableEffect(guideLifecycle) {
        var backgrounded = false
        shellLifecycleState = guideLifecycle.currentState
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            shellLifecycleState = event.targetState
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && hostActivity?.isChangingConfigurations != true) {
                backgrounded = true
                epgVm.onBackground()
            }
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START && backgrounded) {
                backgrounded = false
                startupForegroundEpoch++
            }
        }
        guideLifecycle.addObserver(observer)
        onDispose { guideLifecycle.removeObserver(observer) }
    }
    val guideVisible = selectedSection == MainSection.EPG && playerMode != PlayerMode.FULLSCREEN
    DisposableEffect(epgVm, guideLifecycle, guideVisible) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            epgVm.setGuideActive(guideVisible && guideLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
        }
        guideLifecycle.addObserver(observer)
        epgVm.setGuideActive(guideVisible && guideLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
        onDispose {
            guideLifecycle.removeObserver(observer)
            epgVm.setGuideActive(false)
        }
    }
    val liveCanZap by liveVm.canZap.collectAsStateWithLifecycle()
    // Full-screen is running on the ExoPlayer engine (a promoted Live preview) rather than mpv.
    val liveVideoEngine by liveVm.liveVideoEngine.collectAsStateWithLifecycle()
    val waitingForRecentChannel by liveVm.waitingForRecentChannel.collectAsStateWithLifecycle()
    val liveOnExo = liveVideoEngine == StreamEngine.EXOPLAYER
    // A catch-up archive programme is playing (Guide "Watch from start" or the Live TV catch-up picker)
    // rather than the live stream — the HUD swaps live-only controls for the VOD ones.
    val catchupActive by liveVm.catchupActive.collectAsStateWithLifecycle()
    val catchupContext by liveVm.catchupContext.collectAsStateWithLifecycle()
    val catchupFailure by liveVm.catchupFailure.collectAsStateWithLifecycle()
    LaunchedEffect(catchupContext) {
        if (catchupFailure?.let { !liveVm.acceptsCatchup(it.owner) } == true) liveVm.dismissCatchupFailure()
    }
    // Auto frame rate: only ever applied to the FULL-SCREEN surface (never the mini-player or the
    // in-pane Live preview) — see FrameRateController.
    val autoFrameRate by settingsRepo.autoFrameRate.collectAsStateWithLifecycle(initialValue = false)
    val afrMatchResolution by settingsRepo.afrMatchResolution.collectAsStateWithLifecycle(initialValue = false)
    val afrPauseSecs by settingsRepo.afrPauseSecs.collectAsStateWithLifecycle(initialValue = 0)
    // ...and the one-time suggestion to turn it on, for the 25-fps-on-60-Hz judder the direct render path
    // cannot fix by itself (F13). `true` until the flag is read, so it can never flash on first frame.
    val afrPrompted by settingsRepo.autoFrameRatePrompted.collectAsStateWithLifecycle(initialValue = true)
    // Direct tune (type a channel number on the remote). Settings → Video Player → Live TV; default on.
    val directTuneEnabled by settingsRepo.directTune.collectAsStateWithLifecycle(initialValue = true)
    // Live rewind / timeshift: whether the live channel supports catch-up, and how far behind live we are.
    val localTimeshift by liveVm.localTimeshift.collectAsStateWithLifecycle()
    val localCopyPlayback by liveVm.localCopyPlayback.collectAsStateWithLifecycle()
    val localResumeChannel by liveVm.localResumeChannel.collectAsStateWithLifecycle()
    localResumeChannel?.let { channel ->
        tv.own.owntv.ui.components.TimeshiftResumeDialog(channel.name,
            onResume = { liveVm.resumeLocalCopy() },
            onLive = { liveVm.goLiveFromLocalCopy() },
            onDismiss = { liveVm.goLiveFromLocalCopy() })
    }
    val canRewindLive by liveVm.canRewindLive.collectAsStateWithLifecycle()
    // The offset itself ticks once a second while an archive plays. Held as State and deliberately NOT
    // read here — reading it in the shell's own scope invalidated the whole shell body every second.
    // It is handed to the HUD as a lambda, so only the HUD reads the ticking value; the shell needs
    // just the on/off fact, which changes when the user enters or leaves the rewind and no oftener.
    val timeshiftOffsetState = liveVm.timeshiftOffsetSec.collectAsStateWithLifecycle()
    val watchingWallState = liveVm.watchingWallMs.collectAsStateWithLifecycle()
    val archiveSpan by liveVm.archiveSpan.collectAsStateWithLifecycle()
    // No history query for a timeline that is not being displayed.
    val timelineProgrammes = if (playerMode == PlayerMode.FULLSCREEN && canRewindLive && !localTimeshift) {
        val programmes by liveVm.timelineProgrammes.collectAsStateWithLifecycle()
        programmes
    } else emptyList()
    val timeshifted by remember(liveVm) {
        liveVm.timeshiftOffsetSec.map { it != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(false)
    // Which section armed the current fullscreen stream — picks whose channel list CH+/CH- step through.
    var zapSource by rememberSaveable(
        saver = sameProcessSaver<MainSection?>(null, { it?.name.orEmpty() }, { name -> MainSection.entries.firstOrNull { it.name == name } }),
    ) { mutableStateOf<MainSection?>(null) }
    val playingChannel by liveVm.playingChannel.collectAsStateWithLifecycle()
    val usesLiveRenderer = zapSource == MainSection.LIVE_TV && !catchupActive &&
        (!timeshifted || localTimeshift)
    val liveRendererPending = usesLiveRenderer && (liveVideoEngine == null || waitingForRecentChannel ||
        playingChannel?.let(liveVm::hasReopenRetry) == true)
    // In-player channel-list overlay (Left while controls hidden, live only).
    var showChannelList by remember { mutableStateOf(false) }
    var showMiniGuide by remember { mutableStateOf(false) }
    // In-player watch-history list (Right while controls hidden, live only).
    var showHistoryList by remember { mutableStateOf(false) }
    val recordWatchingEnabled by settingsRepo.recordWhatImWatching.collectAsStateWithLifecycle(false)
    val sessionEngine = when {
        playerMode == PlayerMode.NONE || liveRendererPending -> null
        liveOnExo -> liveVm.previewEngine
        else -> mpvEngine
    }
    DisposableEffect(playbackSession, sessionEngine, guideLifecycle) {
        val owner = Any()
        fun availableEngine() = sessionEngine?.takeUnless {
            it is tv.own.owntv.player.LivePreviewEngine && it.isDisposed
        }
        playbackSession.attachOwned(owner, if (guideLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) availableEngine() else null)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> playbackSession.suspendOwned(owner)
                androidx.lifecycle.Lifecycle.Event.ON_START -> playbackSession.resumeOwned(owner, availableEngine())
                else -> Unit
            }
        }
        guideLifecycle.addObserver(observer)
        onDispose {
            guideLifecycle.removeObserver(observer)
            playbackSession.detachOwned(owner)
        }
    }
    val zapChannels by liveVm.zapChannels.collectAsStateWithLifecycle()
    val zapListTitle by liveVm.zapListTitle.collectAsStateWithLifecycle()
    val zapListKey by liveVm.zapListKey.collectAsStateWithLifecycle()
    // Favorites and History have no provider name to show — their labels are UI strings, so the overlay
    // used to head both of them "All channels".
    val zapOverlayTitle = zapListTitle ?: when (zapListKey) {
        LiveKey.Favorites -> stringResource(CoreR.string.content_category_favorites)
        LiveKey.History -> stringResource(CoreR.string.content_category_history)
        LiveKey.Catchup -> stringResource(CoreR.string.content_catchup)
        else -> stringResource(CoreR.string.content_category_all_channels)
    }
    val showCategoryBrowser by liveVm.showCategoryBrowser.collectAsStateWithLifecycle()
    val browserCategories by liveVm.browserCategories.collectAsStateWithLifecycle()
    val quickListCurrentId = remember(zapChannels, playingChannel) {
        playingChannel?.let { playing ->
            zapChannels.firstOrNull { liveVm.matchesChannelRow(it, playing) }?.id ?: playing.id
        }
    }
    // Whichever engine is on the speaker right now — what the rail item pictures, what the media
    // keys act on while docked, and what confirms live-edge playback for reminder auto-consumption.
    val dockedEngine = if (liveOnExo) liveVm.previewEngine else mpvEngine
    val dockedPlaying by dockedEngine.isPlaying.collectAsStateWithLifecycle()
    val scheduledReminders by epgVm.reminders.collectAsStateWithLifecycle()
    val reminderClockMs by produceState(
        initialValue = System.currentTimeMillis(),
        guideLifecycle,
        scheduledReminders.isNotEmpty(),
    ) {
        if (scheduledReminders.isEmpty()) return@produceState
        guideLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                kotlinx.coroutines.delay(5_000L)
            }
        }
    }
    val popupOwners by tv.own.owntv.ui.components.popupPresence.active.collectAsStateWithLifecycle()
    val incompleteRestore by settingsRepo.restoreInProgress.collectAsStateWithLifecycle(initialValue = null)
    var restoreNoticeDismissed by remember { mutableStateOf(false) }
    val reminderOverlaysClear = popupOwners.isEmpty() &&
        !showExit && !showAvatarPicker && !showAvatarChooser && !showAvatarFilePicker &&
        !showAvatarRemote && !showPlaylistPicker && !showSimpleMenu && !showMiniGuide && !showChannelList &&
        !showHistoryList && !showCategoryBrowser && !showLocalSubPicker && localResumeChannel == null &&
        catchupFailure == null && (incompleteRestore == null || restoreNoticeDismissed)
    val reminderCanShow = tv.own.owntv.features.epg.ProgrammeReminderStore.canShowReminderDialog(
        lifecycleState = shellLifecycleState,
        overlaysClear = reminderOverlaysClear,
    )
    val protectedPlaybackForReminder = tv.own.owntv.features.epg.ProgrammeReminderStore.shouldProtectCurrentPlayback(
        playerOpen = playerMode != PlayerMode.NONE,
        zapSource = zapSource,
        catchupActive = catchupActive,
        localCopyPlayback = localCopyPlayback,
        timeshifted = timeshifted,
    )
    val activeLiveEdgeChannelId = tv.own.owntv.features.epg.ProgrammeReminderStore.resolveActiveLiveEdgeChannelId(
        lifecycleState = shellLifecycleState,
        playerFullscreen = playerMode == PlayerMode.FULLSCREEN,
        zapSource = zapSource,
        enginePlaying = dockedPlaying,
        protectedPlayback = protectedPlaybackForReminder,
        playingChannelId = playingChannel?.id,
    )
    var dueReminder by remember { mutableStateOf<tv.own.owntv.features.epg.ProgrammeReminder?>(null) }
    LaunchedEffect(
        scheduledReminders,
        activeProfileId,
        reminderClockMs,
        activeLiveEdgeChannelId,
        reminderCanShow,
        shellLifecycleState,
    ) {
        val pid = activeProfileId ?: -1L
        val inForeground = tv.own.owntv.features.epg.ProgrammeReminderStore.isForegroundLifecycle(shellLifecycleState)
        dueReminder = if (!inForeground || pid < 0L || scheduledReminders.isEmpty()) {
            null
        } else {
            val nowMs = maxOf(reminderClockMs, System.currentTimeMillis())
            val candidate = epgVm.dueReminder(pid, nowMs, activeLiveEdgeChannelId, inForeground)
            if (reminderCanShow) candidate else null
        }
    }
    val playerRecording by liveVm.playerRecording.collectAsStateWithLifecycle()
    val liveProviderNames by liveVm.providerNames.collectAsStateWithLifecycle()
    // Favorite state for the player HUD's in-stream favorite toggle (live channel / movie / series).
    val liveFavoriteIds by liveVm.favoriteIds.collectAsStateWithLifecycle()
    val playingMovie = if (zapSource == MainSection.MOVIES) movieVm.playingMovie.collectAsStateWithLifecycle().value else null
    val movieFavoriteIds = if (zapSource == MainSection.MOVIES) movieVm.favoriteIds.collectAsStateWithLifecycle().value else emptySet()
    val playingSeries = if (zapSource == MainSection.SERIES) seriesVm.playingSeries.collectAsStateWithLifecycle().value else null
    val seriesFavoriteIds = if (zapSource == MainSection.SERIES) seriesVm.favoriteIds.collectAsStateWithLifecycle().value else emptySet()
    // Favorite toggle for whatever is playing: the live channel, the movie, or the series (episodes
    // favorite their parent series). Picked by the section that armed the stream. Hoisted here because
    // the audio capsule in the top bar carries the same control as the fullscreen HUD.
    val favToggle: (() -> Unit)? = when (zapSource) {
        MainSection.LIVE_TV -> playingChannel?.let { ch -> { liveVm.toggleFavorite(ch) } }
        MainSection.MOVIES -> playingMovie?.let { m -> { movieVm.toggleFavorite(m) } }
        MainSection.SERIES -> playingSeries?.let { s -> { seriesVm.toggleFavorite(s) } }
        else -> null
    }
    // The audio capsule grows when it takes focus; the top strip grows with it so the content panel
    // is pushed down rather than covered.
    var audioBarExpanded by remember { mutableStateOf(false) }
    val favActive = when (zapSource) {
        MainSection.LIVE_TV -> playingChannel?.let { liveFavoriteIds.contains(it.id) } ?: false
        MainSection.MOVIES -> playingMovie?.let { movieFavoriteIds.contains(it.id) } ?: false
        MainSection.SERIES -> playingSeries?.let { seriesFavoriteIds.contains(it.id) } ?: false
        else -> false
    }
    // Tell core which playlist is on screen, so its background catalogue drain steps aside while the
    // user is watching (core's N1f-3). Core cannot work this out alone: the player engines are handed
    // a URL and have no notion of a sourceId, and fullscreen playback deliberately never claims a
    // connection in OpenStreamRegistry — that register is the Multiview/recording budget. This screen
    // holds the row, so this is the only place the answer exists.
    val watchSession = koinInject<tv.own.owntv.core.live.WatchSession>()
    val watchingSourceId = if (playerMode == PlayerMode.NONE) {
        null
    } else {
        when (zapSource) {
            MainSection.LIVE_TV -> playingChannel?.sourceId
            MainSection.MOVIES -> playingMovie?.sourceId
            MainSection.SERIES -> playingSeries?.sourceId
            else -> null
        }
    }
    // DisposableEffect, not LaunchedEffect: zapping to another playlist has to close the old session
    // before opening the new one, and leaving the shell has to close the last one — a leaked session
    // would hold the drain off for good.
    DisposableEffect(watchingSourceId) {
        watchingSourceId?.let { watchSession.open(it) }
        onDispose { watchingSourceId?.let { watchSession.close(it) } }
    }
    val overlayNowPlaying by liveVm.nowPlaying.collectAsStateWithLifecycle()
    // Recently-watched channels for the right-hand history overlay — re-read each time it opens (and
    // after a zap, since tuning writes a new history row) so the newest channel is always on top.
    val historyChannels by produceState(emptyList<ChannelEntity>(), showHistoryList, playingChannel?.id) {
        if (!showHistoryList) { value = emptyList(); return@produceState }
        value = runCatching { liveVm.historyChannels() }.getOrDefault(emptyList())
    }
    val historyNowPlaying = overlayNowPlaying // one shared map; the history rail adds to it below
    LaunchedEffect(historyChannels) { liveVm.ensureNowPlaying(historyChannels) }
    // Batch 7 — the single most-recent resumable item, surfaced as a shared top-bar "Continue" chip.
    val continueTarget by homeVm.continueTarget.collectAsStateWithLifecycle()

    // Per-profile startup action runs once when the authenticated shell first appears. With one unlocked
    // profile that is immediately; profile/PIN gates keep the shell out of composition until authorized.
    val resumeSettings = koinInject<tv.own.owntv.core.settings.SettingsRepository>()
    val profileDao = koinInject<ProfileDao>()
    val channelDao = koinInject<ChannelDao>()
    val latestStartupDeepLink by rememberUpdatedState(pendingDeepLink)
    val latestVisibleSections by rememberUpdatedState(visibleSections)
    val startupChannelUnavailable = stringResource(CoreR.string.settings_startup_channel_unavailable)
    val externalPlaybackLauncher = koinInject<tv.own.owntv.core.player.ExternalPlayerLauncher>()
    LaunchedEffect(startupForegroundEpoch) {
        val externalReturn = externalPlaybackLauncher.consumeReturn()
        if (externalReturn != null && pendingDeepLink == null) {
            // Returning from an external player is browsing, never another startup-channel launch.
            playerMode = PlayerMode.NONE
            shellFocusGuard.invalidate()
            shellFocusRequest = null
            if (externalReturn > 0L) {
                liveVm.restoreExternalChannelFocus(externalReturn)
                onSelectSection(MainSection.LIVE_TV)
                focusedLayer = ShellLayer.CONTENT
            }
            restoreFocus = true
            return@LaunchedEffect
        }
        if (pendingDeepLink != null || (startupForegroundEpoch == 0 && playerMode != PlayerMode.NONE)) return@LaunchedEffect
        val startupInputRevision = shellFocusGuard.revision
        val rawPid = resumeSettings.activeProfileId.first()
        suspend fun canApplyStartup(): Boolean {
            val currentProfile = resumeSettings.activeProfileId.first()
            return latestStartupDeepLink == null && startupActionIsCurrent(
                startupInputRevision, shellFocusGuard.revision,
                rawPid, currentProfile, startupForegroundEpoch > 0 || playerMode == PlayerMode.NONE,
            )
        }
        val pid = if (rawPid >= 0) profileDao.getById(rawPid)?.id ?: profileDao.getAllOnce().firstOrNull()?.id ?: rawPid
                  else profileDao.getAllOnce().firstOrNull()?.id ?: rawPid
        val startupMode = resumeSettings.startupMode(pid).first()
        if (!startupModeCanRun(startupMode, startupForegroundEpoch > 0, playerMode == PlayerMode.NONE, latestStartupDeepLink != null)) return@LaunchedEffect
        when (startupMode) {
            tv.own.owntv.core.settings.StartupMode.LAST_CHANNEL -> {
                val ch = liveVm.lastWatchedLiveChannel()
                if (ch != null && playerMode == PlayerMode.NONE) {
                    if (startupForegroundEpoch == 0) kotlinx.coroutines.delay(1200L)
                    if (canApplyStartup()) {
                        zapSource = MainSection.LIVE_TV
                        // There is no caller-owned browse rail here. Let LiveViewModel build the channel's
                        // provider context instead of permanently arming a one-item list that disables CH+/CH-.
                        liveVm.watchFullscreen(ch, emptyList())
                        playerMode = if (startupUsesInternalPlayer(resumeSettings.externalPlayerLive.first(), ch.drmConfig != null))
                            PlayerMode.FULLSCREEN else PlayerMode.NONE
                    }
                }
            }
            // Open straight to Live TV on the Favorites folder, with focus landing inside the channel list
            // (restoreFocus drives LiveScreen to focus the first/last channel, not the nav panel).
            tv.own.owntv.core.settings.StartupMode.FAVORITES -> {
                if (!canApplyStartup()) return@LaunchedEffect
                onSelectSection(MainSection.LIVE_TV)
                liveVm.select(tv.own.owntv.core.live.LiveKey.Favorites)
                restoreFocus = true
            }
            tv.own.owntv.core.settings.StartupMode.SPECIFIC_CHANNEL -> {
                val ref = resumeSettings.startupChannel(pid).first() ?: resumeSettings.startupChannel(rawPid).first()
                var launch: LauncherLaunch? = null
                if (ref != null) {
                    if (!ref.remoteId.isNullOrBlank()) {
                        launch = launcherIntegrationRepository.resolveLaunch(
                            pid,
                            LauncherDeepLink.Live(sourceId = ref.sourceId, remoteId = ref.remoteId),
                        )
                    }
                    if (launch == null) {
                        launch = launcherIntegrationRepository.resolveLaunch(
                            pid,
                            LauncherDeepLink.Live(sourceId = ref.sourceId, name = ref.name),
                        )
                    }
                    if (launch == null && ref.itemId > 0L) {
                        launch = launcherIntegrationRepository.resolveLaunch(
                            pid,
                            LauncherDeepLink.Live(sourceId = ref.sourceId, itemId = ref.itemId),
                        )
                    }
                }
                val channel = (launch as? LauncherLaunch.Live)?.channel
                if (channel != null && (startupForegroundEpoch > 0 || playerMode == PlayerMode.NONE)) {
                    if (startupForegroundEpoch == 0) kotlinx.coroutines.delay(1200L)
                    if (canApplyStartup()) {
                        zapSource = MainSection.LIVE_TV
                        liveVm.watchFullscreen(channel, emptyList(), explicitVersion = true, forceExo = true)
                        playerMode = PlayerMode.FULLSCREEN
                    }
                } else {
                    if (!canApplyStartup()) return@LaunchedEffect
                    playerMode = PlayerMode.NONE
                    onSelectSection(MainSection.HOME)
                    localSubToast.show(startupChannelUnavailable)
                }
            }
            tv.own.owntv.core.settings.StartupMode.HOME -> {
                if (!startupBrowseHandled && canApplyStartup() && MainSection.LIVE_TV in latestVisibleSections) {
                    startupBrowseHandled = true
                    startupFocusRevision = startupInputRevision
                    onSelectSection(MainSection.LIVE_TV)
                }
            }
        }
    }

    // Movies/Series/Live load on first open via their reactive Paging flows — their indexed first page is
    // cheap, so they need NO preloading (a Live-TV-only user pays nothing for them). The TV Guide is the ONE
    // exception: load() pulls every guide channel + a programme window, which is heavy enough that doing it on
    // open felt slow. So warm EPG in the background shortly after the shell renders — opening the Guide is then
    // instant, matching how it behaved before. (EpgScreen also calls load() on mount, so this is a pure pre-warm
    // and is skipped if the user is already on EPG.)
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(20_000)
        if (selectedSection != MainSection.EPG && playerMode == PlayerMode.NONE) {
            tv.own.owntv.core.util.Perf.stamp("epg-preload")
            epgVm.load()
        }
    }

    // Opening content from a browse screen goes fullscreen — UNLESS the player is already docked as a
    // mini-player, in which case it stays docked and just swaps to the newly-selected stream (the VM
    // already started it), so picking a channel updates the PiP window in place (#6).
    fun openFullscreen(source: MainSection = selectedSection) {
        restoreFocus = false
        zapSource = source
        homeVm.stopPreview()
        // Only Live TV promotes a channel to the ExoPlayer engine. Movies/Series/Search/EPG/Downloads all
        // play on mpv — clear any stale live-on-ExoPlayer flag so the shell renders mpv, not the old channel.
        if (source != MainSection.LIVE_TV) liveVm.clearLiveOnExo()
        // Only Movies/Series/Downloads carry an external-subtitle item context (set by their play
        // paths). Anything else (Live/EPG/Search-channel) clears it so ADD SUBTITLES never shows stale.
        if (source != MainSection.MOVIES && source != MainSection.SERIES && source != MainSection.DOWNLOADS) {
            subtitleController.clear()
        }
        // A new stream is opening — make sure any Audio Mode video-off state is cleared, else mpv keeps
        // `vid=no` and the new item would play with no picture.
        player.exitAudioOnly(); runCatching { liveVm.previewEngine.exitAudioOnly() }
        if (playerMode != PlayerMode.MINI) playerMode = PlayerMode.FULLSCREEN
    }
    // Restore video output on both engines (no-op unless we were in Audio Mode). mpv `vid=auto` /
    // ExoPlayer surface is re-attached by the surface remount right after.
    val resumeVideo = {
        player.exitAudioOnly()
        runCatching { liveVm.previewEngine.exitAudioOnly() }
    }
    // The mini-player's own expand button always maximizes.
    val expandPlayer = { resumeVideo(); restoreFocus = false; playerMode = PlayerMode.FULLSCREEN }
    val exitPlayer = {
        // Flush the resume position BEFORE the stream is torn down — stop() drops the loaded item's
        // identity, after which neither view model can tell the position was theirs. Both calls are
        // no-ops unless the player is on that section's item.
        if (movieHolder.isInitialized()) movieVm.saveProgressNow()
        if (seriesHolder.isInitialized()) seriesVm.saveEpisodeProgressNow()
        resumeVideo() // restore mpv `vid=auto` before stop so the next played item isn't left video-less
        playerMode = PlayerMode.NONE
        showChannelList = false
        showHistoryList = false
        liveVm.hideCategoryBrowser()
        liveVm.onFullscreenExited() // no longer full-screen on ExoPlayer → let the preview re-take the engine
        player.stop()
        subtitleController.clear() // leaving the player drops the OpenSubtitles item context
        if (selectedSection != MainSection.LIVE_TV) liveVm.clearLiveOnExo()
        restoreFocus = true
        if (selectedSection == MainSection.LIVE_TV) {
            // LiveScreen owns the exact channel target. A parent request can restore the sidebar
            // and race with the row request, so cancel earlier shell requests instead.
            shellFocusGuard.invalidate()
            shellFocusRequest = null
            focusedLayer = ShellLayer.CONTENT
        } else if (sidebarHidden) {
            requestShellFocus(shellContentFocus)
        } else {
            requestShellFocus(sidebarFocus)
        }
        Unit
    }
    catchupFailure?.let { failure ->
        tv.own.owntv.features.live.CatchupFailureDialog(
            channelName = failure.channelName,
            onRetry = { liveVm.dismissCatchupFailure(); failure.retry() },
            onLive = { liveVm.dismissCatchupFailure(); failure.live() },
            onDismiss = {
                liveVm.dismissCatchupFailure()
                // Nothing behind the message: closing it would leave a black screen to find a way out of.
                if (playerMode == PlayerMode.FULLSCREEN && catchupActive && player.playbackRequested.value &&
                    !player.isPlaying.value && !player.buffering.value) exitPlayer()
            },
        )
    }
    val replayPrompt by liveVm.replayPrompt.collectAsStateWithLifecycle()
    replayPrompt?.let { prompt ->
        tv.own.owntv.features.live.ReplayPromptDialog(prompt, onDone = liveVm::dismissReplayPrompt, onDismiss = {
            liveVm.dismissReplayPrompt()
            // Asked before anything opened, or after it all ended: behind it there is no picture to go back to.
            if (playerMode == PlayerMode.FULLSCREEN && !liveOnExo && !player.isPlaying.value && player.playbackRequested.value) exitPlayer()
        })
    }
    val failedLiveTuneId by liveVm.failedLiveTuneId.collectAsStateWithLifecycle()
    LaunchedEffect(failedLiveTuneId, playerMode) {
        val choice = failedLiveTuneId ?: return@LaunchedEffect
        if (playerMode != PlayerMode.NONE && liveVm.ownsFailedLiveTune(choice)) {
            liveVm.previewEngine.stop()
            exitPlayer()
            onSelectSection(MainSection.LIVE_TV)
            shellFocusGuard.invalidate()
            shellFocusRequest = null
            focusedLayer = ShellLayer.CONTENT
        }
    }

    val dockPlayer = {
        resumeVideo()
        playerMode = PlayerMode.MINI
        restoreFocus = true
        requestShellFocus((if (sidebarHidden) shellContentFocus else sidebarFocus))
        Unit
    }
    // Switch the current stream to audio-only and surface the now-playing bar in the top bar. Stop the
    // video decoder FIRST (plan §5 ordering rule), then drop the video surface by leaving FULLSCREEN/MINI.
    val toAudioMode = {
        (if (liveOnExo) liveVm.previewEngine else mpvEngine).enterAudioOnly()
        playerMode = PlayerMode.AUDIO
        restoreFocus = true
        requestShellFocus((if (sidebarHidden) shellContentFocus else sidebarFocus))
        Unit
    }

    val exoPlaybackConfirmed by liveVm.previewEngine.playbackConfirmed.collectAsStateWithLifecycle()
    val mpvPlaybackConfirmed by player.livePlaybackReady.collectAsStateWithLifecycle()
    val mpvBuffering by player.buffering.collectAsStateWithLifecycle()
    val mpvFailure by player.error.collectAsStateWithLifecycle()
    val dockedPlaybackConfirmed = dockedPlaying &&
        if (liveOnExo) exoPlaybackConfirmed else mpvPlaybackConfirmed && !mpvBuffering && mpvFailure == null
    val nowPlayingRail = when (playerMode) {
        PlayerMode.MINI, PlayerMode.AUDIO -> tv.own.owntv.features.shell.components.NowPlayingRail(
            // Only a live channel has a logo to show; a movie or an episode falls back to the play mark.
            logoUrl = if (zapSource == MainSection.LIVE_TV) playingChannel?.displayLogoUrl else null,
            playlistLogoUrl = if (zapSource == MainSection.LIVE_TV) playingChannel?.logoUrl else null,
            sourceId = if (zapSource == MainSection.LIVE_TV) playingChannel?.sourceId else null,
            audioMode = playerMode == PlayerMode.AUDIO,
            playing = dockedPlaying,
        )
        else -> null
    }
    // OK on the rail item moves focus INTO the window (it is not a section and navigates nowhere).
    val enterNowPlaying = {
        when (playerMode) {
            PlayerMode.MINI -> runCatching { miniEntryFocus.requestFocus() }
            PlayerMode.AUDIO -> runCatching { audioEntryFocus.requestFocus() }
            else -> Unit
        }
        Unit
    }
    // Long-press Back toggles: into the window, and back out to the control you came from.
    val toggleNowPlayingFocus = {
        if (miniHasFocus) requestShellFocus(shellContentFocus) else enterNowPlaying()
        Unit
    }

    val continueLastWatched = {
        continueTarget?.let { target ->
            when (target.kind) {
                tv.own.owntv.features.home.ContinueKind.LIVE ->
                    homeVm.requestOpenChannel(target.channelId, emptyList(), scope) { id, zap ->
                        val openGen = homeVm.activeChannelOpenGeneration
                        scope.launch {
                            try {
                                if (liveVm.ensurePlayingByIdAsync(id, zap) && homeVm.isChannelOpenGenerationCurrent(openGen)) {
                                    openFullscreen(MainSection.LIVE_TV)
                                }
                            } finally {
                                if (playerMode == PlayerMode.NONE && homeVm.isChannelOpenGenerationCurrent(openGen)) {
                                    homeVm.onChannelTransitionFinished(openGen)
                                }
                            }
                        }
                    }
                tv.own.owntv.features.home.ContinueKind.MOVIE -> scope.launch {
                    homeVm.stopPreview()
                    if (movieVm.playByIdAsync(target.movieId, target.positionMs) && !movieVm.externalPlayerOn.value) openFullscreen(MainSection.MOVIES)
                }
                tv.own.owntv.features.home.ContinueKind.EPISODE -> scope.launch {
                    homeVm.stopPreview()
                    if (seriesVm.playFromHomeAsync(target.seriesId, target.episodeId, target.positionMs) && !seriesVm.externalPlayerOn.value) openFullscreen(MainSection.SERIES)
                }
            }
        }
        Unit
    }
    val openShortcutSection: (MainSection) -> Unit = { section ->
        if (playerMode == PlayerMode.FULLSCREEN) dockPlayer()
        if (section == MainSection.SEARCH) {
            searchVm.setQuery("")
            trendingSearchActive = false
            restoreTrendingSearchFocus = false
        }
        onSelectSection(section)
        // A shortcut may be fired by a control inside the destination being replaced (most notably
        // Settings). Once that screen leaves composition its focused node disappears, so hand focus
        // to the persistent sidebar after the new destination has rendered.
        requestShellFocus(if (sidebarHidden) shellContentFocus else sidebarFocus)
    }
    val dispatchRemoteShortcut: (RemoteShortcutAction) -> Unit = { action ->
        when (action) {
            RemoteShortcutAction.OPEN_HOME -> openShortcutSection(MainSection.HOME)
            RemoteShortcutAction.OPEN_LIVE_TV -> openShortcutSection(MainSection.LIVE_TV)
            RemoteShortcutAction.OPEN_MOVIES -> Unit
            RemoteShortcutAction.OPEN_SERIES -> Unit
            RemoteShortcutAction.OPEN_DOWNLOADS -> openShortcutSection(MainSection.DOWNLOADS)
            RemoteShortcutAction.OPEN_GUIDE -> openShortcutSection(MainSection.EPG)
            RemoteShortcutAction.OPEN_SEARCH -> openShortcutSection(MainSection.SEARCH)
            RemoteShortcutAction.OPEN_SETTINGS -> openShortcutSection(MainSection.SETTINGS)
            RemoteShortcutAction.OPEN_PROFILE_SWITCHER -> {
                if (playerMode == PlayerMode.FULLSCREEN) dockPlayer()
                onSwitchProfile()
            }
            RemoteShortcutAction.OPEN_PLAYLIST_SWITCHER -> {
                if (playerMode == PlayerMode.FULLSCREEN) dockPlayer()
                if (playlists.size > 1) showPlaylistPicker = true
            }
            RemoteShortcutAction.CONTINUE_LAST_WATCHED -> continueLastWatched()
            RemoteShortcutAction.FOCUS_NOW_PLAYING -> enterNowPlaying()
            RemoteShortcutAction.EXPAND_NOW_PLAYING -> if (playerMode == PlayerMode.MINI || playerMode == PlayerMode.AUDIO) expandPlayer()
            RemoteShortcutAction.ENTER_MINI_PLAYER -> if (playerMode == PlayerMode.FULLSCREEN) dockPlayer()
            RemoteShortcutAction.ENTER_AUDIO_MODE -> if (playerMode == PlayerMode.FULLSCREEN || playerMode == PlayerMode.MINI) toAudioMode()
            RemoteShortcutAction.PLAY_PAUSE -> if (playerMode != PlayerMode.NONE) dockedEngine.togglePlayPause()
            RemoteShortcutAction.RETURN_TO_LIVE -> if (playerMode != PlayerMode.NONE && zapSource == MainSection.LIVE_TV && timeshifted) liveVm.goToLive()
            RemoteShortcutAction.PAGE_TOWARD_FIRST,
            RemoteShortcutAction.PAGE_TOWARD_LAST,
            RemoteShortcutAction.JUMP_TO_FIRST,
            RemoteShortcutAction.JUMP_TO_LAST,
            RemoteShortcutAction.OPEN_SUBTITLE_CONTROLS,
            RemoteShortcutAction.OPEN_AUDIO_CONTROLS,
            RemoteShortcutAction.OPEN_ASPECT_CONTROLS,
            RemoteShortcutAction.TOGGLE_PLAYBACK_INFO,
            -> Unit
        }
    }
    val latestRemoteShortcutDispatch by rememberUpdatedState(dispatchRemoteShortcut)
    val remoteShortcutEnvironment = remember(remoteShortcutsEnabled, remoteShortcutBindings) {
        RemoteShortcutEnvironment(
            enabled = remoteShortcutsEnabled,
            bindings = remoteShortcutBindings,
            dispatch = { action -> latestRemoteShortcutDispatch(action) },
        )
    }

    LaunchedEffect(Unit) {
        if (simple.hideSidebar) {
            onSelectSection(MainSection.LIVE_TV)
            restoreFocus = true
        }
    }
    LaunchedEffect(sidebarHidden, selectedSection) {
        if (sidebarHidden) {
            focusedLayer = ShellLayer.CONTENT
            restoreFocus = true
        }
    }

    LaunchedEffect(sidebarFocus) {
        tv.own.owntv.core.util.Perf.stamp("shell-composed")
        withFrameNanos { }
        requestShellFocus((if (sidebarHidden) shellContentFocus else sidebarFocus))
    }

    LaunchedEffect(pendingDeepLink, deepLinkRevision, activeProfileId) {
        val deepLink = pendingDeepLink ?: return@LaunchedEffect
        val pid = activeProfileId ?: return@LaunchedEffect
        if (pid < 0) return@LaunchedEffect
        when (deepLink) {
            LauncherDeepLink.OpenLiveSection -> {
                onSelectSection(MainSection.LIVE_TV)
                onDeepLinkConsumed()
            }
            else -> when (val launch = launcherIntegrationRepository.resolveLaunch(pid, deepLink)) {
                is LauncherLaunch.Movie -> onDeepLinkConsumed()
                is LauncherLaunch.Episode -> onDeepLinkConsumed()
                is LauncherLaunch.Live -> {
                    onSelectSection(MainSection.LIVE_TV)
                    // A launcher tile has no browse rail, so arm the channel's provider context before
                    // opening the player. A bare ensurePlaying() leaves CH+/CH- with no list to step through.
                    liveVm.watchFullscreen(launch.channel, emptyList())
                    openFullscreen(MainSection.LIVE_TV)
                    onDeepLinkConsumed()
                }
                is LauncherLaunch.Series -> onDeepLinkConsumed()
                null -> {
                    onDeepLinkConsumed()
                }
            }
        }
    }

    // Stop a leftover live preview when you leave the Live section (but never while fullscreen/mini plays).
    LaunchedEffect(selectedSection, playerMode) {
        if (selectedSection != MainSection.LIVE_TV && playerMode == PlayerMode.NONE) player.stop()
        if (selectedSection != MainSection.HOME || playerMode != PlayerMode.NONE) {
            homeVm.stopPreview()
        } else {
            homeVm.onChannelTransitionFinished()
        }
    }

    LaunchedEffect(selectedSection, playerMode, activeProfileId, activePlaylistId) {
        if (selectedSection == MainSection.HOME && playerMode == PlayerMode.NONE && (activeProfileId?.let { it >= 0 } == true)) {
            homeVm.refresh(activeProfileId)
        }
    }

    BackHandler {
        when {
            playerMode == PlayerMode.FULLSCREEN -> exitPlayer()
            showAvatarPicker -> showAvatarPicker = false
            showPlaylistPicker -> showPlaylistPicker = false
            showExit -> { showExit = false; if (sidebarHidden) restoreFocus = true }
            showSimpleMenu -> { showSimpleMenu = false; restoreFocus = true }
            else -> when (shellBackAction(selectedSection, simple.hideSidebar, focusedLayer == ShellLayer.SIDEBAR)) {
                ShellBackAction.QUICK_MENU -> showSimpleMenu = true
                ShellBackAction.LIVE -> onSelectSection(MainSection.LIVE_TV)
                ShellBackAction.MORE -> onSelectSection(MainSection.MORE)
                ShellBackAction.EXIT -> showExit = true
                ShellBackAction.FOCUS -> requestShellFocus((if (sidebarHidden) shellContentFocus else sidebarFocus))
            }
        }
    }

    // Glass effect: when a background image is active, the shell's own base paints must be transparent
    // so the full-bleed image (rendered in MainActivity behind this shell) shows through the gaps
    // between/around panels. Solid otherwise — the usual near-black base.
    val glass = LocalGlass.current
    val shellBase = if (glass.isGlassy(GlassSurface.PANELS) || glass.isGlassy(GlassSurface.SIDEBAR)) Color.Transparent else colors.background
    // Keep the navigation plate aligned with the content below the same dynamic top bar: compact during
    // normal browsing, and restored to the taller reservation while Audio Mode shows its player controls.
    val shellTopBarHeight = if (playerMode == PlayerMode.AUDIO) Dimens.TopBarHeight else Dimens.TopBarCompactHeight

    // Long-press Back (§8 tier 2). Deliberately timed from the FIRST KeyDown rather than counted from
    // key repeats: several TVs re-fire KeyDown while a key is held, so a repeat-counting version fires
    // the long-press the instant Back is touched. Short Back is never consumed, so every existing Back
    // handler — HUD hide, search clear, dialog dismiss, direct-tune cancel — behaves exactly as before.
    val backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    var backHoldJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var backLongFired by remember { mutableStateOf(false) }
    var shortcutKeyCode by remember { mutableStateOf(android.view.KeyEvent.KEYCODE_UNKNOWN) }
    var shortcutLongFired by remember { mutableStateOf(false) }
    var shortcutHoldJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val longPressBackArmed = playerMode == PlayerMode.MINI && !showExit && !showAvatarPicker && !showPlaylistPicker
    // Media keys (§8 tier 3) act on the docked window wherever focus is — but only if nothing nearer
    // claimed them first, which is why this is a bubbling handler: a focused browse list still gets its
    // CH+/CH− paging, and the full-screen HUD still owns zapping.
    val dockedZap: ((Int) -> Unit)? = when {
        playerMode != PlayerMode.MINI -> null
        zapSource == MainSection.LIVE_TV && liveCanZap && (liveOnExo || player.isLiveContent) -> liveVm::zap
        else -> null
    }

    CompositionLocalProvider(
        LocalContentScrolled provides contentScrolled,
        LocalRemoteShortcuts provides remoteShortcutEnvironment,
    ) {
    Box(
        modifier = modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("owntv_shell")
            .cancelPendingFocusOnInput(shellFocusGuard)
            .cancelPendingFocusOnInput(tv.own.owntv.ui.components.dialogRestoreInputGuard).background(shellBase)
            .onPreviewKeyEvent { e ->
                if (e.key != Key.Back) return@onPreviewKeyEvent false
                when (e.type) {
                    KeyEventType.KeyDown -> {
                        if (longPressBackArmed && backHoldJob == null) {
                            backLongFired = false
                            backHoldJob = scope.launch {
                                kotlinx.coroutines.delay(600)
                                backLongFired = true
                                toggleNowPlayingFocus()
                            }
                        }
                        false
                    }
                    KeyEventType.KeyUp -> {
                        backHoldJob?.cancel()
                        backHoldJob = null
                        val fired = backLongFired
                        backLongFired = false
                        fired // consume ONLY when the long-press already acted, so Back isn't run twice
                    }
                    else -> false
                }
            }
            .onKeyEvent { e ->
                if (simple.tvAvoMode && playerMode == PlayerMode.FULLSCREEN) {
                    // Keep Back dispatch for an overlay above the simple reader; no custom shortcuts.
                    if (e.key == Key.Back) {
                        if (e.type == KeyEventType.KeyUp && !e.nativeKeyEvent.isCanceled) backDispatcher?.onBackPressed()
                        return@onKeyEvent backDispatcher != null
                    }
                    return@onKeyEvent false
                }
                val shortcutKey = e.nativeKeyEvent.keyCode
                val shellBindings = remoteShortcutBindings.filter {
                    it.keyCode == shortcutKey &&
                        it.action != RemoteShortcutAction.PAGE_TOWARD_FIRST &&
                        it.action != RemoteShortcutAction.PAGE_TOWARD_LAST &&
                        it.action != RemoteShortcutAction.JUMP_TO_FIRST &&
                        it.action != RemoteShortcutAction.JUMP_TO_LAST
                }
                if (remoteShortcutsEnabled && shellBindings.isNotEmpty()) {
                    when (e.type) {
                        KeyEventType.KeyDown -> {
                            if (shortcutKeyCode != shortcutKey) {
                                shortcutHoldJob?.cancel()
                                shortcutKeyCode = shortcutKey
                                shortcutLongFired = false
                                shellBindings.firstOrNull { it.press == tv.own.owntv.core.settings.RemoteShortcutPress.LONG }
                                    ?.let { binding ->
                                        shortcutHoldJob = scope.launch {
                                            kotlinx.coroutines.delay(600)
                                            if (shortcutKeyCode == shortcutKey) {
                                                shortcutLongFired = true
                                                dispatchRemoteShortcut(binding.action)
                                            }
                                        }
                                    }
                            }
                            return@onKeyEvent true
                        }
                        KeyEventType.KeyUp -> if (shortcutKeyCode == shortcutKey) {
                            shortcutHoldJob?.cancel()
                            shortcutHoldJob = null
                            if (!shortcutLongFired) {
                                shellBindings.firstOrNull { it.press == tv.own.owntv.core.settings.RemoteShortcutPress.SHORT }
                                    ?.let { dispatchRemoteShortcut(it.action) }
                            }
                            shortcutKeyCode = android.view.KeyEvent.KEYCODE_UNKNOWN
                            shortcutLongFired = false
                            return@onKeyEvent true
                        }
                    }
                }
                // Back that bubbled all the way up here is a Back nothing nearer wanted as a key, so it
                // is ours to turn into a back-press. Compose would otherwise map it to
                // FocusDirection.Exit and spend it moving focus one level out of whatever focus target
                // holds it — silently, because the highlight usually does not visibly move. That
                // consumed the KeyDown before Activity.onKeyDown could startTracking(), so the KeyUp
                // was discarded as untracked and NO BackHandler ran: Back out of Settings looked dead
                // until a second press, by which time the exit had nowhere left to go. Running the
                // dispatcher here keeps the answer the same on the first press, everywhere.
                // Deeper key handlers (a text field's Back-to-close, the direct-tune cancel) still win,
                // because this is a bubbling handler and they have already declined by the time it runs.
                if (e.key == Key.Back) {
                    if (e.type == KeyEventType.KeyUp && !e.nativeKeyEvent.isCanceled) backDispatcher?.onBackPressed()
                    return@onKeyEvent backDispatcher != null
                }
                if (e.type != KeyEventType.KeyDown || playerMode != PlayerMode.MINI) return@onKeyEvent false
                when (e.key) {
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { dockedEngine.togglePlayPause(); true }
                    Key.ChannelUp -> dockedZap?.let { it(1); true } ?: false
                    Key.ChannelDown -> dockedZap?.let { it(-1); true } ?: false
                    else -> false
                }
            },
    ) {
      // Browse UI — hidden while the player is fullscreen (stays visible behind the docked mini-player).
      if (playerMode != PlayerMode.FULLSCREEN) {
        Column(
            modifier = Modifier.fillMaxSize()

                // One group with a restorer: leaving for the mini player and coming back lands on the
                // exact control that was focused, without every screen having to remember its own.
                .focusRequester(shellContentFocus)
                .then(if (liveFocusPending && selectedSection == MainSection.LIVE_TV) Modifier else Modifier.focusRestorer())
                .focusGroup(),
        ) {
          if (isOffline) OfflineBanner()

          Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (!sidebarHidden) Sidebar(
                selected = selectedSection,
                onSelect = { section ->
                    if (trendingSearchActive || section == MainSection.SEARCH) {
                        searchVm.setQuery("")
                        trendingSearchActive = false
                        restoreTrendingSearchFocus = false
                    }
                    onSelectSection(section)
                },
                visibleSections = visibleSections,
                avatarId = avatarId,
                avatarPath = avatarPath,
                onPickAvatar = { showAvatarPicker = true },
                profileName = profileName,
                sourceSummary = sourceSummary,
                onSwitchProfile = onSwitchProfile,
                selectedItemFocusRequester = sidebarFocus,
                redirectEntryFocus = !(liveFocusPending && selectedSection == MainSection.LIVE_TV),
                onFocused = { focusedLayer = ShellLayer.SIDEBAR },
                topInset = shellTopBarHeight,
                nowPlaying = nowPlayingRail,
                onNowPlaying = enterNowPlaying,
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    // Phase 6 — unified panel surface: panels and content area share #102520 so the
                    // rounded borders define regions on one continuous dark-green surface.
                    // Glass effect: transparent here (shellBase) when a background image is active, so
                    // the image shows through the gaps between the content panels.
                    .background(shellBase),
            ) {
                // Phase 5 — top bar above the content (active section + Search pill + clock + playlist).
                // Shown on EVERY section now, including Settings ("top bar same for all").
                if ((!channelsOnly || playerMode == PlayerMode.AUDIO)) TopBar(
                    playlistName = when {
                        playlists.size <= 1 -> sourceSummary ?: noSourceLabel
                        activePlaylistId <= 0L -> stringResource(CoreR.string.content_all_playlists)
                        else -> playlists.firstOrNull { it.id == activePlaylistId }?.name ?: (sourceSummary ?: noSourceLabel)
                    },
                    // The playlist chip becomes a quick-switcher only when there's more than one to pick.
                    playlistInteractive = playlists.size > 1,
                    onPlaylistClick = { showPlaylistPicker = true },
                    playlistDownFocusRequester = homeFirstRowFocus.takeIf {
                        selectedSection == MainSection.HOME
                    },
                    // Audio Mode: the now-playing bar. Present only while
                    // PlayerMode.AUDIO; focusable only while the nav panel holds focus.
                    audioBarExpanded = audioBarExpanded,
                    audioBar = if (playerMode == PlayerMode.AUDIO) {
                        {
                            val isLiveStream = liveOnExo || player.isLiveContent
                            val zapFn: ((Int) -> Unit)? = when {
                                !isLiveStream -> null
                                zapSource == MainSection.LIVE_TV && liveCanZap -> liveVm::zap
                                else -> null
                            }
                            val audioEngine = if (liveOnExo) liveVm.previewEngine else mpvEngine
                            val vodNav by audioEngine.nav.collectAsStateWithLifecycle()
                            tv.own.owntv.player.AudioNowPlayingBar(
                                player = audioEngine,
                                isLive = isLiveStream,
                                canPrev = if (isLiveStream) zapFn != null else vodNav.hasPrev,
                                canNext = if (isLiveStream) zapFn != null else vodNav.hasNext,
                                onPrev = { if (isLiveStream) zapFn?.invoke(-1) else mpvEngine.previous() },
                                onNext = { if (isLiveStream) zapFn?.invoke(1) else mpvEngine.next() },
                                onExpand = expandPlayer,
                                onClose = exitPlayer,
                                // Always reachable while Audio Mode is active (from the Search/Continue
                                // pills on the left or the playlist chip on the right) — not gated on the
                                // nav panel like the other chips, because its own D-pad trap keeps focus
                                // inside once entered and Back is the only way out.
                                focusable = true,
                                entryFocusRequester = audioEntryFocus,
                                favorite = favActive,
                                onToggleFavorite = if (zapSource == MainSection.LIVE_TV) null else favToggle,
                                onExpandedChange = { audioBarExpanded = it },
                            )
                        }
                    } else null,
                    leadingExtension = Dimens.SidebarWidthCollapsed,
                )
                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(start = 0.dp, end = 6.dp, bottom = 6.dp)) {
                    when {
                        // Plan Z — the hub the rail's last item now opens. Settings is a row in it.
                        selectedSection == MainSection.MORE -> tv.own.owntv.features.more.MoreScreen(
                            onOpenSettings = { onSelectSection(MainSection.SETTINGS) },
                            onFullscreen = { openFullscreen() },
                            onChildFocused = { focusedLayer = ShellLayer.CONTENT },
                            modifier = Modifier
                                .fillMaxSize()
                                .onFocusChanged { if (it.hasFocus) focusedLayer = ShellLayer.CONTENT }
                                .focusGroup(),
                        )

                        selectedSection == MainSection.SETTINGS -> SettingsScreen(
                            themeMode = themeMode,
                            uiZoomPercent = uiZoomPercent,
                            onSetZoom = onSetZoom,
                            fontCustomization = fontCustomization,
                            onSetFontCustomization = onSetFontCustomization,
                            onOpenPlaylist = { /* Phase 6: open setup/playlist */ },
                            // Settings is reached through More now, so Back out of its root goes
                            // back there rather than to the rail — one level out, not two.
                            onBack = { onSelectSection(if (simple.hideSidebar) MainSection.LIVE_TV else MainSection.MORE) },
                            openEpgAdd = openEpgAdd,
                            onEpgAddConsumed = { openEpgAdd = false },
                            modifier = Modifier
                                .fillMaxSize()
                                .onFocusChanged { if (it.hasFocus) focusedLayer = ShellLayer.CONTENT }
                                .focusGroup(),
                        )

                        selectedSection == MainSection.HOME -> HomeScreen(
                            vm = homeVm,
                            // Skip the fullscreen player when the global external-player toggle is on
                            // (mounting it spins up mpv even though playback went to the external app).
                            onPlayMovie = { id, pos -> scope.launch { if (movieVm.playByIdAsync(id, pos) && !movieVm.externalPlayerOn.value) openFullscreen(MainSection.MOVIES) } },
                            onPlayEpisode = { seriesId, epId, pos -> scope.launch { if (seriesVm.playFromHomeAsync(seriesId, epId, pos) && !seriesVm.externalPlayerOn.value) openFullscreen(MainSection.SERIES) } },
                            onPlayChannel = { id, zap ->
                                val openGen = homeVm.activeChannelOpenGeneration
                                scope.launch {
                                    try {
                                        if (liveVm.ensurePlayingByIdAsync(id, zap) && homeVm.isChannelOpenGenerationCurrent(openGen)) {
                                            openFullscreen(MainSection.LIVE_TV)
                                        }
                                    } finally {
                                        if (playerMode == PlayerMode.NONE && homeVm.isChannelOpenGenerationCurrent(openGen)) {
                                            homeVm.onChannelTransitionFinished(openGen)
                                        }
                                    }
                                }
                            },
                            onOpenGuide = { onSelectSection(MainSection.EPG) },
                            onActivateTrending = { selected, onUnavailable ->
                                scope.launch {
                                    when (val current = homeVm.revalidateTrendingItem(selected)) {
                                        is TrendingHomeItem.Movie -> {
                                            val played = movieVm.playByIdAsync(current.movie.id)
                                            if (!played) onUnavailable()
                                            else if (!movieVm.externalPlayerOn.value) openFullscreen(MainSection.MOVIES)
                                        }
                                        is TrendingHomeItem.Series -> {
                                            seriesVm.openSeries(current.series)
                                            restoreFocus = true
                                            onSelectSection(MainSection.SERIES)
                                        }
                                        null -> onUnavailable()
                                    }
                                }
                            },
                            onOpenTrendingSearch = { query ->
                                searchVm.setQuery(query)
                                trendingSearchActive = true
                                restoreTrendingSearchFocus = false
                                onSelectSection(MainSection.SEARCH)
                            },
                            onChildFocused = { focusedLayer = ShellLayer.CONTENT },
                            restoreFocus = restoreFocus,
                            restoreTrendingSearchFocus = restoreTrendingSearchFocus,
                            onRestored = {
                                restoreFocus = false
                                restoreTrendingSearchFocus = false
                            },
                            previewEnabled = playerMode == PlayerMode.NONE,
                            firstRowFocusRequester = homeFirstRowFocus,
                            onContentScrolled = { contentScrolled = it },
                            modifier = Modifier.fillMaxSize(),
                        )

                        selectedSection == MainSection.SEARCH -> SearchScreen(
                            vm = searchVm,
                            onFullscreen = { openFullscreen() },
                            // Open the actual series (its episode list), then switch to the Series section —
                            // the screen shares this SeriesViewModel, so it shows the opened show.
                            onOpenSeries = { series ->
                                trendingSearchActive = false
                                seriesVm.openSeries(series)
                                onSelectSection(MainSection.SERIES)
                            },
                            // A channel found in Search tunes through the same LiveViewModel path as one
                            // opened from Live TV or the Guide (F05) — Prefer HLS, the ExoPlayer→mpv
                            // ladder, compatibility-mode pins, the external-player toggle, and CH+/- zap.
                            onPlayChannel = { ch ->
                                restoreFocus = false
                                liveVm.watchFromGuide(ch)
                                zapSource = MainSection.LIVE_TV
                                homeVm.stopPreview()
                                if (playerMode != PlayerMode.MINI && !liveVm.externalPlayerOn.value) playerMode = PlayerMode.FULLSCREEN
                            },
                            onChildFocused = { focusedLayer = ShellLayer.CONTENT },
                            returnToHomeOnBack = trendingSearchActive,
                            onReturnToHome = {
                                trendingSearchActive = false
                                restoreTrendingSearchFocus = true
                                restoreFocus = false
                                onSelectSection(MainSection.HOME)
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

                        selectedSection == MainSection.LIVE_TV -> LiveScreen(
                            lockedKey = if (simple.hideCategories) LiveKey.All else null,
                            channelsOnly = channelsOnly,
                            // The strip only has the clock and playlist on its right. Audio mode fills it,
                            // and with categories shown the list lives inside a bordered panel.
                            topRise = if (simple.hideCategories && !channelsOnly && playerMode != PlayerMode.AUDIO)
                                Dimens.TopBarCompactHeight - 4.dp else 0.dp,
                            onFullscreen = { openFullscreen() },
                            onChildFocused = { focusedLayer = ShellLayer.CONTENT },
                            previewEnabled = playerMode == PlayerMode.NONE,
                            restoreFocus = liveFocusPending,
                            startupFocusIsCurrent = remember(startupFocusRevision, restoreFocus) {
                                startupFocusRevision?.takeUnless { restoreFocus }?.let { revision ->
                                    { shellFocusGuard.revision == revision && !shellFocusGuard.pointerActive }
                                }
                            },
                            onRestored = {
                                startupFocusRevision = null
                                restoreFocus = false
                            },
                            onContentScrolled = { contentScrolled = it },
                            modifier = Modifier.fillMaxSize(),
                        )

                        // Preserve legacy section identifiers, but route old navigation to channels.
                        selectedSection == MainSection.MOVIES || selectedSection == MainSection.SERIES -> LiveScreen(
                            onFullscreen = { openFullscreen() },
                            onChildFocused = { focusedLayer = ShellLayer.CONTENT },
                            modifier = Modifier.fillMaxSize(),
                        )

                        selectedSection == MainSection.DOWNLOADS -> DownloadsScreen(
                            onFullscreen = { openFullscreen() },
                            onChildFocused = { focusedLayer = ShellLayer.CONTENT },
                            restoreFocus = restoreFocus,
                            onRestored = { restoreFocus = false },
                            modifier = Modifier.fillMaxSize(),
                        )

                        selectedSection == MainSection.EPG -> EpgScreen(
                            catchupContextKey = catchupContext to activeProfileId,
                            captureCatchupOwner = liveVm::catchupOwner,
                            acceptsCatchupOwner = liveVm::acceptsCatchup,
                            onPlayCatchupExternal = { ch, prog, owner -> liveVm.playCatchupExternal(ch, prog, owner) },
                            onBack = { requestShellFocus((if (sidebarHidden) shellContentFocus else sidebarFocus)) },
                            onFullscreen = { openFullscreen() },
                            onPlayChannel = { ch, _ ->
                                restoreFocus = false
                                liveVm.watchFromGuide(ch)
                                zapSource = MainSection.LIVE_TV
                                homeVm.stopPreview()
                                // Live TV set to play externally → the channel went to another app;
                                // don't mount the fullscreen player over it.
                                if (playerMode != PlayerMode.MINI && !liveVm.externalPlayerOn.value) playerMode = PlayerMode.FULLSCREEN
                            },
                            onPlayCatchup = { ch, prog, owner, resume ->
                                restoreFocus = false
                                liveVm.playCatchupProgramme(ch, prog, owner, resume)
                                zapSource = MainSection.LIVE_TV
                                homeVm.stopPreview()
                                if (playerMode != PlayerMode.MINI) playerMode = PlayerMode.FULLSCREEN
                            },
                            onAddEpg = { openEpgAdd = true; onSelectSection(MainSection.SETTINGS) },
                            restoreFocus = restoreFocus,
                            onRestored = { restoreFocus = false },
                            onContentScrolled = { contentScrolled = it },
                            modifier = Modifier
                                .fillMaxSize()
                                .onFocusChanged { if (it.hasFocus) focusedLayer = ShellLayer.CONTENT }
                                .focusGroup(),
                        )

                        else -> Row(modifier = Modifier.fillMaxSize()) {
                            CategoryRail(
                                categories = categories,
                                selectedIndex = selectedRail,
                                onSelect = { railSelection[selectedSection] = it },
                                onFocused = { focusedLayer = ShellLayer.RAIL },
                            )

                            ContentPane(
                                sectionTitle = stringResource(selectedSection.labelRes),
                                categoryName = categories.getOrNull(selectedRail)?.let { category -> category.labelRes?.let { stringResource(it) } ?: category.fullName }
                                    ?: stringResource(CoreR.string.content_category_all_channels),
                                countLabel = placeholderCount(selectedSection),
                                emptyIcon = selectedSection.emptyIcon,
                                emptyMessage = stringResource(CoreR.string.content_empty_section, stringResource(selectedSection.labelRes)),
                                onAddSource = { onSelectSection(MainSection.SETTINGS) },
                                modifier = Modifier
                                    .weight(1.4f)
                                    .onFocusChanged { if (it.hasFocus) focusedLayer = ShellLayer.CONTENT }
                                    .focusGroup(),
                            )

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .padding(Dimens.GapLarge),
                            ) {
                                PreviewPane(hint = stringResource(CoreR.string.content_preview_select_channel))
                            }
                        }
                    }
                }
            }
          }
        }
      }

      // Unobtrusive background-sync pill (bottom middle): visible while any catalog sync runs —
      // backgrounded first import, remainder worker, auto refresh — but never over fullscreen video.
      if (playerMode != PlayerMode.FULLSCREEN) {
          tv.own.owntv.features.shell.components.SyncStatusPill(modifier = Modifier.align(Alignment.BottomCenter))
      }

      // Player surface — hoisted so it persists across fullscreen <-> mini (same call site = the
      // SurfaceView isn't recreated when docking/expanding, so playback never blips). NOT composed in
      // AUDIO mode: there's no video surface — audio plays and the top-bar now-playing bar drives it.
      if (playerMode == PlayerMode.FULLSCREEN || playerMode == PlayerMode.MINI) {
        val isFull = playerMode == PlayerMode.FULLSCREEN
        Box(
            modifier = if (isFull) {
                Modifier.fillMaxSize().background(Color.Black)
                    .testTag(if (dockedPlaybackConfirmed && playingChannel != null) "owntv_player_ready_${playingChannel?.id}" else "owntv_player_loading")
            } else {
                // Dynamic docked size/position: a screen-width fraction at the chosen corner/edge, so it
                // scales with the panel + UI zoom (unlike the old fixed 340×191 dp box).
                Modifier.align(miniPos.alignment).padding(24.dp)
                    .fillMaxWidth(tv.own.owntv.core.player.MiniPlayerSize.fraction(miniSizePct)).aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(14.dp)).background(Color.Black)
            },
        ) {
            // "Promote Preview": a Live channel playing on ExoPlayer renders the ExoPlayer surface — in BOTH
            // full-screen AND the docked mini-player (same call site = the surface persists across dock/
            // expand, so playback never blips). Everything else (mpv) renders mpv's surface.
            // The HUD handles loading until Live TV picks a renderer. Surface attachment initializes mpv.
            if (!liveRendererPending && liveOnExo) {
                tv.own.owntv.player.ExoPreviewSurface(
                    engine = liveVm.previewEngine, modifier = Modifier.fillMaxSize(),
                    keepAwake = true, autoFrameRate = isFull && autoFrameRate,
                )
            } else if (!liveRendererPending) {
                MpvVideoSurface(
                    player = player, modifier = Modifier.fillMaxSize(), autoFrameRate = isFull && autoFrameRate,
                    afrMatchResolution = afrMatchResolution, afrHoldSecs = afrPauseSecs,
                )
            }
            // The item has no video track of its own (a radio channel, a music-only "movie"). Playing it is
            // correct — but a black screen with sound reads as a broken player, so name what is happening.
            // Read from whichever engine is on screen; only ever composed when there is no video to lose.
            val audioOnlyMedia by if (liveOnExo) {
                liveVm.previewEngine.audioOnlyMedia.collectAsStateWithLifecycle()
            } else {
                player.audioOnlyMedia.collectAsStateWithLifecycle()
            }
            if (!liveRendererPending && audioOnlyMedia) {
                tv.own.owntv.player.AudioOnlyBadge(modifier = Modifier.fillMaxSize(), compact = !isFull)
            }
            // Direct render mode: mpv can't draw subtitles on the decoder-owned surface — the app does.
            // Also drawn docked (F19b): the mini-player is a real watching mode for a subtitled film, and
            // dropping the only line of dialogue there made subtitles look broken. Scaled to the box.
            if (!liveRendererPending && !liveOnExo) {
                tv.own.owntv.player.SubtitleOverlay(
                    player = player, modifier = Modifier.fillMaxSize(),
                    // Tied to the chosen mini size, but nudged up and floored: a strictly proportional
                    // line would be unreadable in the smallest box.
                    sizeScale = if (isFull) 1f else {
                        (tv.own.owntv.core.player.MiniPlayerSize.fraction(miniSizePct) * 1.5f).coerceIn(0.35f, 0.7f)
                    },
                )
            }
            if (!liveRendererPending && isFull && !simple.tvAvoMode && !autoFrameRate && !afrPrompted) {
                // Frame rate of whichever engine is on screen. On the mpv side this is what the direct
                // path judders on; on Exo it now survives "Measured stream stats" being off (F14).
                val activeFps by if (liveOnExo) {
                    liveVm.previewEngine.videoFps.collectAsStateWithLifecycle()
                } else {
                    player.videoFps.collectAsStateWithLifecycle()
                }
                tv.own.owntv.player.AutoFrameRatePrompt(
                    fps = activeFps,
                    afrEnabled = autoFrameRate,
                    alreadyPrompted = afrPrompted,
                    // Mark it answered on BOTH paths. Enabling only set the setting, so a user who later
                    // turned Auto frame rate back off was offered the "once ever" suggestion all over again.
                    onEnable = {
                        scope.launch {
                            settingsRepo.setAutoFrameRate(true)
                            settingsRepo.setAutoFrameRatePrompted()
                        }
                    },
                    onDismiss = { scope.launch { settingsRepo.setAutoFrameRatePrompted() } },
                )
            }
            if (isFull) {
                // Engine state still distinguishes the live edge from catch-up/archive playback for
                // controls such as direct number tuning. It must not gate the physical CH keys below.
                val isLiveStream = liveOnExo || player.isLiveContent
                // Dedicated CH+/CH- belong to a Live TV/catch-up player for its whole lifetime. Do not
                // derive this callback from the active engine or current list readiness: both legitimately
                // go through short false/empty windows during startup and ExoPlayer/mpv handoffs. Browse
                // panels keep their configurable paging because PlayerHud exists only in full-screen here.
                val zap: ((Int) -> Unit)? =
                    if (zapSource == MainSection.LIVE_TV) liveVm::zap else null
                // Live rewind controls apply to a Live-TV channel (live OR its timeshift archive).
                val isLiveChannel = zapSource == MainSection.LIVE_TV
                // ...but NOT to a catch-up archive programme. That's VOD-style playback of a past
                // programme, so it gets the VOD engine toggle (reloads the same archive URL at the same
                // position on the other engine) rather than Live TV's compatibility toggle, which would
                // re-tune the live stream and jump the user to the current programme.
                val isTunedLive = isLiveChannel && !catchupActive
                val formatPolicy by liveVm.liveInitialFormat.collectAsStateWithLifecycle()
                val formatChannel by produceState<tv.own.owntv.core.database.entity.ChannelEntity?>(
                    null, playingChannel, isTunedLive, timeshifted, formatPolicy,
                ) {
                    value = playingChannel?.takeIf { isTunedLive && !timeshifted && liveVm.hasLiveFormatChoice(it) }
                }
                PlayerHud(
                    tvAvoMode = simple.tvAvoMode,
                    tvAvoChannelName = playingChannel?.name,
                    channelIntro = if (isLiveChannel) {
                        {
                            val epg by liveVm.channelNowNext.collectAsStateWithLifecycle()
                            val archiveEpg by liveVm.channelArchiveNowNext.collectAsStateWithLifecycle()
                            val watching by liveVm.watchingWallMs.collectAsStateWithLifecycle()
                            val ownedGuide = if (watching != null) archiveEpg else epg
                            val instant = watching ?: System.currentTimeMillis()
                            val programme = ownedGuide.takeIf { it.first == playingChannel?.id }?.second?.now
                                ?.takeIf { it.startMs <= instant && instant < it.stopMs }
                            tv.own.owntv.player.ChannelIntroCard(
                                channel = playingChannel?.name.orEmpty(),
                                programme = programme?.title,
                                description = programme?.description,
                            )
                        }
                    } else null,
                    player = if (liveOnExo) liveVm.previewEngine else mpvEngine, // HUD drives the active engine
                    onBack = exitPlayer,
                    recentChannelWaitSeconds = if (isTunedLive) liveVm.recentChannelWaitSeconds else null,
                    waitingForRecentChannel = if (isTunedLive) liveVm.waitingForRecentChannel else null,
                    selectingLiveEngine = liveRendererPending,
                    openingChannel = if (isTunedLive) liveVm.playingChannel else null,
                    requestedLiveFormat = if (isTunedLive) liveVm.requestedLiveFormat else null,
                    silentFormatOpening = if (isTunedLive) liveVm.silentFormatOpening else null,
                    tryingFormats = if (isTunedLive) liveVm.tryingFormats else null,
                    onRetryLive = formatChannel?.takeIf { it.id == playingChannel?.id && it.sourceId == playingChannel?.sourceId }
                        ?.let { channel -> { liveVm.retryLive(channel) } },
                    onChooseLiveFormat = formatChannel?.takeIf { it.id == playingChannel?.id && it.sourceId == playingChannel?.sourceId }?.let { channel ->
                        { format -> liveVm.chooseLiveFormat(channel, format) }
                    },
                    onPip = dockPlayer, // PiP/dock works for live on either engine now
                    onAudioMode = toAudioMode,
                    // The channel-list overlay draws ABOVE the HUD; while it's open the HUD goes inert so
                    // its hide/error focus grabs can't yank D-pad focus off the overlay.
                    inert = showMiniGuide || showChannelList || showHistoryList || showCategoryBrowser || showLocalSubPicker || localResumeChannel != null || dueReminder != null,
                    onChannelUp = zap?.let { z -> { z(-1) } },
                    onChannelDown = zap?.let { z -> { z(1) } },
                    onOpenChannelList = if (isTunedLive && liveCanZap) { { liveVm.prepareChannelList(); showChannelList = true } } else null,
                    // D3 — the button exists only once the setting is on, and only on a live
                    // channel: there is nothing to record off a film that is already a file.
                    // The engine does not come into it. Recording fetches the channel itself rather
                    // than copying the open stream, so it works the same whichever engine is playing.
                    onRecordThis = playingChannel
                        ?.takeIf { recordWatchingEnabled && isTunedLive }
                        ?.let { channel -> { liveVm.togglePlayerRecording(channel) } },
                    recordingThis = playerRecording != null,
                    onOpenGuide = if (isLiveChannel && playingChannel != null) { { showMiniGuide = true } } else null,
                    onRewindLive = if (isTunedLive && canRewindLive) liveVm::rewindLive else null,
                    onForwardLive = if (isTunedLive) liveVm::forwardLive else null,
                    onGoToLive = if (isTunedLive || localCopyPlayback) liveVm::goToLive else null,
                    onScrubLive = if (isTunedLive && canRewindLive) liveVm::scrubLive else null,
                    // Only collected where there is a timeline to draw them on.
                    liveProgrammes = if (isTunedLive && canRewindLive && !localTimeshift) timelineProgrammes else emptyList(),
                    jumpBackOptions = if (isTunedLive && canRewindLive && !localTimeshift) liveVm::currentJumpOptions else null,
                    jumpBackContextKey = Triple(catchupContext, activeProfileId, playingChannel?.id),
                    onJumpBack = if (isTunedLive && canRewindLive && !localTimeshift) playingChannel?.let { ch ->
                        val owner = liveVm.catchupOwner(ch)
                        val callback: (Long) -> Unit = { at -> liveVm.jumpBackTo(at, owner) }
                        callback
                    } else null,
                    jumpBackWindowSec = if (isTunedLive && canRewindLive && !localTimeshift) liveVm::currentCatchupWindowSec else null,
                    // Non-null only while an archive is on screen, so movies, episodes and live TV get
                    // the single real clock and catch-up gets the pair.
                    watchingWallMs = { watchingWallState.value },
                    archiveSpan = archiveSpan.takeIf { catchupActive },
                    replay = if (catchupActive && !localCopyPlayback) {
                        val replayEpg by liveVm.channelArchiveNowNext.collectAsStateWithLifecycle()
                        val autoNext by liveVm.autoPlayNextProgramme.collectAsStateWithLifecycle()
                        val showing = replayEpg.takeIf { it.first == playingChannel?.id }?.second
                        remember(showing, autoNext) {
                            tv.own.owntv.player.ReplayControls(
                                title = showing?.now?.title,
                                nextTitle = showing?.next?.title.takeIf { autoNext },
                                secondsToNext = {
                                    val stop = showing?.now?.stopMs
                                    watchingWallState.value?.let { at -> stop?.let { ((it - at) / 1000L).toInt() } }
                                },
                                onPrevious = { liveVm.stepProgramme(forward = false) },
                                onNext = { liveVm.stepProgramme(forward = true) },
                                onStay = liveVm::stayWithProgramme,
                            )
                        }
                    } else null,
                    timeshiftOffsetSec = if (isTunedLive) { { timeshiftOffsetState.value } } else null,
                    onTuneToNumber = if (directTuneEnabled && isTunedLive && isLiveStream && !timeshifted && playingChannel != null) liveVm::tuneByNumber else null,
                    directTuneContextKey = playingChannel?.id ?: 0L,
                    // Local subtitle file (plan §7): same movie/episode gating, no account needed.
                    onSelectLocalSubtitle = if (!isLiveStream && !isLiveChannel && subtitleContext != null) {
                        { showLocalSubPicker = true }
                    } else null,
                    // In-stream favorite toggle for the current channel/movie/series.
                    favorite = favActive,
                    onToggleFavorite = if (zapSource == MainSection.LIVE_TV) null else favToggle,
                    // Guide card for the playing channel (nowNext follows previewChannel = what's playing).
                    liveEpgCard = if (isLiveChannel) {
                        {
                            val epg by liveVm.nowNext.collectAsStateWithLifecycle()
                            val archiveEpg by liveVm.archiveNowNext.collectAsStateWithLifecycle()
                            val watching by liveVm.watchingWallMs.collectAsStateWithLifecycle()
                            // Stacked: what was on air at the replayed moment, then what is on air now.
                            // The live row is dimmed while an archive plays — it is context, not the
                            // thing being watched — and returns to full strength back at the live edge.
                            androidx.compose.foundation.layout.Column(
                                horizontalAlignment = androidx.compose.ui.Alignment.End,
                                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(7.dp),
                            ) {
                                if (watching != null) {
                                    tv.own.owntv.features.shell.components.LiveEpgCard(
                                        epg = archiveEpg,
                                        variant = tv.own.owntv.features.shell.components.EpgCardVariant.ARCHIVE,
                                        atMs = watching,
                                    )
                                }
                                tv.own.owntv.features.shell.components.LiveEpgCard(
                                    epg = epg,
                                    modifier = if (watching == null) Modifier else Modifier.alpha(0.55f),
                                )
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxSize(),
                )
                // Local subtitle-file picker (plan §7.3) — hosted in a Dialog window, so D-pad focus
                // can't fall through to the HUD behind; picking imports a managed UTF-8 copy and
                // attaches it live to whichever engine is playing.
                if (showLocalSubPicker) {
                    tv.own.owntv.ui.components.StorageBrowser(
                        title = stringResource(CoreR.string.content_subtitle_select_file),
                        mode = tv.own.owntv.ui.components.BrowseMode.FILE,
                        fileExtensions = setOf("srt", "ass", "ssa", "vtt", "webvtt"),
                        onPick = { file ->
                            showLocalSubPicker = false
                            scope.launch {
                                runCatching { subtitleController.applyLocal(file) }
                                    .onFailure { e ->
                                        localSubToast.show(e.message ?: subtitleLoadFailed)
                                    }
                            }
                        },
                        onDismiss = { showLocalSubPicker = false },
                    )
                }
                tv.own.owntv.ui.components.InAppToast(localSubToast)
                val miniGuidePlayingChannel = playingChannel
                if (showMiniGuide && isLiveChannel && miniGuidePlayingChannel != null) {
                    tv.own.owntv.features.epg.MiniGuideOverlay(
                        channels = (zapChannels + miniGuidePlayingChannel).distinctBy { it.id },
                        currentId = miniGuidePlayingChannel.id,
                        contextKey = Triple(catchupContext, activeProfileId, miniGuidePlayingChannel.id),
                        liveVm = liveVm,
                        onLive = { channel -> showMiniGuide = false; liveVm.ensurePlaying(channel) },
                        onArchive = { channel, programme, owner ->
                            showMiniGuide = false; liveVm.playCatchupProgramme(channel, programme, owner)
                        },
                        onZap = { delta -> showMiniGuide = false; zap?.invoke(delta) },
                        onDismiss = { showMiniGuide = false },
                    )
                }
                // Left — the playing channel's own provider category.
                if (showChannelList && isLiveChannel) {
                    if (showCategoryBrowser) {
                        // Second Left — every Live TV category.
                        tv.own.owntv.features.shell.components.CategoryBrowserOverlay(
                            categories = browserCategories,
                            currentKey = zapListKey ?: playingChannel?.categoryId?.let { tv.own.owntv.core.live.LiveKey.Folder(it) },
                            onSelect = liveVm::loadChannelsForCategory,
                            onDismiss = { liveVm.hideCategoryBrowser() },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (zapChannels.isNotEmpty()) {
                        // First Left — the channels of the current category. A browsed-to category may
                        // hold a single channel, so this renders for any non-empty list.
                        tv.own.owntv.features.shell.components.ChannelListOverlay(
                            channels = zapChannels,
                            currentId = quickListCurrentId,
                            nowPlaying = overlayNowPlaying,
                            onGuideWindow = { rows, refresh ->
                                if (refresh) liveVm.refreshNowPlaying(rows)
                                else liveVm.ensureNowPlaying(rows, includeStale = true)
                            },
                            title = zapOverlayTitle,
                            showNumbers = directTuneEnabled,
                            onSelect = { liveVm.ensurePlaying(it); showChannelList = false },
                            onDismiss = { showChannelList = false },
                    onOpenCategories = { liveVm.showCategories() },
                    providerNames = liveProviderNames,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                // Right — recently watched, to hop straight back to the previous channel.
                if (showHistoryList && isLiveChannel && historyChannels.isNotEmpty()) {
                    tv.own.owntv.features.shell.components.ChannelListOverlay(
                        channels = historyChannels,
                        currentId = playingChannel?.id,
                        nowPlaying = historyNowPlaying,
                title = stringResource(CoreR.string.content_history),
                providerNames = liveProviderNames,
                        showNumbers = directTuneEnabled,
                        alignEnd = true,
                        onSelect = { liveVm.ensurePlaying(it); showHistoryList = false },
                        onDismiss = { showHistoryList = false },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                MiniPlayer(
                    player = if (liveOnExo) liveVm.previewEngine else mpvEngine,
                    onExpand = expandPlayer,
                    onClose = exitPlayer,
                    onCycleSize = { scope.launch { settingsRepo.setMiniPlayerSizePct(tv.own.owntv.core.player.MiniPlayerSize.next(miniSizePct)) } },
                    onCyclePosition = { scope.launch { settingsRepo.setMiniPlayerPosition(miniPos.next().name) } },
                    onAudioMode = toAudioMode,
                    entryFocusRequester = miniEntryFocus,
                    onBack = { requestShellFocus(shellContentFocus) },
                    modifier = Modifier.fillMaxSize().onFocusChanged { miniHasFocus = it.hasFocus },
                )
            }
        }
      }

    if (showSimpleMenu) {
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showSimpleMenu = false; restoreFocus = true }) {
            tv.own.owntv.features.shell.components.SimpleModeMenu(
                onSettings = { showSimpleMenu = false; onSelectSection(MainSection.SETTINGS) },
                onExit = { showSimpleMenu = false; showExit = true },
                onDismiss = { showSimpleMenu = false; restoreFocus = true },
            )
        }
    }
    if (showExit) {
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showExit = false; if (sidebarHidden) restoreFocus = true }) {
            ExitDialog(onConfirm = onExitApp, onDismiss = { showExit = false; if (sidebarHidden) restoreFocus = true })
        }
    }
    if (showAvatarPicker) {
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showAvatarPicker = false }) { AvatarPickerDialog(
                selectedId = avatarId,
                onSelect = onSetAvatar,
                customPath = avatarPath,
                onPickCustom = { showAvatarPicker = false; showAvatarChooser = true },
                onClearCustom = { onClearCustomAvatar(); showAvatarPicker = false },
                onDismiss = { showAvatarPicker = false },
        ) }
    }
    // A picture for the profile, taken the same two ways the background image is: a file on this
    // television, or a photo a phone sends over the local network. Both hand over a File, which core
    // copies and scales — nothing here knows or cares which one it was.
    if (showAvatarChooser) {
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showAvatarChooser = false }) {
            tv.own.owntv.ui.components.BackgroundImageChooserDialog(
                hasImage = avatarPath.isNotBlank(),
                onPickLocal = { showAvatarChooser = false; showAvatarFilePicker = true },
                onPickRemote = { showAvatarChooser = false; showAvatarRemote = true },
                onClear = { onClearCustomAvatar(); showAvatarChooser = false },
                onDismiss = { showAvatarChooser = false },
            )
        }
    }
    if (showAvatarFilePicker) {
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showAvatarFilePicker = false }) {
            tv.own.owntv.ui.components.StorageBrowser(
                title = stringResource(CoreR.string.profiles_avatar_own_picture),
                mode = tv.own.owntv.ui.components.BrowseMode.FILE,
                fileExtensions = setOf("png", "jpg", "jpeg", "webp", "bmp"),
                onPick = { file -> onSetCustomAvatar(file); showAvatarFilePicker = false },
                onDismiss = { showAvatarFilePicker = false },
            )
        }
    }
    if (showAvatarRemote) {
        // The same companion listener the background image uses — one PIN-protected upload page, so
        // a phone sends a profile picture exactly the way it already sends a wallpaper.
        val avatarRemoteVm = org.koin.androidx.compose.koinViewModel<tv.own.owntv.features.settings.SettingsViewModel>()
        val remoteState by avatarRemoteVm.remoteState.collectAsStateWithLifecycle()
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showAvatarRemote = false }) {
            tv.own.owntv.ui.components.RemoteBackgroundDialog(
                state = remoteState,
                images = avatarRemoteVm.remoteImages,
                onStart = avatarRemoteVm::startRemoteImageListener,
                onStop = avatarRemoteVm::stopRemoteListener,
                onImageReceived = { file ->
                    onSetCustomAvatar(file)
                    showAvatarRemote = false
                },
                onDismiss = { showAvatarRemote = false; showAvatarChooser = true },
            )
        }
    }
    if (showPlaylistPicker) {
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = { showPlaylistPicker = false }) { PlaylistPickerDialog(
                playlists = playlists,
                activeId = activePlaylistId,
                onSelect = onSelectPlaylist,
                onDismiss = { showPlaylistPicker = false },
            )
        }
    }

    // The marker outlives the process so an interrupted restore can be acknowledged at launch.
    incompleteRestore?.takeIf { !restoreNoticeDismissed }?.let { description ->
        val dismissRestoreNotice: () -> Unit = {
            restoreNoticeDismissed = true
            scope.launch { settingsRepo.clearRestoreMarker() }
        }
        tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = dismissRestoreNotice) {
            IncompleteRestoreDialog(
                description = description,
                onDismiss = dismissRestoreNotice,
            )
        }
    }

        dueReminder?.takeIf { reminderCanShow }?.let { activeReminder ->
            tv.own.owntv.features.epg.ProgrammeReminderDialog(
                reminder = activeReminder,
                protectedPlayback = protectedPlaybackForReminder,
                onWatchChannel = {
                    epgVm.consumeReminder(activeReminder.key)
                    if (movieHolder.isInitialized()) movieVm.saveProgressNow()
                    if (seriesHolder.isInitialized()) seriesVm.saveEpisodeProgressNow()
                    homeVm.requestOpenChannel(activeReminder.channelId, emptyList(), scope) { id, zap ->
                        val openGen = homeVm.activeChannelOpenGeneration
                        scope.launch {
                            try {
                                if (liveVm.ensurePlayingByIdAsync(id, zap, skipLocalResume = true) &&
                                    homeVm.isChannelOpenGenerationCurrent(openGen)
                                ) {
                                    if (!liveVm.externalPlayerOn.value) {
                                        openFullscreen(MainSection.LIVE_TV)
                                    } else {
                                        zapSource = MainSection.LIVE_TV
                                    }
                                }
                            } finally {
                                if (playerMode == PlayerMode.NONE && homeVm.isChannelOpenGenerationCurrent(openGen)) {
                                    homeVm.onChannelTransitionFinished(openGen)
                                }
                            }
                        }
                    }
                },
                onDismiss = { epgVm.dismissReminder(activeReminder.key) },
            )
        }

    }
    }
}

/** A thin bar shown above the browse UI when the device loses internet. */
@Composable
private fun OfflineBanner() {
    val colors = OwnTVTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.tertiaryContainer)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(CoreR.string.content_offline_banner),
            style = MaterialTheme.typography.labelLarge,
            color = colors.onTertiaryContainer,
        ) }
    }

private val MainSection.emptyIcon: OwnTVIcon
    get() = when (this) {
        MainSection.SEARCH -> OwnTVIcon.SEARCH
        MainSection.HOME -> OwnTVIcon.HOME
        MainSection.LIVE_TV -> OwnTVIcon.LIVE_TV
        MainSection.MOVIES -> OwnTVIcon.MOVIES
        MainSection.SERIES -> OwnTVIcon.SERIES
        MainSection.DOWNLOADS -> OwnTVIcon.DOWNLOADS
        MainSection.EPG -> OwnTVIcon.EPG
        MainSection.SETTINGS -> OwnTVIcon.SETTINGS
        MainSection.MORE -> OwnTVIcon.MORE
    }

private fun railCategoriesFor(section: MainSection): List<RailCategory> = when (section) {
    MainSection.SEARCH -> emptyList()
    MainSection.HOME -> emptyList()
    MainSection.EPG -> emptyList()
    MainSection.LIVE_TV -> listOf(
        RailCategory("Favorites", OwnTVIcon.FAVORITE, CoreR.string.content_category_favorites),
        RailCategory("History", OwnTVIcon.HISTORY, CoreR.string.content_category_history),
        RailCategory("All Channels", labelRes = CoreR.string.content_category_all_channels, showGenreDot = false),
        RailCategory("United Kingdom", labelRes = CoreR.string.content_category_united_kingdom),
        RailCategory("United States", labelRes = CoreR.string.content_category_united_states),
        RailCategory("Germany", labelRes = CoreR.string.content_category_germany),
        RailCategory("Sports", labelRes = CoreR.string.content_category_sports),
    )
    MainSection.MOVIES -> listOf(
        RailCategory("Favorites", OwnTVIcon.FAVORITE, CoreR.string.content_category_favorites),
        RailCategory("History", OwnTVIcon.HISTORY, CoreR.string.content_category_history),
        RailCategory("All Movies", labelRes = CoreR.string.content_category_all_movies, showGenreDot = false),
        RailCategory("Action", labelRes = CoreR.string.content_category_action),
        RailCategory("Drama", labelRes = CoreR.string.content_category_drama),
        RailCategory("Comedy", labelRes = CoreR.string.content_category_comedy),
        RailCategory("Horror", labelRes = CoreR.string.content_category_horror),
    )
    MainSection.SERIES -> listOf(
        RailCategory("Favorites", OwnTVIcon.FAVORITE, CoreR.string.content_category_favorites),
        RailCategory("History", OwnTVIcon.HISTORY, CoreR.string.content_category_history),
        RailCategory("All Series", labelRes = CoreR.string.content_category_all_series, showGenreDot = false),
        RailCategory("Drama", labelRes = CoreR.string.content_category_drama),
        RailCategory("Action", labelRes = CoreR.string.content_category_action),
        RailCategory("Animation", labelRes = CoreR.string.content_category_animation),
        RailCategory("Documentary", labelRes = CoreR.string.content_category_documentary),
    )
    MainSection.DOWNLOADS -> listOf(
        RailCategory("All Downloads", labelRes = CoreR.string.content_category_all_downloads, showGenreDot = false),
        RailCategory("Movies", labelRes = CoreR.string.content_category_movies),
        RailCategory("Series", labelRes = CoreR.string.content_category_series),
    )
    MainSection.SETTINGS, MainSection.MORE -> emptyList()
}

@Composable
private fun placeholderCount(section: MainSection): String = when (section) {
    MainSection.SEARCH, MainSection.HOME, MainSection.EPG, MainSection.SETTINGS, MainSection.MORE -> ""
    MainSection.LIVE_TV -> stringResource(CoreR.string.content_zero_channels)
    MainSection.MOVIES -> stringResource(CoreR.string.content_zero_movies)
    MainSection.SERIES -> stringResource(CoreR.string.content_zero_series)
    MainSection.DOWNLOADS -> stringResource(CoreR.string.content_zero_downloads)
}
