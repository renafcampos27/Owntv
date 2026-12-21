package tv.own.owntv.features.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.model.HlsSupport
import tv.own.owntv.core.model.SourceType
import tv.own.owntv.core.parser.HlsProbe
import tv.own.owntv.core.parser.HlsTest
import tv.own.owntv.core.repository.connectionConfigurationKey

/** Match the Xtream account and User-Agent used by the probe. Password whitespace is significant. */
internal fun SourceEntity.hlsProbeKey(): String? {
    if (type != SourceType.XTREAM) return null
    return copy(
        url = url.trim(),
        username = username.orEmpty().trim(),
        password = password.orEmpty(),
        userAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() },
        httpReferer = null, // XtreamClient's probe sends the User-Agent, not the playback Referer.
    ).connectionConfigurationKey()
}

internal fun HlsTest.provenSupport(): HlsSupport? = when (probe) {
    HlsProbe.Served -> HlsSupport.SUPPORTED
    is HlsProbe.NotServed -> HlsSupport.UNSUPPORTED
    else -> null
}

/** An old response, including a failure, cannot publish after its form changes or closes. */
internal suspend fun runCurrentHlsProbe(
    isCurrent: () -> Boolean,
    probe: suspend () -> HlsTest,
): Result<HlsTest>? {
    if (!isCurrent()) return null
    val result = try {
        Result.success(probe())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
    currentCoroutineContext().ensureActive()
    return result.takeIf { isCurrent() }
}
