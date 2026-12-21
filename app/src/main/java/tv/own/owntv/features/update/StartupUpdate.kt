package tv.own.owntv.features.update

import android.content.Context
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tv.own.owntv.core.settings.SettingsRepository
import tv.own.owntv.core.update.UpdateManager

private const val CHECK_INTERVAL_MS = 15L * 24 * 60 * 60 * 1000
private const val LAST_CHECK = "last_startup_check_ms"

internal fun startupCheckDue(lastMs: Long, nowMs: Long): Boolean =
    lastMs <= 0 || lastMs > nowMs || nowMs - lastMs >= CHECK_INTERVAL_MS

internal suspend fun checkForUpdateAtStartup(
    context: Context,
    lifecycle: Lifecycle,
    settings: SettingsRepository,
    manager: UpdateManager,
) {
    if (!settings.updateCheckOnStart.first()) return
    val prefs = context.getSharedPreferences("automatic_updates", Context.MODE_PRIVATE)
    val last = withContext(Dispatchers.IO) { prefs.getLong(LAST_CHECK, 0L) }
    lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
    val now = System.currentTimeMillis()
    if (!startupCheckDue(last, now)) return
    val before = manager.state.value
    if (before == UpdateManager.State.Checking) return
    manager.check(automatic = true)
    // A server deadline or an update already in progress can veto a new check.
    if (manager.state.value !== before) prefs.edit().putLong(LAST_CHECK, now).apply()
}
