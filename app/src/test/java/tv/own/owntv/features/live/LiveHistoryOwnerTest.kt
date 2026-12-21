package tv.own.owntv.features.live

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveHistoryOwnerTest {
    @Test fun changingProfileJustBeforeSaveDoesNotOverwriteEitherHistory() = runTest {
        var active = 1L
        val history = mutableMapOf(1L to 10L, 2L to 20L)
        val pending = launch {
            liveHistoryOwner(active, 5_000) { active }?.let { history[it] = 30L }
        }
        advanceTimeBy(4_999)
        active = 2L
        pending.join()
        assertEquals(mapOf(1L to 10L, 2L to 20L), history)
    }

    @Test fun unchangedProfileRecordsOnlyAfterDelayAndZappingCancelsOldWrite() = runTest {
        val saved = mutableListOf<Long>()
        val old = launch { liveHistoryOwner(1, 5_000) { 1L }?.let { saved += 11L } }
        advanceTimeBy(1_000)
        old.cancel()
        launch { liveHistoryOwner(1, 5_000) { 1L }?.let { saved += 12L } }
        advanceTimeBy(4_999)
        assertTrue(saved.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(12L), saved)
    }

    @Test fun immediateAndRemovedProfilesAreValidated() = runTest {
        assertEquals(1L, liveHistoryOwner(1, 0) { 1L })
        assertNull(liveHistoryOwner(1, 0) { 2L })
        assertNull(liveHistoryOwner(-1, 0) { -1L })
        val pending = async { liveHistoryOwner(1, 5_000) { null } }
        assertNull(pending.await())
    }
}
