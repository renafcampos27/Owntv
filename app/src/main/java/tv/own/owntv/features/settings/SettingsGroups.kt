package tv.own.owntv.features.settings

import androidx.annotation.StringRes
import tv.own.owntv.R
import tv.own.owntv.ui.components.OwnTVIcon

/**
 * The groups Settings shows, in order. The settings screen, its search breadcrumbs and the summary in
 * More all read this list, so none of them can go on naming groups that no longer exist.
 */
internal enum class SettingsGroup(
    val key: String,
    @param:StringRes val label: Int,
    @param:StringRes val hint: Int,
    val icon: OwnTVIcon,
    /** Keys of the rows this group owns; the rows keep the order the settings screen declares them in. */
    val rows: Set<String>,
) {
    CHANNELS(
        "group_channels", R.string.settings_group_channels_new, R.string.settings_group_channels_hint, OwnTVIcon.PLAYLIST,
        setOf("tab_SOURCES", "tab_CHANNEL_VERSIONS", "tab_CUSTOMIZE", "browsing_lists", "tab_CONTENT_MENUS", "tab_CH_NAV"),
    ),
    GUIDE(
        "group_guide", R.string.settings_group_guide_new, R.string.settings_group_guide_hint, OwnTVIcon.EPG,
        setOf("tab_EPG", "epg_offset", "live_guide_delay", "catchup", "tab_GUIDE_WIDTH"),
    ),
    PLAYBACK(
        "group_playback", R.string.settings_group_playback_new, R.string.settings_group_playback_hint, OwnTVIcon.VIDEO,
        setOf("tab_VIDEO", "tab_RECORDING"),
    ),
    LOOK(
        "group_look", R.string.settings_group_look_new, R.string.settings_group_look_hint, OwnTVIcon.PALETTE,
        setOf(
            "theme", "accent", "focus_highlight", "tab_GLASS_EFFECT", "fonts", "popup_size", "ui_zoom",
            "visual_profile", "tab_NAV_MENU", "tab_PANEL_WIDTH", "tab_TV_HOME",
        ),
    ),
    SYSTEM(
        "group_system", R.string.settings_group_system_new, R.string.settings_group_system_hint, OwnTVIcon.INFO,
        setOf(
            "tab_PROFILES", "tab_LANGUAGE", "app_startup", "tab_AUTO_START", "tab_NETWORK", "tab_DNS", "session_diagnostics",
            "check_updates", "update_startup", "ui_measurement",
        ),
    );

    companion object {
        /** A row nobody assigned still shows, under System, instead of vanishing from Settings. */
        fun of(rowKey: String): SettingsGroup = entries.firstOrNull { rowKey in it.rows } ?: SYSTEM
    }
}
