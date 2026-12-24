package tv.own.owntv.features.epg

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

private val Context.programmeReminderStore by preferencesDataStore(name = "owntv_programme_reminders")

/** Keeps [ProgrammeReminderStore] across process death. */
internal object ProgrammeReminderPersistence {
    private val saved = stringPreferencesKey("reminders")

    suspend fun run(context: Context): Nothing =
        run(context.applicationContext.programmeReminderStore, ProgrammeReminderStore.shared, System.currentTimeMillis())

    /** Restores first, then writes every change; never returns while the app lives. */
    suspend fun run(disk: DataStore<Preferences>, store: ProgrammeReminderStore, nowMs: Long): Nothing {
        store.restore(decode(runCatching { disk.data.first()[saved] }.getOrNull()), nowMs)
        store.reminders.collect { list ->
            val text = encode(list)
            // A full disk must not close the app; the next change writes the whole list again.
            try { disk.edit { if (it[saved] != text) it[saved] = text } } catch (_: java.io.IOException) { }
        }
    }

    fun encode(list: List<ProgrammeReminder>): String = JSONArray().apply {
        list.forEach { r ->
            put(JSONObject().put("profile", r.profileId).put("channel", r.channelId).put("name", r.channelName)
                .put("title", r.programmeTitle).put("start", r.startMs).put("stop", r.stopMs)
                .put("shownStart", r.displayStartMs).put("shownStop", r.displayStopMs))
        }
    }.toString()

    /** One damaged entry loses only itself. */
    fun decode(text: String?): List<ProgrammeReminder> {
        val array = runCatching { JSONArray(text ?: return emptyList()) }.getOrElse { return emptyList() }
        return (0 until array.length()).mapNotNull { i ->
            runCatching {
                val o = array.getJSONObject(i)
                val start = o.getLong("start")
                val stop = o.getLong("stop")
                ProgrammeReminder(o.getLong("profile"), o.getLong("channel"), o.getString("name"), o.getString("title"),
                    start, stop, o.optLong("shownStart", start), o.optLong("shownStop", stop))
            }.getOrNull()
        }
    }
}
