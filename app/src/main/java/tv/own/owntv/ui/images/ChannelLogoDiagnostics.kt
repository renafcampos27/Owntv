package tv.own.owntv.ui.images

import android.os.SystemClock
import tv.own.owntv.player.LiveDiagnosticsLog

/** One entry per failure category and origin per minute while detailed diagnostics are enabled. */
internal class ChannelLogoDiagnostics(
    private val enabled: () -> Boolean = { LiveDiagnosticsLog.enabled },
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val emit: (String) -> Unit = { LiveDiagnosticsLog.event(it) },
) {
    enum class Failure { REQUEST, NETWORK, DNS, TLS, TIMEOUT, HTTP, HTTP_RETRY, SIZE, DECODE, STORAGE }

    private val lastEvents = LongArray(Failure.entries.size * 2) { -1L }
    private val suppressed = IntArray(lastEvents.size)

    fun record(failure: Failure, background: Boolean, httpStatus: Int? = null) {
        if (!enabled()) return
        synchronized(this) {
            val index = failure.ordinal * 2 + if (background) 1 else 0
            val now = elapsedMs()
            val last = lastEvents[index]
            if (last >= 0 && now - last < 60_000L) {
                suppressed[index]++
                return
            }
            // Only fixed categories and protocol status reach the exported report.
            emit("channel_logo_failure reason=$failure background=$background http=$httpStatus suppressed=${suppressed[index]}")
            lastEvents[index] = now
            suppressed[index] = 0
        }
    }
}
