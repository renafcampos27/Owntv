package tv.own.owntv.ui.components

internal enum class ChannelPressAction { PLAY, VERSIONS, MENU }

/** A medium hold is resolved on release, so it cannot steal the three-second menu gesture. */
internal class ChannelPressGesture {
    private var startedAt: Long? = null
    private var remoteKey: RemoteShortcutKey? = null
    private var menuDelivered = false

    fun begin(now: Long, key: RemoteShortcutKey? = null, repeatCount: Int = 0): Boolean {
        if (repeatCount != 0) return false
        // A fresh key-down can replace a remote press whose key-up was lost.
        if (startedAt != null && (key == null || remoteKey == null || key == remoteKey)) return false
        startedAt = now
        remoteKey = key
        menuDelivered = false
        return true
    }

    fun ownsKey(key: RemoteShortcutKey): Boolean = remoteKey == key

    fun menuDeadline(): ChannelPressAction? {
        if (startedAt == null || menuDelivered) return null
        menuDelivered = true
        return ChannelPressAction.MENU
    }

    fun release(now: Long): ChannelPressAction? {
        val start = startedAt ?: return null
        val delivered = menuDelivered
        cancel()
        if (delivered) return null
        return when ((now - start).coerceAtLeast(0)) {
            in 0 until VERSIONS_MS -> ChannelPressAction.PLAY
            in VERSIONS_MS until MENU_MS -> ChannelPressAction.VERSIONS
            else -> ChannelPressAction.MENU
        }
    }

    fun cancel() {
        startedAt = null
        remoteKey = null
        menuDelivered = false
    }

    companion object {
        const val VERSIONS_MS = 2_000L
        const val MENU_MS = 3_000L
    }
}
