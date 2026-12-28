package tv.own.owntv.player

import tv.own.owntv.ui.components.displayText // PlayerFailureReason.displayText, for the error overlay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import tv.own.owntv.core.R as CoreR
import tv.own.owntv.R
import tv.own.owntv.core.settings.ChannelStreamFormat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.own.owntv.core.i18n.HorizontalDirection
import tv.own.owntv.core.i18n.horizontalDirection
import tv.own.owntv.core.settings.RemoteShortcutAction
import tv.own.owntv.ui.components.LocalRemoteShortcuts
import tv.own.owntv.ui.components.OwnTVButton
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.ui.components.OwnTVSpinner
import tv.own.owntv.ui.components.RemoteShortcutPressTracker
import tv.own.owntv.ui.components.shortcutKey
import tv.own.owntv.ui.theme.LocalActionSurface
import tv.own.owntv.ui.theme.gradientWash

/**
 * The full-screen player HUD. This file owns the HUD's STATE — visibility, direct tune, the dialog the
 * user has open, the zap/engine flashes — and composes the pieces that draw it. Those pieces live in
 * sibling files: [PlayerHudChrome] (top bar, OSD cards, transport, bottom bar), [PlayerHudControls]
 * (buttons, seek bars, shared formatters) and [PlayerHudDialogs] (every dialog the HUD opens).
 */

@Composable
internal fun MediaSpec.displayText(): String {
    val decoderText = decoder?.let {
        when (it) {
            is DecoderSpec.Hardware -> buildList {
                add(stringResource(CoreR.string.player_decoder_hardware))
                if (it.direct) add(stringResource(CoreR.string.player_decoder_direct))
            }.joinToString(stringResource(CoreR.string.player_metadata_separator))
            is DecoderSpec.Software -> buildList {
                add(stringResource(CoreR.string.player_decoder_software))
                if (it.gpu) add(stringResource(CoreR.string.player_decoder_gpu))
            }.joinToString(stringResource(CoreR.string.player_metadata_separator))
            is DecoderSpec.Named -> buildList {
                add(
                    when (it.value.lowercase()) {
                        "exoplayer" -> stringResource(CoreR.string.settings_player_exoplayer)
                        "mpv" -> stringResource(CoreR.string.settings_player_mpv)
                        else -> it.value
                    },
                )
                if (it.hardware) add(stringResource(CoreR.string.player_decoder_hardware))
                if (it.direct) add(stringResource(CoreR.string.player_decoder_direct))
            }.joinToString(stringResource(CoreR.string.player_metadata_separator))
        }
    }
    return listOfNotNull(codec, resolution, decoderText)
        .joinToString(stringResource(CoreR.string.player_metadata_separator))
}

@Composable
private fun PlaybackFailure.displayText(): String {
    // Resolved through the same [describe] mapping the toast renderer uses. LocalConfiguration is read
    // so a language change still recomposes this, exactly as stringResource would.
    androidx.compose.ui.platform.LocalConfiguration.current
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    return describe { id, args -> resources.getString(id, *args.toTypedArray()) }
}

internal const val DIRECT_TUNE_TIMEOUT_MS = 2_000L
private const val DIRECT_TUNE_FEEDBACK_MS = 1_500L
private const val DIRECT_TUNE_PLAYBACK_WAIT_MS = 8_000L
private const val MAX_DIRECT_TUNE_DIGITS = 5
private const val PLAYER_SHORTCUT_LONG_PRESS_MS = 600L

/** Re-poll for late-arriving audio/subtitle tracks while the track menu is open and still empty.
 *  20 × 300 ms = 6 s, comfortably past the slowest observed HDR/DTS track report, then it stops. */
private const val TRACK_POLL_MS = 300L
private const val TRACK_POLL_TRIES = 20

internal enum class HudDialog { NONE, AUDIO, SUBS, SPEED, ZOOM, SUB_TIMING, JUMP_BACK, CONTEXT, LIVE_FORMAT }

/** What the top-left channel OSD shows for direct tune: the digits being typed, the channel a number
 *  resolved to, or a failure message. All three render as the same card as the channel OSD. */
private sealed interface TuneOsd {
    data class Entry(val digits: String) : TuneOsd
    data class Tuned(val info: DirectTuneChannelInfo) : TuneOsd
    data class Message(val digits: String, val text: String) : TuneOsd
}

