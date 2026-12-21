package tv.own.owntv.ui.components

import android.os.SystemClock
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class ChannelPressStage {
    IDLE,
    HOLDING_TO_VERSIONS,
    VERSIONS_THRESHOLD,
    MENU_THRESHOLD,
}

/** Shared touch/remote timings; cancellation and repeats never play the channel on release. */
internal fun Modifier.channelPressInput(
    interaction: MutableInteractionSource,
    enabled: Boolean,
    selected: Boolean,
    onPlay: () -> Unit,
    onVersions: () -> Unit,
    onMenu: () -> Unit,
    onProgress: ((progress: Float, elapsedMs: Long, stage: ChannelPressStage) -> Unit)? = null,
): Modifier = composed {
    val play by rememberUpdatedState(onPlay)
    val versions by rememberUpdatedState(onVersions)
    val menu by rememberUpdatedState(onMenu)
    val progressCallback by rememberUpdatedState(onProgress)
    val scope = rememberCoroutineScope()
    val windowInfo = LocalWindowInfo.current
    val gesture = remember { ChannelPressGesture() }
    val pending = remember { ChannelPressPending() }
    fun dispatch(action: ChannelPressAction?) {
        when (action) {
            ChannelPressAction.PLAY -> play()
            ChannelPressAction.VERSIONS -> versions()
            ChannelPressAction.MENU -> menu()
            null -> Unit
        }
    }
    fun clearPressFeedback(cancelled: Boolean) {
        pending.timer?.cancel()
        pending.timer = null
        progressCallback?.invoke(0f, 0L, ChannelPressStage.IDLE)
        pending.press?.let {
            interaction.tryEmit(if (cancelled) PressInteraction.Cancel(it) else PressInteraction.Release(it))
        }
        pending.press = null
    }
    fun finish(cancelled: Boolean, now: Long = SystemClock.uptimeMillis()) {
        clearPressFeedback(cancelled)
        if (cancelled) gesture.cancel() else dispatch(gesture.release(now))
    }
    fun begin(now: Long, position: Offset, key: RemoteShortcutKey? = null, repeatCount: Int = 0): PressInteraction.Press? {
        if (!gesture.begin(now, key, repeatCount)) return null
        if (pending.press != null) clearPressFeedback(cancelled = true)
        val press = PressInteraction.Press(position).also { interaction.tryEmit(it) }
        pending.press = press
        pending.timer = scope.launch {
            if (key != null) launch {
                snapshotFlow { windowInfo.isWindowFocused }.first { !it }
                if (pending.press === press) finish(cancelled = true)
            }
            while (true) {
                if (pending.press !== press) break
                if (key != null && !windowInfo.isWindowFocused) {
                    finish(cancelled = true)
                    break
                }
                val current = SystemClock.uptimeMillis()
                val elapsed = (current - now).coerceAtLeast(0L)
                val progress = (elapsed.toFloat() / ChannelPressGesture.MENU_MS).coerceIn(0f, 1f)
                val stage = stageForElapsed(elapsed)
                progressCallback?.invoke(progress, elapsed, stage)
                if (elapsed >= ChannelPressGesture.MENU_MS) {
                    dispatch(gesture.menuDeadline())
                    break
                }
                delay(32L)
            }
        }
        return press
    }
    DisposableEffect(enabled, interaction, windowInfo) { onDispose { finish(cancelled = true) } }

    semantics(mergeDescendants = true) {
        role = Role.Button
        this.selected = selected
        if (!enabled) disabled()
        onClick { if (enabled) play(); enabled }
        onLongClick { if (enabled) menu(); enabled }
    }.onPreviewKeyEvent { event ->
        val activation = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar
        if (!activation || !enabled) false
        else {
            if (!windowInfo.isWindowFocused) {
                finish(cancelled = true)
            } else {
                val native = event.nativeKeyEvent
                val key = native.shortcutKey
                when (event.type) {
                    KeyEventType.KeyDown -> begin(native.eventTime, Offset.Zero, key, native.repeatCount)
                    KeyEventType.KeyUp -> if (gesture.ownsKey(key)) finish(native.isCanceled, native.eventTime)
                    else -> Unit
                }
            }
            true
        }
    }.onFocusChanged { if (!it.isFocused) finish(cancelled = true) }
        .focusable(enabled, interaction)
        .pointerInput(enabled, interaction) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val press = begin(SystemClock.uptimeMillis(), down.position)
                try {
                    val up = waitForUpOrCancellation()
                    up?.consume()
                    if (press != null && pending.press === press) finish(cancelled = up == null)
                } finally {
                    if (press != null && pending.press === press) finish(cancelled = true)
                }
            }
        }
}

private class ChannelPressPending {
    var timer: Job? = null
    var press: PressInteraction.Press? = null
}

internal fun stageForElapsed(elapsedMs: Long): ChannelPressStage = when {
    elapsedMs >= ChannelPressGesture.MENU_MS -> ChannelPressStage.MENU_THRESHOLD
    elapsedMs >= ChannelPressGesture.VERSIONS_MS -> ChannelPressStage.VERSIONS_THRESHOLD
    elapsedMs > 0L -> ChannelPressStage.HOLDING_TO_VERSIONS
    else -> ChannelPressStage.IDLE
}
