package tv.own.owntv.features.epg

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.replayPositionStore by preferencesDataStore(name = "owntv_replay_positions")

/** How far into a past programme each profile has watched, in broadcast time, and which ones it saw to the end. */
internal class ReplayPositionStore(private val disk: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.replayPositionStore)

    data class Entry(val profileId: Long, val channelId: Long, val startMs: Long, val atMs: Long, val done: Boolean = false)

    suspend fun find(profileId: Long, channelId: Long, startMs: Long): Long? =
        decode(runCatching { disk.data.first()[saved] }.getOrNull())
            .firstOrNull { it.profileId == profileId && it.channelId == channelId && it.startMs == startMs && !it.done }?.atMs

    /** What this profile has watched, by channel and programme start, for the guide to mark. */
    fun marks(profileId: Long): Flow<Map<Pair<Long, Long>, Entry>> = disk.data
        .map { prefs -> decode(prefs[saved]).filter { it.profileId == profileId }.associateBy { it.channelId to it.startMs } }
        .catch { emit(emptyMap()) }
        .distinctUntilChanged()

    /** The beginning is not a place to come back to: there the entry is dropped. The very end is kept as seen. */
    suspend fun record(profileId: Long, channelId: Long, startMs: Long, stopMs: Long, atMs: Long) {
        try {
            disk.edit { prefs -> prefs[saved] = encode(updated(decode(prefs[saved]), Entry(profileId, channelId, startMs, atMs), stopMs)) }
        } catch (_: java.io.IOException) { } // a full disk must not stop the programme
    }

    companion object {
        private val saved = stringPreferencesKey("positions")
        const val EDGE_MS = 60_000L
        const val LIMIT = 200

        fun updated(list: List<Entry>, entry: Entry, stopMs: Long): List<Entry> {
            val rest = list.filterNot { it.profileId == entry.profileId && it.channelId == entry.channelId && it.startMs == entry.startMs }
            return when {
                entry.atMs < entry.startMs + EDGE_MS -> rest
                entry.atMs > stopMs - EDGE_MS -> (listOf(entry.copy(atMs = stopMs, done = true)) + rest).take(LIMIT)
                else -> (listOf(entry.copy(done = false)) + rest).take(LIMIT)
            }
        }

        fun encode(list: List<Entry>): String = JSONArray().apply {
            list.forEach { put(JSONObject().put("profile", it.profileId).put("channel", it.channelId).put("start", it.startMs).put("at", it.atMs).put("done", it.done)) }
        }.toString()

        /** One damaged entry loses only itself. */
        fun decode(text: String?): List<Entry> {
            val array = runCatching { JSONArray(text ?: return emptyList()) }.getOrElse { return emptyList() }
            return (0 until array.length()).mapNotNull { i ->
                runCatching {
                    val o = array.getJSONObject(i)
                    Entry(o.getLong("profile"), o.getLong("channel"), o.getLong("start"), o.getLong("at"), o.optBoolean("done", false))
                }.getOrNull()
            }
        }
    }
}
