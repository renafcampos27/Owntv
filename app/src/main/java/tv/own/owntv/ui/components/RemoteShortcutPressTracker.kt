package tv.own.owntv.ui.components

import android.view.KeyEvent
import tv.own.owntv.core.settings.RemoteShortcutBinding
import tv.own.owntv.core.settings.RemoteShortcutPress

internal data class RemoteShortcutKey(val deviceId: Int, val keyCode: Int, val downTime: Long)

internal val KeyEvent.shortcutKey: RemoteShortcutKey
    get() = RemoteShortcutKey(deviceId, keyCode, downTime)

/** Repeated key-down events keep the same press. A new press can replace one whose release was lost. */
internal class RemoteShortcutPressTracker(private val longPressMs: Long) {
    private var active: RemoteShortcutKey? = null
    private var abandoned: RemoteShortcutKey? = null
    private var pressedAt = 0L

    fun press(key: RemoteShortcutKey, eventTime: Long) {
        if (active == key || abandoned == key) return
        abandoned = null
        active = key
        pressedAt = eventTime
    }

    fun release(key: RemoteShortcutKey, eventTime: Long, cancelled: Boolean): Release? {
        if (abandoned == key) {
            abandoned = null
            return Release.CANCELLED
        }
        if (active != key) return null
        active = null
        return when {
            cancelled -> Release.CANCELLED
            eventTime - pressedAt >= longPressMs -> Release.LONG
            else -> Release.SHORT
        }
    }

    fun isTracking(key: RemoteShortcutKey): Boolean = active == key
    fun owns(key: RemoteShortcutKey): Boolean = active == key || abandoned == key

    /** A repeat after regaining focus must not revive the interrupted press. */
    fun cancel() {
        if (active != null) abandoned = active
        active = null
    }

    enum class Release {
        SHORT, LONG, CANCELLED;

        fun bindingIn(bindings: List<RemoteShortcutBinding>): RemoteShortcutBinding? = when (this) {
            SHORT -> bindings.firstOrNull { it.press == RemoteShortcutPress.SHORT }
            LONG -> bindings.firstOrNull { it.press == RemoteShortcutPress.LONG }
                ?: bindings.firstOrNull { it.press == RemoteShortcutPress.SHORT }
            CANCELLED -> null
        }
    }
}
