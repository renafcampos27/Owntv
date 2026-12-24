package tv.own.owntv.features.epg

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.own.owntv.core.database.entity.ChannelEntity
import tv.own.owntv.core.database.entity.EpgProgrammeEntity

class ProgrammeReminderPersistenceTest {
    @get:Rule val folder = TemporaryFolder()
    private val now = 1_800_000_000_000L
    private fun channel(id: Long) = ChannelEntity(id = id, sourceId = 1, name = "RTP $id \"é\"", streamUrl = "https://example.com/$id")
    private fun programme(start: Long, stop: Long) = EpgProgrammeEntity(id = 1, sourceId = 1, epgChannelId = "x", title = "Telejornal", startMs = start, stopMs = stop)

    /** One app run: real DataStore on a real file, closed like a killed process. */
    private fun appRun(nowMs: Long, action: suspend (ProgrammeReminderStore, DataStore<Preferences>) -> Unit) = runBlocking {
        val job = SupervisorJob()
        val disk = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { folder.root.resolve("r.preferences_pb").absolutePath.toPath() },
            scope = CoroutineScope(Dispatchers.IO + job))
        val store = ProgrammeReminderStore()
        val saver = launch(Dispatchers.IO) { ProgrammeReminderPersistence.run(disk, store, nowMs) }
        delay(300)
        try { action(store, disk); delay(300) } finally { saver.cancelAndJoin(); job.cancelAndJoin() }
    }

    @Test fun `reminder survives closing the app and is due at its time`() {
        appRun(now) { s, _ -> assertTrue(s.toggle(1, channel(7), programme(now + 3_600_000, now + 7_200_000), now)) }
        appRun(now + 60_000) { s, _ ->
            assertTrue(s.isScheduled(1, 7, now + 3_600_000))
            assertNull(s.evaluateDue(1, now + 60_000))
            assertEquals("RTP 7 \"é\"", s.evaluateDue(1, now + 3_600_000 - 30_000)?.channelName)
            assertNull(s.evaluateDue(2, now + 3_600_000))
        }
    }
    @Test fun `cancelled and expired reminders do not come back`() {
        appRun(now) { s, _ ->
            s.toggle(1, channel(1), programme(now + 60_000, now + 120_000), now)
            s.toggle(1, channel(2), programme(now + 600_000, now + 900_000), now)
            s.toggle(1, channel(2), programme(now + 600_000, now + 900_000), now)
        }
        appRun(now + 120_000) { s, _ -> assertTrue(s.reminders.value.isEmpty()) }
    }
    @Test fun `a choice made before loading ends is kept once`() {
        val old = ProgrammeReminder(1, 5, "A", "T", now + 10, now + 20)
        val s = ProgrammeReminderStore()
        s.toggle(1, channel(6), programme(now + 5, now + 50), now)
        s.restore(listOf(old, old), now)
        assertEquals(listOf(6L, 5L), s.reminders.value.map { it.channelId })
    }
    @Test fun `damaged data never stops the app from opening`() {
        assertTrue(ProgrammeReminderPersistence.decode("{oops").isEmpty())
        val good = ProgrammeReminderPersistence.encode(listOf(ProgrammeReminder(1, 5, "A", "T", 10, 20)))
        assertEquals(1, ProgrammeReminderPersistence.decode(good.dropLast(1) + ",{\"start\":1},7]").size)
    }
}
