package tv.own.owntv.features.shell

import tv.own.owntv.core.settings.EpgAutoRefresh
import tv.own.owntv.core.settings.EpgRefresh

/** A guide nobody configured follows the default its settings row already shows. */
internal fun epgRefreshFor(modes: Map<Long, EpgRefresh>, sourceId: Long): EpgRefresh = modes[sourceId] ?: EpgRefresh.DEFAULT

internal fun shouldRefreshEpg(refresh: EpgRefresh, lastSyncAt: Long?, now: Long, includeStartup: Boolean): Boolean =
    when (refresh.mode) {
        EpgAutoRefresh.OFF -> false
        EpgAutoRefresh.STARTUP -> includeStartup
        // MANUAL's threshold is its day count; every other mode carries its own.
        else -> (now - (lastSyncAt ?: 0L)) >= (refresh.thresholdMs ?: Long.MAX_VALUE)
    }
