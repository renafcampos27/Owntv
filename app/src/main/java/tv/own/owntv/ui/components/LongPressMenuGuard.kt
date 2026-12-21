package tv.own.owntv.ui.components

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo

/** Forward only activation presses that started inside this dialog. */
internal class DialogActivationGuard {
    private var accepted: RemoteShortcutKey? = null

    fun forwardDown(key: RemoteShortcutKey, repeatCount: Int): Boolean {
        if (repeatCount == 0) accepted = key
        return accepted == key
    }

    fun forwardUp(key: RemoteShortcutKey, cancelled: Boolean): Boolean {
        if (accepted != key) return false
        accepted = null
        return !cancelled
    }

    fun clear() { accepted = null }
}

fun Modifier.longPressMenuGuard(): Modifier = composed {
    val guard = remember { DialogActivationGuard() }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo, guard) {
        snapshotFlow { windowInfo.isWindowFocused }.collect { focused ->
            if (!focused) guard.clear()
        }
    }
    onPreviewKeyEvent { e ->
        if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) {
            return@onPreviewKeyEvent false
        }
        if (!windowInfo.isWindowFocused) {
            guard.clear()
            return@onPreviewKeyEvent true
        }
        val native = e.nativeKeyEvent
        when (e.type) {
            KeyEventType.KeyDown -> !guard.forwardDown(native.shortcutKey, native.repeatCount)
            KeyEventType.KeyUp -> !guard.forwardUp(native.shortcutKey, native.isCanceled)
            else -> false
        }
    }
}
