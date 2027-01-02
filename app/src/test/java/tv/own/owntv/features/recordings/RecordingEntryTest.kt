package tv.own.owntv.features.recordings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.own.owntv.core.database.entity.RecordingEntity
import tv.own.owntv.core.model.RecordingStatus

class RecordingEntryTest {
    private val hour = 3_600_000L

    private fun row(id: Long, status: RecordingStatus, captured: Long = if (status == RecordingStatus.COMPLETED) hour else 0) = RecordingEntity(
        id = id, profileId = 1, sourceId = 1, channelId = id, channelName = "RTP 1", streamUrl = "http://x", title = "T$id",
        programmeStartMs = 0, programmeStopMs = hour, startMs = 0, stopMs = hour, status = status,
        filePath = if (captured > 0) "/r$id.ts" else null, bytes = captured, capturedDurationMs = captured,
    )

    @Test fun arrivingNeverLandsOnCancel() {
        val rows = listOf(row(1, RecordingStatus.SCHEDULED), row(2, RecordingStatus.COMPLETED), row(3, RecordingStatus.COMPLETED))
        assertEquals(2L, recordingEntryId(rows, null, true))
        assertNull(recordingEntryId(rows.take(1), null, true))
    }

    @Test fun comingBackLandsOnTheOneJustWatched() {
        val rows = listOf(row(1, RecordingStatus.SCHEDULED), row(2, RecordingStatus.COMPLETED), row(3, RecordingStatus.COMPLETED))
        assertEquals(3L, recordingEntryId(rows, 3, true))
        assertEquals("deleted meanwhile", 2L, recordingEntryId(rows, 9, true))
    }

    @Test fun aRunningCaptureThatCannotBeWatchedYetIsNotAnEntry() {
        assertNull(recordingEntryId(listOf(row(1, RecordingStatus.RECORDING)), null, true))
    }

    @Test fun onlyAShortCaptureKeepsTheProgrammeDuration() {
        assertTrue(capturedWholeProgramme(row(1, RecordingStatus.COMPLETED)))
        assertFalse(capturedWholeProgramme(row(1, RecordingStatus.COMPLETED, hour / 2)))
        assertFalse(capturedWholeProgramme(row(1, RecordingStatus.PARTIAL, hour)))
    }
}
