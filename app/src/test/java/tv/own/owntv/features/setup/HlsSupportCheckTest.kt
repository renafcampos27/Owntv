package tv.own.owntv.features.setup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.model.HlsSupport
import tv.own.owntv.core.model.SourceType
import tv.own.owntv.core.parser.HlsInconclusiveReason
import tv.own.owntv.core.parser.HlsNotServedReason
import tv.own.owntv.core.parser.HlsProbe
import tv.own.owntv.core.parser.HlsTest

class HlsSupportCheckTest {
    private val saved = SourceEntity(
        id = 1L, name = "Test playlist", type = SourceType.XTREAM,
        url = "https://example.invalid", username = "fixture-user", password = "fixture-pass",
        userAgent = "Fixture/1",
    )
    private val served = HlsTest(declared = false, probe = HlsProbe.Served)

    @Test fun draftUserAgentCannotMatchTheSavedPlaylistUntilItIsSaved() {
        val draft = saved.copy(userAgent = "Fixture/2")
        val tested = draft.hlsProbeKey()
        assertNotEquals(tested, saved.hlsProbeKey())
        assertEquals(tested, saved.copy(userAgent = "Fixture/2").hlsProbeKey())
        assertNotEquals(tested, saved.copy(userAgent = "Fixture/3").hlsProbeKey())
    }

    @Test fun identityNormalizesFormWhitespaceButKeepsExactPasswordAndProviderType() {
        val key = saved.hlsProbeKey()
        assertEquals(key, saved.copy(
            name = "Renamed", url = " ${saved.url} ", username = " ${saved.username} ",
            userAgent = " ${saved.userAgent} ", preferHls = !saved.preferHls,
        ).hlsProbeKey())
        assertNotEquals(key, saved.copy(password = "${saved.password} ").hlsProbeKey())
        assertNotEquals(key, saved.copy(url = "https://other.invalid").hlsProbeKey())
        assertEquals(saved.copy(userAgent = null).hlsProbeKey(), saved.copy(userAgent = " ").hlsProbeKey())
        assertNull(saved.copy(type = SourceType.M3U).hlsProbeKey())
    }

    @Test fun aChangedUserAgentSuppressesBothSuccessAndFailureFromTheOldRequest() = runTest {
        for (fail in listOf(false, true)) {
            var currentKey = saved.hlsProbeKey()
            val testedKey = currentKey
            val complete = CompletableDeferred<Unit>()
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                runCurrentHlsProbe(isCurrent = { currentKey == testedKey }) {
                    complete.await()
                    if (fail) error("old response")
                    served
                }
            }
            currentKey = saved.copy(userAgent = "Fixture/2").hlsProbeKey()
            complete.complete(Unit)
            assertNull(old.await())
            assertEquals(served, runCurrentHlsProbe({ true }) { served }?.getOrThrow())
        }
    }

    @Test fun canceledRequestCannotPublishEvenIfTheProbeReturnsLate() = runTest {
        var published: Result<HlsTest>? = null
        val complete = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            published = runCurrentHlsProbe({ true }) {
                withContext(NonCancellable) { complete.await(); served }
            }
        }
        job.cancel()
        complete.complete(Unit)
        job.cancelAndJoin()
        assertNull(published)
    }

    @Test fun onlyDecisiveProbeResultsAreEligibleForStorage() {
        assertEquals(HlsSupport.SUPPORTED, served.provenSupport())
        assertEquals(HlsSupport.UNSUPPORTED, HlsTest(true, HlsProbe.NotServed(HlsNotServedReason.NotPlaylist)).provenSupport())
        assertNull(HlsTest(true, HlsProbe.Busy(429)).provenSupport())
        assertNull(HlsTest(false, HlsProbe.Inconclusive(HlsInconclusiveReason.NoAnswer)).provenSupport())
    }
}
