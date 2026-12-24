package tv.own.owntv.features.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import org.json.JSONObject

// App-owned preferences, included in SETTINGS backups through TvBackupAppSettings.
private val Context.simpleModeStore by preferencesDataStore(name = "owntv_simple_mode")

data class SimpleModeOptions(val hideCategories: Boolean = true, val hideSidebar: Boolean = false, val channelRecovery: Boolean = true, val startOnBoot: Boolean = false, val startOnWake: Boolean = false, val recoveryTimeoutSeconds: Int = RecoveryTimeout.DEFAULT_SECONDS, val tvAvoMode: Boolean = false)

object SimpleModePreferences {

    private val categories = booleanPreferencesKey("hide_categories")
    private val sidebar = booleanPreferencesKey("hide_sidebar")
    private val tvAvoMode = booleanPreferencesKey("tv_avo_mode")

    private val recoveryTimeout = intPreferencesKey("channel_recovery_timeout_seconds")
    private val recovery = booleanPreferencesKey("channel_recovery")
    private val boot = booleanPreferencesKey("start_on_boot")
    private val wake = booleanPreferencesKey("start_on_wake")
    private val updateDefaultApplied = booleanPreferencesKey("automatic_updates_enabled_20261016")

    /** One-time TV upgrade preference; subsequent user choices and restored settings remain valid. */
    suspend fun enableAutomaticUpdatesOnce(context: Context, enable: suspend () -> Unit) =
        enableAutomaticUpdatesOnce(context.applicationContext.simpleModeStore, enable)

    internal suspend fun enableAutomaticUpdatesOnce(store: DataStore<Preferences>, enable: suspend () -> Unit) {
        store.edit { prefs ->
            if (prefs[updateDefaultApplied] != true) {
                enable()
                prefs[updateDefaultApplied] = true
            }
        }
    }

    private val tvDefaultsApplied = booleanPreferencesKey("sidebar_and_priority_defaults_20261016")

    suspend fun applyTvDefaultsOnce(context: Context, disablePriority: suspend () -> Unit) =
        applyTvDefaultsOnce(context.applicationContext.simpleModeStore, disablePriority)

    internal suspend fun applyTvDefaultsOnce(store: DataStore<Preferences>, disablePriority: suspend () -> Unit) {
        store.edit { prefs ->
            if (prefs[tvDefaultsApplied] != true) {
                disablePriority()
                prefs[sidebar] = false
                prefs[tvDefaultsApplied] = true
            }
        }
    }

    private val singleTypefaceApplied = booleanPreferencesKey("popups_use_interface_font_20261223")

    /** Menus used to default to a serif of their own. Bring them to the interface font once; a later choice stays. */
    suspend fun applySingleTypefaceOnce(context: Context, unify: suspend () -> Unit) =
        applySingleTypefaceOnce(context.applicationContext.simpleModeStore, unify)

    internal suspend fun applySingleTypefaceOnce(store: DataStore<Preferences>, unify: suspend () -> Unit) {
        store.edit { prefs ->
            if (prefs[singleTypefaceApplied] != true) {
                unify()
                prefs[singleTypefaceApplied] = true
            }
        }
    }

    suspend fun setRecoveryTimeout(context: Context, seconds: Int) {
        context.applicationContext.simpleModeStore.edit { it[recoveryTimeout] = RecoveryTimeout.normalize(seconds) }
    }

    suspend fun setChannelRecovery(context: Context, enabled: Boolean) { context.applicationContext.simpleModeStore.edit { it[recovery] = enabled } }
    suspend fun setStartOnBoot(context: Context, enabled: Boolean) { context.applicationContext.simpleModeStore.edit { it[boot] = enabled } }
    suspend fun setStartOnWake(context: Context, enabled: Boolean) { context.applicationContext.simpleModeStore.edit { it[wake] = enabled } }

    private fun options(prefs: Preferences) = SimpleModeOptions(
        hideCategories = prefs[categories] ?: true,
        hideSidebar = prefs[sidebar] ?: false,
        tvAvoMode = prefs[tvAvoMode] ?: false,
        channelRecovery = prefs[recovery] ?: true,
        startOnBoot = prefs[boot] ?: false,
        startOnWake = prefs[wake] ?: false,
        recoveryTimeoutSeconds = RecoveryTimeout.normalize(prefs[recoveryTimeout]),
    )

    fun observe(context: Context) = observe(context.applicationContext.simpleModeStore)
    internal fun observe(store: DataStore<Preferences>) = store.data.map(::options)

    suspend fun setTvAvoMode(context: Context, enabled: Boolean, prepareVersions: suspend () -> Unit = {}) =
        setTvAvoMode(context.applicationContext.simpleModeStore, enabled, prepareVersions)

    internal suspend fun setTvAvoMode(store: DataStore<Preferences>, enabled: Boolean, prepareVersions: suspend () -> Unit = {}) {
        // Prepare the profile first. Failure must not publish an incompletely activated preset.
        if (enabled) prepareVersions()
        store.edit {
            it[tvAvoMode] = enabled
            if (enabled) it[recovery] = true
        }
    }

    suspend fun exportBackup(context: Context): JSONObject = exportBackup(context.applicationContext.simpleModeStore)
    suspend fun restoreBackup(context: Context, data: JSONObject) = restoreBackup(context.applicationContext.simpleModeStore, data)

    internal suspend fun exportBackup(store: DataStore<Preferences>): JSONObject = SimpleModeBackupCodec.encode(options(store.data.first()))

    internal suspend fun restoreBackup(store: DataStore<Preferences>, data: JSONObject) {
        // Decode all fields before changing any key; edit commits all portable values atomically.
        store.edit { prefs ->
            val restored = SimpleModeBackupCodec.decode(data, options(prefs))
            prefs[categories] = restored.hideCategories
            prefs[sidebar] = restored.hideSidebar
            prefs[tvAvoMode] = restored.tvAvoMode
            prefs[recovery] = restored.channelRecovery
            prefs[recoveryTimeout] = restored.recoveryTimeoutSeconds
            prefs[boot] = restored.startOnBoot
            prefs[wake] = restored.startOnWake
        }
    }

    suspend fun setHideCategories(context: Context, hidden: Boolean) {
        context.applicationContext.simpleModeStore.edit { it[categories] = hidden }
    }

    suspend fun setHideSidebar(context: Context, hidden: Boolean) {
        context.applicationContext.simpleModeStore.edit { it[sidebar] = hidden }
    }
}
