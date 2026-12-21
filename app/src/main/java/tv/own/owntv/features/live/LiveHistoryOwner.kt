package tv.own.owntv.features.live

import kotlinx.coroutines.delay

/** Revalidate the original viewer after the zap delay. Never transfer a pending write to a new profile. */
internal suspend fun liveHistoryOwner(owner: Long, delayMs: Long, activeProfile: suspend () -> Long?): Long? {
    if (owner < 0) return null
    delay(delayMs)
    return owner.takeIf { activeProfile() == it }
}