@Composable
fun PlayerHud(
    player: PlaybackEngine,
    onBack: () -> Unit,
    tvAvoMode: Boolean = false,
    tvAvoChannelName: String? = null,
    channelIntro: (@Composable () -> Unit)? = null,
    recentChannelWaitSeconds: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    waitingForRecentChannel: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
    selectingLiveEngine: Boolean = false,
    silentFormatOpening: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
    /** More attempts follow, so an engine error is not shown yet. */
    tryingFormats: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
    openingChannel: kotlinx.coroutines.flow.StateFlow<tv.own.owntv.core.database.entity.ChannelEntity?>? = null,
    requestedLiveFormat: kotlinx.coroutines.flow.StateFlow<ChannelStreamFormat?>? = null,
    onChooseLiveFormat: ((ChannelStreamFormat) -> Unit)? = null,
    /** Try again from the start, in every format; without it Retry asks the engine alone. */
    onRetryLive: (() -> Unit)? = null,
    onPip: (() -> Unit)? = null,
    // Switch to audio-only mode (stops video decode, surfaces the top-bar now-playing bar). Null hides it.
    onAudioMode: (() -> Unit)? = null,
    // Live only, and only once "Record what I'm watching" is switched on in Settings (D3): record the
    // channel already playing, over the connection already open. Null hides the button entirely —
    // the feature does not exist until the user has accepted the one-connection trade-off.
    onRecordThis: (() -> Unit)? = null,
    /** True while that recording is running, so the button can say Stop instead of Record. */
    recordingThis: Boolean = false,
    // True while the shell draws an overlay ABOVE the HUD (e.g. the channel-list overlay). The HUD goes
    // inert: its auto-hide timer pauses and — crucially — it makes no focus requests, so it can't yank
    // D-pad focus off the overlay. The existing dialog guard below covers only the HUD's OWN dialogs;
    // shell-level overlays need this flag. Default false = no behavior change for other callers.
    inert: Boolean = false,
    onChannelUp: (() -> Unit)? = null,
    onChannelDown: (() -> Unit)? = null,
    // Live: open the channel-list overlay (Left while the controls are hidden). Null = not a live channel.
    onOpenChannelList: (() -> Unit)? = null,
    // Live: open the watch-history list (Right while the controls are hidden) — jump straight back to a
    // recent channel without leaving full-screen. Null = not a live channel.
    onOpenHistoryList: (() -> Unit)? = null,
    onOpenGuide: (() -> Unit)? = null,
    // Live rewind / timeshift (catch-up channels). onRewindLive non-null = this live channel can rewind;
    // timeshiftOffsetSec non-null = currently watching that many seconds behind the live edge.
    onRewindLive: (() -> Unit)? = null,
    onForwardLive: (() -> Unit)? = null,
    onGoToLive: (() -> Unit)? = null,
    onScrubLive: ((Int) -> Unit)? = null, // timeline scrub: +sec = back, −sec = toward live
    // The playing channel's guide, for the timeline's programme ticks and the scrub bubble's name.
    liveProgrammes: List<LiveProgramme> = emptyList(),
    // "Go back to…": aim at a point in the archive instead of nudging toward it with rewind. Null =
    // not a catch-up channel. [jumpBackOptions] is read when the list opens so its clock times are
    // computed against the moment the user asked, not the moment the HUD was composed.
    jumpBackOptions: (() -> List<Int>)? = null,
    onJumpBack: ((Long) -> Unit)? = null,
    jumpBackContextKey: Any? = null,
    // Archive depth of the current channel, for the exact-time picker's day/HH:MM bounds.
    jumpBackWindowSec: (() -> Int)? = null,
    // Read as a lambda, not a value: the offset ticks once a second, and taking it as a plain Int?
    // made the shell (the caller) recompose on every tick just to hand it over. Invoked below, so the
    // per-second read lands in the HUD's own scope, which already recomposes with the position clock.
    timeshiftOffsetSec: (() -> Int?)? = null,
    // Direct tune: enter a provider channel number to switch channels. Null = disabled (not live / no channel).
    onTuneToNumber: (suspend (Int) -> DirectTuneResult)? = null,
    // Channel identity key for direct tune: changing this cancels any in-flight submission.
    directTuneContextKey: Long = 0L,
    // Live "compatibility mode": pin this channel to the mpv engine (fixes UHD artifacts / undecodable
    // streams ExoPlayer can't handle). null = not a live channel; true = currently pinned to mpv.
    compatMode: Boolean? = null,
    onToggleCompatMode: (() -> Unit)? = null,
    // VOD engine toggle: switch THIS movie/episode between mpv and ExoPlayer (e.g. to reach tracks only
    // one engine exposes, or to try the other engine on a problem file). null = not a VOD;
    // true = currently playing on ExoPlayer.
    vodOnExo: Boolean? = null,
    onToggleVodEngine: (() -> Unit)? = null,
    // Movie/episode only: open the OpenSubtitles search from the Subtitles dialog (subtitle plan §4).
    // Null for Live TV and when there's no current-item context, which hides the ADD SUBTITLES row.
    onSearchSubtitles: (() -> Unit)? = null,
    // Movie/episode only: pick a local subtitle file (plan §7) — no account needed, same gating.
    onSelectLocalSubtitle: (() -> Unit)? = null,
    // Favorite toggle for the CURRENT item (live channel / movie / series). Null hides the button
    // (no item context). [favorite] = current state — fills the star teal when true.
    favorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    // Live guide card (Before / Now playing / Next for the playing channel) — supplied by the shell
    // (the EPG data lives in LiveViewModel, not the player). Rendered on the right edge whenever the
    // controls are visible, like the top-bar channel card; informational only, never focusable.
    liveEpgCard: (@Composable () -> Unit)? = null,
    // The archive's own wall-clock instant while catch-up/rewind is playing; null means the picture is
    // the present, and only the real clock shows. Drives the second, framed clock at top centre.
    // Lambda for the same reason as [timeshiftOffsetSec]: this instant advances every second too.
    watchingWallMs: (() -> Long?)? = null,
    // Where the archive request on screen sits in its programme. A replay is made of several requests,
    // and none of them says how long it is: the bar follows the programme instead.
    archiveSpan: ArchiveSpan? = null,
    replay: ReplayControls? = null,
    modifier: Modifier = Modifier,
) {

    val compactStart = channelIntro != null || tvAvoMode
    val visibility = remember(directTuneContextKey, compactStart) { PlayerHudVisibility(compactStart) }
    if (tvAvoMode && !visibility.controlsVisible) {
        TvAvoPlayerHud(player, onBack, tvAvoChannelName, directTuneContextKey,
            onChannelUp, onChannelDown, liveEpgCard, recentChannelWaitSeconds, inert, modifier,
            visibility = visibility, compactInformation = channelIntro, waitingForRecentChannel = waitingForRecentChannel,
            selectingLiveEngine = selectingLiveEngine, silentFormatOpening = silentFormatOpening)
        return
    }

    // T14 — nothing that ticks is read in this root scope: with the controls hidden it used to recompose
    // the whole HUD once a second for a position nobody could see. The offset, the archive clock and the
    // position are handed down as lambdas and read by the piece that draws them.
    val timeshiftOffset: () -> Int? = { timeshiftOffsetSec?.invoke() }
    val layoutDirection = LocalLayoutDirection.current
    val isPlaying by player.isPlaying.collectAsStateWithLifecycle()
    val playbackRequested by player.playbackRequested.collectAsStateWithLifecycle()
    val position = player.position.collectAsStateWithLifecycle()
    val engineDuration by player.duration.collectAsStateWithLifecycle()
    val duration = archiveSpan?.lengthMs ?: engineDuration
    val archiveOffsetMs = archiveSpan?.offsetMs ?: 0L
    val buffering by player.buffering.collectAsStateWithLifecycle()
    val opening = openingChannel?.collectAsStateWithLifecycle()?.value
    val reopenWait by (recentChannelWaitSeconds ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0) }).collectAsStateWithLifecycle()
    val reopenPending = waitingForRecentChannel?.collectAsStateWithLifecycle()?.value == true
    val engineError by player.error.collectAsStateWithLifecycle()
    // An attempt that failed with others still to come reads as opening, not as a broken channel.
    val moreAttempts = tryingFormats?.collectAsStateWithLifecycle()?.value == true
    val betweenAttempts = engineError != null && moreAttempts
    val openingPending = selectingLiveEngine || reopenPending || betweenAttempts
    val silentOpening = silentFormatOpening?.collectAsStateWithLifecycle()?.value == true
    val error = engineError.takeUnless { openingPending }
    val errorInfo by player.errorInfo.collectAsStateWithLifecycle()
    val providerBackOff by player.providerBackOff.collectAsStateWithLifecycle()
    val nav by player.nav.collectAsStateWithLifecycle()
    val volume by player.volume.collectAsStateWithLifecycle()
    val videoRes by player.videoRes.collectAsStateWithLifecycle()
    val streamChips by player.streamChips.collectAsStateWithLifecycle()
    val engineChip by player.engineChip.collectAsStateWithLifecycle()
    val audioCount by player.audioCount.collectAsStateWithLifecycle()
    val audioDelayMs by player.audioDelayMs.collectAsStateWithLifecycle()
    val audioDelayRemembered by player.audioDelayRemembered.collectAsStateWithLifecycle()
    val subCount by player.subCount.collectAsStateWithLifecycle()
    val zoomMode by player.zoomMode.collectAsStateWithLifecycle()
    val speed by player.speed.collectAsStateWithLifecycle()
    val isLive = player.isLiveContent
    val switchedToExo = stringResource(CoreR.string.player_switch_exo)
    val switchedToMpv = stringResource(CoreR.string.player_switch_mpv)
    val tuneNotFound = stringResource(CoreR.string.player_channel_not_found)
    val multipleChannels = stringResource(CoreR.string.player_multiple_channels)
    val tuneFailed = stringResource(CoreR.string.player_tune_failed)

    val nextUpTitle by player.nextUpTitle.collectAsStateWithLifecycle()

    var dialog by remember { mutableStateOf(HudDialog.NONE) }
    val playFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val waitingFormatFocus = remember { FocusRequester() }
    val requestedFormat = requestedLiveFormat?.collectAsStateWithLifecycle()?.value
    val liveFormat = requestedFormat ?: (player as? LivePreviewEngine)?.takeIf { it.currentUrl != null }?.let {
        if (it.isHlsStream) ChannelStreamFormat.HLS else ChannelStreamFormat.TS
    }
    val formatLabel = liveFormat?.let { stringResource(if (it == ChannelStreamFormat.TS) R.string.player_live_format_ts else R.string.player_live_format_hls) }
    val formatButtonLabel = if (formatLabel != null) stringResource(R.string.player_live_format_chip, formatLabel)
        else stringResource(R.string.player_live_format)
    val catchFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }

    // Next-episode countdown card (VOD queues only): appears in the last ~30s before the automatic
    // advance (which fires at duration − 8s), counts down to it, and offers Play now / Cancel.
    var autoNextDismissed by remember { mutableStateOf(false) }
    // Re-arm when the queued next episode changes (i.e. after an advance to a new item).
    LaunchedEffect(nextUpTitle, nav.hasNext) { autoNextDismissed = false }
    val msToAdvance: () -> Long = { if (!isLive && duration > 0L) (duration - 8_000L) - position.value else Long.MAX_VALUE }
    val nextCardDue by remember(isLive, duration) { derivedStateOf { msToAdvance() in 0L..30_000L } }
    val currentReplay by rememberUpdatedState(replay)
    LaunchedEffect(replay?.nextTitle) { autoNextDismissed = false }
    val nextProgrammeDue by remember { derivedStateOf { currentReplay?.secondsToNext?.invoke()?.let { it in 0..30 } == true } }
    val showNextProgramme = replay?.nextTitle != null && error == null && nextProgrammeDue && !autoNextDismissed && !inert
    val showNextCard = showNextProgramme || (!isLive && error == null && nav.hasNext && nextUpTitle != null &&
        nextCardDue && !autoNextDismissed)

    var controlsVisible by visibility
    var showInfo by remember { mutableStateOf(false) } // stream technical-info overlay
    // Used only by "Report this stream", which writes the current readout into the playback log (F18).
    val reportContext = androidx.compose.ui.platform.LocalContext.current
    var wakeTick by remember { mutableIntStateOf(0) }
    // When the remote was last used with the controls up; and, for the countdown card, whether it was
    // showing at the last pass and whether it took the focus. Plain holders: nothing redraws on them.
    val lastKeyAt = remember { longArrayOf(0L) }
    val nextCardState = remember { booleanArrayOf(false, false) }
    // The first press of rewind on a live channel opens its archive, and the controls are redrawn for
    // it. The focus goes back to rewind then, not to pause: the second press paused instead of going
    // further back.
    val rewindFocus = remember { FocusRequester() }
    val backToRewind = remember { booleanArrayOf(false) }
    LaunchedEffect(controlsVisible) { if (!controlsVisible) backToRewind[0] = false }

    val hiddenOkPresses = remember { RemoteShortcutPressTracker(PLAYER_SHORTCUT_LONG_PRESS_MS) }
    val forceShow = error != null || dialog != HudDialog.NONE

    // First Back hides the controls (instead of leaving the channel); with the controls already hidden
    // this handler is disabled, so Back falls through to the shell, which exits the player. Also disabled
    // while an error/dialog is up (a dialog handles its own Back; an error should exit).
    BackHandler(enabled = controlsVisible && !forceShow) { controlsVisible = false }
    BackHandler(enabled = showInfo) { showInfo = false }
    // Channel zap (live only): a brief "now watching" card on up/down without revealing the full HUD.
    val canZap = onChannelUp != null && onChannelDown != null
    var channelFlash by remember { mutableIntStateOf(0) }
    var showFlash by remember { mutableStateOf(false) }
    LaunchedEffect(channelFlash) { if (channelFlash > 0) { showFlash = true; delay(3000); showFlash = false } }

    // Engine-switch confirmation toast: a brief "Switched to MPV/ExoPlayer" at the bottom-center when the
    // user flips the engine via the HUD toggle. Mirrors the channel-flash pattern above.
    var engineMsg by remember { mutableStateOf<String?>(null) }
    var engineFlash by remember { mutableIntStateOf(0) }
    LaunchedEffect(engineFlash) { if (engineFlash > 0) { delay(1800); engineMsg = null } }
    // Wrap the engine toggles so a click also surfaces the toast naming the engine we're switching TO.
    val toggleCompat: (() -> Unit)? = onToggleCompatMode?.let { cb -> {
        engineMsg = if (compatMode == true) switchedToExo else switchedToMpv; engineFlash++; cb()
    } }
    val toggleVod: (() -> Unit)? = onToggleVodEngine?.let { cb -> {
        engineMsg = if (vodOnExo == true) switchedToMpv else switchedToExo; engineFlash++; cb()
    } }

    // ---- Direct tune (channel-number entry) ----
    var digitBuffer by remember { mutableStateOf("") }
    var submissionRequest by remember { mutableStateOf<Int?>(null) }
    var submissionTick by remember { mutableIntStateOf(0) }

    var lookupInFlight by remember { mutableStateOf(false) }

    var tuneOsd by remember { mutableStateOf<TuneOsd?>(null) }
    var tuneOsdTick by remember { mutableIntStateOf(0) }

    val digitsActive = digitBuffer.isNotEmpty()

    val cancelDirectTune: () -> Unit = {
        digitBuffer = ""
        submissionRequest = null
        tuneOsd = null
        submissionTick++
        tuneOsdTick++
    }

    val zap: (Int) -> Unit = { d ->
        cancelDirectTune()
        if (compactStart) visibility.showInformation()
        (if (d < 0) onChannelUp else onChannelDown)?.invoke()
        if (!compactStart) channelFlash++
    }

    // Restartable timeout: each new digit restarts the ~2 s window. On expiry, submit.
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isEmpty()) return@LaunchedEffect
        delay(DIRECT_TUNE_TIMEOUT_MS)
        val num = digitBuffer.toIntOrNull()
        digitBuffer = ""
        if (num != null) { submissionRequest = num; submissionTick++ }
        else tuneOsd = null
    }
    // Submission: keyed on the immutable tick so setting submissionRequest=null doesn't cancel us.
    // lookupInFlight covers only the suspend callback, not the result-display period.
    LaunchedEffect(submissionTick) {
        val num = submissionRequest ?: return@LaunchedEffect
        submissionRequest = null
        lookupInFlight = true
        val result = try {
            onTuneToNumber?.invoke(num)
        } finally {
            lookupInFlight = false
        }
        tuneOsd = when (result) {
            is DirectTuneResult.Found -> TuneOsd.Tuned(result.channel)
            is DirectTuneResult.NotFound -> TuneOsd.Message(num.toString(), tuneNotFound)
            is DirectTuneResult.Ambiguous -> TuneOsd.Message(num.toString(), multipleChannels)
            is DirectTuneResult.Failed -> TuneOsd.Message(num.toString(), tuneFailed)
            is DirectTuneResult.Cancelled -> null
            null -> null
        }
        if (tuneOsd != null) tuneOsdTick++
    }
    // Result-feedback expiry, keyed on tuneOsdTick so a new entry invalidates the old timer. A tuned
    // channel holds the OSD until the new stream is actually on screen (the lookup returns the moment
    // playback is KICKED OFF, not when it starts) and then DIRECT_TUNE_FEEDBACK_MS longer.
    LaunchedEffect(tuneOsdTick) {
        when (val osd = tuneOsd) {
            is TuneOsd.Tuned -> {
                if (osd.info.restarted) {
                    withTimeoutOrNull(DIRECT_TUNE_PLAYBACK_WAIT_MS) {
                        // Two phases: the outgoing stream can still report playing for a beat (Stalker/mpv
                        // resolve their URL asynchronously), so wait for the teardown before the start.
                        snapshotFlow { isPlaying && !buffering && error == null }.first { !it }
                        snapshotFlow { (isPlaying && !buffering) || error != null }.first { it }
                    }
                }
                delay(DIRECT_TUNE_FEEDBACK_MS)
                tuneOsd = null
            }
            is TuneOsd.Message -> { delay(DIRECT_TUNE_FEEDBACK_MS); tuneOsd = null }
            is TuneOsd.Entry, null -> Unit
        }
    }
    // Cancellation triggers (CH+/-, D-pad, overlay open, HUD dialog open).
    LaunchedEffect(inert) { if (inert) cancelDirectTune() }
    LaunchedEffect(dialog) { if (dialog != HudDialog.NONE) cancelDirectTune() }
    LaunchedEffect(directTuneContextKey) { if (dialog == HudDialog.LIVE_FORMAT) dialog = HudDialog.NONE }
    // Channel-key cleanup: narrow to pending entry state only. Do not clear timed result feedback
    // from a successful tune that changed the playing channel.
    LaunchedEffect(directTuneContextKey) {
        hiddenOkPresses.cancel()
        if (digitBuffer.isNotEmpty() || submissionRequest != null) {
            digitBuffer = ""
            submissionRequest = null
            submissionTick++
            // Abandoned digits have no timer of their own — drop the card with the entry it belonged to.
            if (tuneOsd is TuneOsd.Entry) tuneOsd = null
        }
    }
    // Back cancels digit entry before it hides/exits controls.
    BackHandler(enabled = digitsActive) { digitBuffer = ""; tuneOsd = null }

    // Only for the "report this stream" button, whose readout is now gathered off the main thread.
    val hudScope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(forceShow, visibility) { if (forceShow) controlsVisible = true }
    LaunchedEffect(visibility, visibility.informationVisible, playbackRequested, buffering, openingPending, error, inert) {
        if (visibility.informationVisible && playbackRequested && !buffering && !openingPending && error == null && !inert) {
            delay(4500)
            visibility.hideInformation()
        }
    }
    LaunchedEffect(controlsVisible, player) { if (controlsVisible) player.refreshStreamChips() }
    DisposableEffect(showInfo, player) {
        if (showInfo) player.refreshStreamChips()
        player.setBitrateTrackingEnabled(showInfo)
        onDispose { player.setBitrateTrackingEnabled(false) }
    }
    // Nothing can be pressed usefully while a stream is still opening, so that wait does not count: the
    // controls used to go away just as the picture came back, and the press meant for the same button
    // then only brought them up again, with the focus on pause.
    val stillOpening = buffering || openingPending
    LaunchedEffect(controlsVisible, wakeTick, forceShow, inert, showInfo, stillOpening) {
        // Don't auto-hide under an overlay — hiding is what triggers the catch-all focus grab below.
        if (controlsVisible && !forceShow && !inert && (!tvAvoMode || !showInfo) && !stillOpening) { delay(4500); controlsVisible = false }
    }
    LaunchedEffect(controlsVisible, openingPending, error, dialog, inert, showNextCard, showInfo, onChooseLiveFormat != null) {
        // Never steal focus while a dialog is open (its rows own it) or while a shell overlay is up
        // (inert — the overlay owns the D-pad); when either closes this re-runs and hands focus back.
        if (dialog != HudDialog.NONE || inert || showInfo) return@LaunchedEffect
        // The next-episode countdown card owns focus while it's up so Play now / Cancel are reachable.
        if (showNextCard) {
            nextCardState[0] = true
            // Not from under a finger: see [NextCardFocus.mayTake].
            while (!NextCardFocus.mayTake(controlsVisible, android.os.SystemClock.elapsedRealtime() - lastKeyAt[0])) delay(200)
            runCatching { nextFocus.requestFocus() }
            nextCardState[1] = true
            return@LaunchedEffect
        }
        val cardLeft = nextCardState[0]
        val cardHadFocus = nextCardState[1]
        nextCardState[0] = false
        nextCardState[1] = false
        // A card that came and went while forward was being pressed leaves the focus where the finger is.
        if (cardLeft && error == null && !openingPending && !NextCardFocus.handsBack(cardHadFocus, controlsVisible)) return@LaunchedEffect
        val target = when {
            !controlsVisible -> catchFocus
            openingPending -> if (onChooseLiveFormat != null) waitingFormatFocus else catchFocus
            error != null -> retryFocus
            backToRewind[0] && onRewindLive != null -> rewindFocus
            else -> playFocus
        }
        repeat(4) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    // The player sits over opaque video (never a glass surface — see Glass.kt), so its HUD buttons
    // stay flat regardless of glass mode: opt out of the DIALOGS default explicitly.
    val remoteShortcuts = LocalRemoteShortcuts.current
    val shortcutsAvailable = remoteShortcuts.enabled && !inert && dialog == HudDialog.NONE && !digitsActive
    val hiddenOkAvailable = !inert && dialog == HudDialog.NONE && !showInfo && !digitsActive
    val shortcutPresses = remember(remoteShortcuts.bindings) {
        RemoteShortcutPressTracker(PLAYER_SHORTCUT_LONG_PRESS_MS)
    }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo, shortcutPresses, shortcutsAvailable, hiddenOkAvailable) {
        if (!shortcutsAvailable) shortcutPresses.cancel()
        if (!hiddenOkAvailable) hiddenOkPresses.cancel()
        if (!shortcutsAvailable && !hiddenOkAvailable) return@LaunchedEffect
        snapshotFlow { windowInfo.isWindowFocused }.collect { focused ->
            if (!focused) {
                shortcutPresses.cancel()
                hiddenOkPresses.cancel()
            }
        }
    }
    val dispatchPlayerShortcut: (RemoteShortcutAction) -> Unit = { action ->
        when (action) {
            RemoteShortcutAction.OPEN_SUBTITLE_CONTROLS -> { controlsVisible = true; dialog = HudDialog.SUBS }
            RemoteShortcutAction.OPEN_AUDIO_CONTROLS -> { controlsVisible = true; dialog = HudDialog.AUDIO }
            RemoteShortcutAction.OPEN_ASPECT_CONTROLS -> { controlsVisible = true; dialog = HudDialog.ZOOM }
            RemoteShortcutAction.TOGGLE_PLAYBACK_INFO -> showInfo = !showInfo
            else -> remoteShortcuts.dispatch(action)
        }
    }
    CompositionLocalProvider(LocalActionSurface provides null) {
    Box(
        modifier = modifier.fillMaxSize()


            .onPreviewKeyEvent { e ->
            val native = e.nativeKeyEvent
            val isOk = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
            // ---- Direct-tune digit capture (before the existing KeyDown guard) ----
            // Number keys are consumed globally here, HUD visible or not: on a TV remote a digit press
            // during live playback can only mean "tune to this channel", and swallowing both KeyDown and
            // KeyUp keeps a half-typed number from leaking into whatever else is focused underneath.
            // onTuneToNumber is null outside fullscreen live (see OwnTVShell), so nothing else is affected.
            if (onTuneToNumber != null && !inert && dialog == HudDialog.NONE) {
                val digit = keyToDigit(e.key)
                if (digit != null) {
                    if (e.type == KeyEventType.KeyUp) {
                        return@onPreviewKeyEvent true
                    }
                    if (e.type == KeyEventType.KeyDown) {
                        // Android marks repeats even when the previous release was lost.
                        if (lookupInFlight || native.repeatCount != 0) {
                            return@onPreviewKeyEvent true
                        }
                        val enteredDigits = digitBuffer + digit
                        tuneOsd = TuneOsd.Entry(enteredDigits)
                        tuneOsdTick++
                        if (enteredDigits.length == MAX_DIRECT_TUNE_DIGITS) {
                            digitBuffer = ""
                            submissionRequest = enteredDigits.toIntOrNull()
                            submissionTick++
                        } else {
                            digitBuffer = enteredDigits
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                // Enter/Center/NumpadEnter: submit immediately while digits are pending.
                if (isOk && e.type == KeyEventType.KeyDown && !lookupInFlight && digitsActive) {
                    if (native.repeatCount == 0) {
                        val num = digitBuffer.toIntOrNull()
                        digitBuffer = ""
                        if (num != null) { submissionRequest = num; submissionTick++ }
                    }
                    return@onPreviewKeyEvent true
                }
            }
            // A dedicated TV channel key belongs to the channel player for the whole session. Handle it
            // before configurable browse shortcuts so an OSD button, an engine handoff, or a paging binding
            // cannot temporarily claim it. KeyUp is swallowed too, keeping the complete press inside the HUD.
            if (canZap && !inert && !showInfo && dialog == HudDialog.NONE && (e.key == Key.ChannelUp || e.key == Key.ChannelDown)) {
                if (e.type == KeyEventType.KeyDown) {
                    zap(if (e.key == Key.ChannelUp) 1 else -1)
                }
                return@onPreviewKeyEvent true
            }
            if (showInfo && player is LivePreviewEngine && e.key == Key.DirectionRight) return@onPreviewKeyEvent false
            // Configured player shortcuts run inside this original, stable preview handler. Direct
            // tune above has first priority, so number keys keep changing live channels fullscreen.
            if (shortcutsAvailable && windowInfo.isWindowFocused) {
                val key = native
                val keyBindings = remoteShortcuts.bindings.filter {
                    it.keyCode == key.keyCode &&
                        it.action != RemoteShortcutAction.PAGE_TOWARD_FIRST &&
                        it.action != RemoteShortcutAction.PAGE_TOWARD_LAST &&
                        it.action != RemoteShortcutAction.JUMP_TO_FIRST &&
                        it.action != RemoteShortcutAction.JUMP_TO_LAST
                }
                if (keyBindings.isNotEmpty()) {
                    when (e.type) {
                        KeyEventType.KeyDown -> {
                            shortcutPresses.press(key.shortcutKey, key.eventTime)
                            return@onPreviewKeyEvent true
                        }
                        KeyEventType.KeyUp -> {
                            val release = shortcutPresses.release(key.shortcutKey, key.eventTime, key.isCanceled)
                            if (release != null) {
                                release.bindingIn(keyBindings)?.let { dispatchPlayerShortcut(it.action) }
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                }
            } else {
                shortcutPresses.cancel()
            }
            // ---- Existing key handling (unchanged, but skip for digit KeyUp already consumed above) ----
            if (onOpenGuide != null && dialog == HudDialog.NONE && e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_GUIDE) {
                if (e.type == KeyEventType.KeyDown) onOpenGuide()
                return@onPreviewKeyEvent true
            }
            // Hidden HUD owns the complete OK gesture, so its release cannot click a newly shown control.
            if (isOk) {
                val key = native.shortcutKey
                val canUseHiddenOk = hiddenOkAvailable && windowInfo.isWindowFocused
                val canStart = canUseHiddenOk && !controlsVisible
                if (canStart || hiddenOkPresses.owns(key)) {
                    when (e.type) {
                        KeyEventType.KeyDown -> if (canStart && native.repeatCount == 0) {
                            hiddenOkPresses.press(key, native.eventTime)
                        }
                        KeyEventType.KeyUp -> {
                            when (hiddenOkPresses.release(key, native.eventTime, native.isCanceled || !canUseHiddenOk)) {
                                RemoteShortcutPressTracker.Release.SHORT -> controlsVisible = true
                                RemoteShortcutPressTracker.Release.LONG -> {
                                    controlsVisible = true
                                    if (!openingPending) dialog = HudDialog.CONTEXT
                                }
                                else -> Unit
                            }
                        }
                        else -> Unit
                    }
                    return@onPreviewKeyEvent true
                }
                if (e.type == KeyEventType.KeyDown && native.repeatCount == 0) hiddenOkPresses.cancel()
            }
            if (inert || dialog != HudDialog.NONE || showInfo) return@onPreviewKeyEvent false
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when {
                // Channel surfing: media prev/next always zap alongside the dedicated CH keys handled
                // above. D-pad Up/Down zap ONLY on live streams while the HUD is hidden (when it's visible,
                // Up/Down navigate the controls) —
                // this is the only way to change channels on remotes without CH keys (e.g. Fire TV).
                //
                // Direction is channel-number order, not list-position order: "up" (CH+, D-pad Up) is
                // always the NEXT channel — further down an ascending list, delta +1 — matching the
                // de facto TV convention (Live Channels, YouTube TV, Pluto TV). All of these keys move
                // the same way; there is deliberately no split between CH+ and D-pad Up. Wrapping is
                // intended: CH-/Down from the first channel lands on the last, and vice versa.
                replay != null && e.key == Key.MediaNext -> { replay.onNext(); true }
                replay != null && e.key == Key.MediaPrevious -> { replay.onPrevious(); true }
                canZap && e.key == Key.MediaNext -> { zap(1); true }
                canZap && e.key == Key.MediaPrevious -> { zap(-1); true }
                canZap && (isLive || compactStart) && (!controlsVisible || openingPending) && !showInfo && e.key == Key.DirectionUp -> { zap(1); true }
                canZap && (isLive || compactStart) && (!controlsVisible || openingPending) && !showInfo && e.key == Key.DirectionDown -> { zap(-1); true }
                // The category list lives at logical Start; history lives at logical End.
                onOpenChannelList != null && !controlsVisible &&
                    e.key.horizontalDirection(layoutDirection) == HorizontalDirection.START -> { onOpenChannelList(); true }
                onOpenGuide != null && !controlsVisible &&
                    e.key.horizontalDirection(layoutDirection) == HorizontalDirection.END -> { onOpenGuide(); true }
                onOpenHistoryList != null && !controlsVisible &&
                    e.key.horizontalDirection(layoutDirection) == HorizontalDirection.END -> { onOpenHistoryList(); true }
                controlsVisible -> { wakeTick++; lastKeyAt[0] = android.os.SystemClock.elapsedRealtime(); false }
                else -> false
            }
        },
    ) {
        if ((!controlsVisible || openingPending) && !showNextCard) {
            Box(
                Modifier.fillMaxSize().focusRequester(catchFocus).focusable()
                    .onKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key != Key.Back) { controlsVisible = true; true } else false },
            )
        }

        // Stream technical info — drawn over everything (and kept up even when the controls auto-hide), so
        // you can read live bitrate/buffer while watching. Toggled from the bottom bar's info button.
        if (showInfo) {
            // The focused diagnostics panel uses the screen height and stays clear of its edges.
            StreamInfoOverlay(player, modifier = Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 20.dp))
        }

        // Top-left OSD stack: the channel card (briefly on a zap, or the freshly tuned channel) plus the
        // direct-tune card, which pushes down under it. Drawn outside the controls-visible block so both
        // zapping and digit entry stay visible with the HUD hidden. With the controls up the unified top
        // strip already names the channel, so only a direct tune — whose card names the channel the stream
        // is still switching to — draws here.
        val tuned = (tuneOsd as? TuneOsd.Tuned)?.info?.takeIf {
            openingChannel == null || (opening != null && it.channelId == opening.id && it.sourceId == opening.sourceId)
        }
        Column(
            modifier = Modifier.align(Alignment.TopStart)
                .padding(start = 28.dp, top = if (controlsVisible) 92.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!compactStart && isLive && (tuned != null || (showFlash && !controlsVisible))) {
                // A fresh tune drives the card from the lookup result, not player metadata: the Stalker and
                // mpv paths publish their metadata after an async resolve, which would show the old channel.
                if (tuned != null) {
                    ChannelOsdCard(title = tuned.name, subtitle = tuned.number?.let { stringResource(CoreR.string.player_channel_number, it) }, logoUrl = tuned.logoUrl)
                } else if (opening != null) {
                    ChannelOsdCard(title = opening.name,
                        subtitle = opening.number?.let { stringResource(CoreR.string.player_channel_number, it) },
                        logoUrl = opening.logoUrl)
                } else if (openingChannel == null) {
                    ChannelCard(player)
                }
            }
            when (val osd = tuneOsd) {
                is TuneOsd.Entry -> ChannelNumberCard(osd.digits)
                is TuneOsd.Message -> ChannelNumberCard(osd.digits, error = osd.text)
                is TuneOsd.Tuned, null -> Unit
            }
        }

        // Channel playback keeps supplementary information behind OK; recordings continue unchanged.
        // Non-channel playback retains the existing always-visible recording badge.
        if (!compactStart || controlsVisible) RecordingBadge(modifier = Modifier.align(Alignment.TopEnd))

        if (visibility.informationVisible && !inert && error == null) {
            Box(Modifier.align(Alignment.BottomStart).padding(28.dp)) { channelIntro?.invoke() }
        }

        if (controlsVisible) {
            // Scrims: a FLAT semi-transparent panel behind the controls, feathered to transparent only at
            // the inner edge. A pure gradient faded out exactly where the chips and the Now/Next text sit,
            // so those washed out on bright scenes; a hard-edged band would instead draw a visible seam
            // across the picture. The colour stops give the panel first, then the feather.
            Box(Modifier.align(Alignment.TopStart).fillMaxWidth().height(210.dp)
                .gradientWash(
                    vertical = true,
                    0.0f to Color.Black.copy(alpha = 0.72f),
                    0.5f to Color.Black.copy(alpha = 0.68f),
                    1.0f to Color.Transparent,
                ))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(260.dp)
                .gradientWash(
                    vertical = true,
                    0.0f to Color.Transparent,
                    0.45f to Color.Black.copy(alpha = 0.68f),
                    1.0f to Color.Black.copy(alpha = 0.78f),
                ))

            // The active engine (MPV/EXO) leads the mini chips so users can always tell which player is on.
            // One unified strip: back · logo · chips-over-channel-name · Now/Next guide. The channel name
            // used to be drawn twice (here and in a floating card below), with the guide stranded on the
            // right edge — that space belongs to the history list now.
            TopBar(
                player, isLive, listOfNotNull(engineChip) + streamChips.ifEmpty { listOfNotNull(videoRes) }, duration, onBack,
                programmeTitle = replay?.title,
                modifier = Modifier.align(Alignment.TopStart),
                trailing = if (error == null) liveEpgCard else null,
                // Hidden behind an error overlay along with the rest of the chrome: a clock ticking
                // over a failure message just draws the eye to the wrong thing.
                centre = if (error == null) {
                    { PlayerClock(watchingMs = watchingWallMs?.invoke()) }
                } else null,
            )

            // Hide the transport (play/seek/prev/next) and bottom bar while an error is up — the error
            // overlay owns the screen with its own Retry, so the play/rewind/forward must not show behind it.
            if (error == null && !openingPending) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CenterControls(player, nav, playbackRequested, isLive,
                        onRewindLive?.let { rewind -> { backToRewind[0] = true; rewind() } },
                        onForwardLive?.let { forward -> { backToRewind[0] = false; forward() } },
                        timeshiftOffset, playFocus, replay = replay, rewindFocus = rewindFocus)

                }

                val reportDuration = duration.takeIf { it > 0 }?.let { formatTime(it) }
                val reportSavedMessage = stringResource(CoreR.string.player_report_saved)

                BottomBar(
                    player = player, isLive = isLive, position = { position.value + archiveOffsetMs }, duration = duration,
                    archiveOffsetMs = archiveOffsetMs,
                    volume = volume, audioCount = audioCount, subCount = subCount, zoomChanged = zoomMode != player.startZoom,
                    speedLabel = formatSpeed(speed),
                    scrubContextKey = directTuneContextKey, scrubWindowSec = jumpBackWindowSec,
                    onScrubLive = onScrubLive, timeshiftOffset = timeshiftOffset, onGoToLive = onGoToLive,
                    liveProgrammes = liveProgrammes,
                    onOpenJumpBack = if (onJumpBack != null) { { dialog = HudDialog.JUMP_BACK } } else null,
                    onRestartProgramme = onJumpBack,
                    compatMode = compatMode, onToggleCompatMode = toggleCompat,
                    vodOnExo = vodOnExo, onToggleVodEngine = toggleVod,
                    onInfo = { showInfo = !showInfo }, infoOn = showInfo,
                    onReport = {
                        val meta = player.currentMeta.value
                        // The readout is gathered on the player's own thread now (A-F2), so the report is
                        // Read at the press, not per tick.
                        val reportPosition = tv.own.owntv.ui.components.formatTimestamp(reportContext.resources, position.value)
                        hudScope.launch {
                            val snapshot = buildString {
                                appendLine(player.streamInfo().joinToString("\n") { (k, v) -> "  $k: $v" })
                                appendLine("  position: $reportPosition${reportDuration?.let { " / $it" }.orEmpty()}")
                            }
                            PlaybackErrorLog.report(
                                context = reportContext,
                                engine = engineChip ?: "?",
                                live = isLive,
                                title = meta.title,
                                snapshot = snapshot,
                            )
                        }
                        engineMsg = reportSavedMessage
                        engineFlash++
                    },
                    favorite = favorite, onToggleFavorite = onToggleFavorite,
                    onOpenDialog = { dialog = it }, onPip = onPip, onAudioMode = onAudioMode,
                    liveFormatLabel = formatButtonLabel.takeIf { onChooseLiveFormat != null },
                    onRecordThis = onRecordThis, recordingThis = recordingThis, onBack = onBack,
                    modifier = Modifier.align(Alignment.BottomStart),
                )
            }
        }



        // Next-episode countdown card (VOD queue only) — surfaces the automatic advance with Play now /
        // Cancel. Shown independently of the main controls so it appears even after they auto-hide.
        if (showNextCard) {
            if (showNextProgramme) NextEpisodeCard(
                seconds = { replay.secondsToNext()?.coerceIn(0, 30) ?: 0 },
                title = replay.nextTitle.orEmpty(),
                playFocus = nextFocus,
                onPlayNow = { autoNextDismissed = true; replay.onNext() },
                onCancel = { autoNextDismissed = true; replay.onStay() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = 120.dp),
                programme = true,
            ) else NextEpisodeCard(
                seconds = { ((msToAdvance() + 999L) / 1000L).toInt().coerceIn(0, 30) },
                title = nextUpTitle ?: "",
                playFocus = nextFocus,
                onPlayNow = { autoNextDismissed = true; player.next() },
                onCancel = { autoNextDismissed = true; player.cancelAutoNext() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = 120.dp),
            )
        }

        // Engine-switch confirmation toast (bottom-center, semi-transparent) — shown briefly after the
        // user flips the engine via the HUD's MPV/EXO toggle.
        engineMsg?.let { msg ->
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    msg,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        // Status overlay (always shown).
        when {
            error != null -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(CoreR.string.player_playback_error), style = MaterialTheme.typography.titleLarge, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(error.displayText(), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center)
                // Structured technical detail so a user can report the real cause without adb/logcat:
                // plain reason → media spec (codec • resolution • decoder) → raw engine/codec line.
                errorInfo?.let { info ->
                    info.reason?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it.displayText(), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.92f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(0.8f))
                    }
                    info.spec?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it.displayText(), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.55f), textAlign = TextAlign.Center)
                    }
                    info.raw?.takeIf { it.isNotBlank() }?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(CoreR.string.player_raw_error, it), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(0.8f))
                    }
                }
                // A playback failure cannot identify which recording owns a competing provider
                // session. Keep retry independent of recording controls until that ownership is known.
                Spacer(Modifier.height(18.dp))
                OwnTVButton(stringResource(CoreR.string.common_retry), onClick = {
                    if (!selectingLiveEngine && waitingForRecentChannel?.value != true) {
                        if (onRetryLive != null && requestedFormat != null) onRetryLive()
                        else player.retry()
                    }
                }, icon = OwnTVIcon.PLAY, modifier = Modifier.focusRequester(retryFocus))
                if (onChooseLiveFormat != null) {
                    Spacer(Modifier.height(8.dp))
                    OwnTVButton(formatButtonLabel, onClick = { dialog = HudDialog.LIVE_FORMAT })
                }
            }
            // A provider wait looks like loading, because that is what it is: the channel is queued behind
            // the panel's own countdown and the engine re-asks by itself. The line under the spinner says
            // why nothing is happening yet, so nobody reaches for Retry (or thinks the channel is dead).
            (buffering || openingPending) && !silentOpening -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                OwnTVSpinner(sizeDp = 56)
                if (reopenPending && reopenWait > 0) {
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(tv.own.owntv.R.string.player_reopen_wait, reopenWait), color = Color.White)
                } else if (providerBackOff != null) providerBackOff?.let { wait ->
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(
                            CoreR.string.player_provider_retry_after,
                            wait.httpCode,
                            wait.message ?: stringResource(CoreR.string.player_provider_busy),
                            wait.secondsLeft,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(0.7f),
                    )
                } else {
                    Spacer(Modifier.height(14.dp))
                    val session = PlaybackSessionDiagnostics.state.collectAsStateWithLifecycle().value
                    val title = opening?.name
                        ?: player.currentMeta.collectAsStateWithLifecycle().value.title
                    Text(if (requestedFormat != null && formatLabel != null) stringResource(R.string.player_live_format_opening, formatLabel)
                        else if (title.isNullOrBlank()) stringResource(tv.own.owntv.R.string.player_loading_stream)
                        else stringResource(if (opening != null && session.channelId == opening.id && session.sourceId == opening.sourceId &&
                            session.switchReason == PlaybackSessionDiagnostics.SwitchReason.ALTERNATIVE_VERSION)
                            tv.own.owntv.R.string.ui_alternative_channel else tv.own.owntv.R.string.ui_connecting_channel, title), color = Color.White)
                }
            }
        }
        if (openingPending && controlsVisible && onChooseLiveFormat != null) {
            OwnTVButton(stringResource(R.string.player_live_format), onClick = { dialog = HudDialog.LIVE_FORMAT },
                modifier = Modifier.align(Alignment.BottomEnd).padding(28.dp).focusRequester(waitingFormatFocus))
        }
    }
    } // CompositionLocalProvider

    when (dialog) {
        // Track lists are SNAPSHOT once when the dialog opens (re-polled only while still empty —
        // heavy HDR/DTS streams report their tracks late). Reading player.xxxTracks() directly in
        // composition handed the dialog a fresh list on every HUD recomposition, endlessly rebuilding
        // the rows and losing/yanking D-pad focus.
        //
        // The re-poll is BOUNDED: a stream that genuinely has no such track (most radio channels have
        // no subtitles) would otherwise wake the CPU every 300 ms for as long as the menu stays open.
        // Tracks that arrive later than TRACK_POLL_TRIES × 300 ms have never been observed.
        HudDialog.AUDIO -> {
            var audioTracks by remember { mutableStateOf(player.audioTracks()) }
            LaunchedEffect(Unit) {
                repeat(TRACK_POLL_TRIES) {
                    if (audioTracks.isNotEmpty()) return@LaunchedEffect
                    delay(TRACK_POLL_MS)
                    audioTracks = player.audioTracks()
                }
            }
            TrackDialog(
                stringResource(CoreR.string.player_audio_track), audioTracks,
                onSelect = { player.selectAudio(it.mpvId); dialog = HudDialog.NONE }, onOff = null,
                onDismiss = { dialog = HudDialog.NONE },
                // A/V-sync nudge wherever the engine can actually shift audio: mpv, VOD *and* live (a live
                // stream can arrive with the provider's own drift baked in). Hidden on ExoPlayer (F19e).
                audioDelayMs = if (player.audioDelayAvailable()) audioDelayMs else null,
                onAdjustAudioDelay = if (player.audioDelayAvailable()) ({ d -> player.adjustAudioDelay(d) }) else null,
                audioDelayRemembered = audioDelayRemembered,
                onToggleRememberAudioDelay = if (player.audioDelayAvailable()) ({ player.toggleRememberAudioDelay() }) else null,
            )
        }
        HudDialog.SUBS -> {
            var subTracks by remember { mutableStateOf(player.textTracks()) }
            LaunchedEffect(Unit) {
                repeat(TRACK_POLL_TRIES) {
                    if (subTracks.isNotEmpty()) return@LaunchedEffect
                    delay(TRACK_POLL_MS)
                    subTracks = player.textTracks()
                }
            }
            TrackDialog(
                stringResource(CoreR.string.player_subtitles), subTracks,
                onSelect = { player.selectSubtitle(it.mpvId); dialog = HudDialog.NONE },
                onOff = { player.disableSubtitles(); dialog = HudDialog.NONE },
                onDismiss = { dialog = HudDialog.NONE },
                onSearchSubtitles = onSearchSubtitles?.let { open -> { dialog = HudDialog.NONE; open() } },
                onSelectLocalSubtitle = onSelectLocalSubtitle?.let { open -> { dialog = HudDialog.NONE; open() } },
                // Subtitle timing (plan §8): only when adjustment applies to the ACTIVE subtitle on the
                // current engine (any mpv text sub; external side-loads on ExoPlayer).
                onSubtitleTiming = if (player.subtitleTimingAvailable()) ({ dialog = HudDialog.SUB_TIMING }) else null,
            )
        }
        HudDialog.SUB_TIMING -> SubtitleTimingDialog(player, onDismiss = { dialog = HudDialog.NONE })
        HudDialog.SPEED -> SpeedDialog(current = speed, onSelect = { player.setSpeed(it); dialog = HudDialog.NONE }, onDismiss = { dialog = HudDialog.NONE })
        HudDialog.ZOOM -> ZoomDialog(current = zoomMode, onSelect = { player.setZoomModeByUser(it); dialog = HudDialog.NONE }, onDismiss = { dialog = HudDialog.NONE })
        // "Go back to…". The options are read here, as the list opens, so the clock times shown are
        // relative to the moment the user asked rather than to when the HUD was first composed.
        HudDialog.JUMP_BACK -> {
            val owner = remember { jumpBackContextKey }
            val confirm = remember { onJumpBack }
            LaunchedEffect(jumpBackContextKey) {
                if (owner != jumpBackContextKey) dialog = HudDialog.NONE
            }
            val options = remember { jumpBackOptions?.invoke().orEmpty() }
            val windowSec = remember { jumpBackWindowSec?.invoke() ?: 0 }
            if (options.isEmpty()) {
                dialog = HudDialog.NONE
            } else {
                tv.own.owntv.features.live.CatchupJumpDialog(
                    title = stringResource(CoreR.string.content_catchup_jump),
                    offsetsSec = options,
                    windowSec = windowSec,
                    onPick = { dialog = HudDialog.NONE; if (owner == jumpBackContextKey) confirm?.invoke(it) },
                    onDismiss = { dialog = HudDialog.NONE },
                )
            }
        }
        HudDialog.CONTEXT -> PlayerContextDialog(
            onDismiss = { dialog = HudDialog.NONE },
            onGuide = onOpenGuide?.let { open -> { dialog = HudDialog.NONE; open() } },
            onChannels = onOpenChannelList?.let { open -> { dialog = HudDialog.NONE; open() } },
            onGoLive = if (onScrubLive != null) onGoToLive?.let { live -> { dialog = HudDialog.NONE; live() } } else null,
            onAudio = { dialog = HudDialog.AUDIO },
            onSubtitles = { dialog = HudDialog.SUBS },
            onInfo = { dialog = HudDialog.NONE; showInfo = true },
        )
        HudDialog.LIVE_FORMAT -> tv.own.owntv.features.settings.PickerDialog(
            title = stringResource(R.string.player_live_format),
            options = listOf(
                ChannelStreamFormat.HLS.name to stringResource(R.string.player_live_format_hls),
                ChannelStreamFormat.TS.name to stringResource(R.string.player_live_format_ts),
            ),
            selected = liveFormat?.name.orEmpty(),
            onSelect = { value ->
                dialog = HudDialog.NONE
                val format = ChannelStreamFormat.valueOf(value)
                if (format != liveFormat || openingPending || error != null) onChooseLiveFormat?.invoke(format)
            },
            onDismiss = { dialog = HudDialog.NONE },
        )
        HudDialog.NONE -> Unit
    }
}
