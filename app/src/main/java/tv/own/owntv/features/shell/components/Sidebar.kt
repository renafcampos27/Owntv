package tv.own.owntv.features.shell.components

import tv.own.owntv.core.R as CoreR

import androidx.compose.ui.platform.testTag

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import tv.own.owntv.ui.images.ChannelLogoImage
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.own.owntv.core.nav.MainSection
import tv.own.owntv.ui.components.FocusableSurface
import tv.own.owntv.ui.components.NavAccentBar
import tv.own.owntv.ui.components.rememberNavLadderColors
import tv.own.owntv.ui.components.OwnTVAvatar
import tv.own.owntv.ui.components.NavDuotoneIcon
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.ui.components.RailPanelFill
import tv.own.owntv.ui.components.roundedPanel
import tv.own.owntv.ui.theme.Dimens
import tv.own.owntv.core.theme.GlassSurface
import tv.own.owntv.ui.theme.OwnTVTheme
import tv.own.owntv.ui.theme.glass

/**
 * Fixed-width navigation rail with centered section icons and the profile avatar pinned at the bottom.
 */
@Composable
fun Sidebar(
    selected: MainSection,
    onSelect: (MainSection) -> Unit,
    visibleSections: Set<MainSection>,
    avatarId: Int,
    avatarPath: String = "",
    onPickAvatar: () -> Unit,
    profileName: String,
    sourceSummary: String?,
    onSwitchProfile: () -> Unit,
    selectedItemFocusRequester: FocusRequester,
    redirectEntryFocus: Boolean = true,
    onFocused: () -> Unit,
    counts: (MainSection) -> Int = { 0 },
    topInset: Dp = Dimens.TopBarHeight,
    /** Non-null while a mini player or an audio session is alive — see [NowPlayingRail]. */
    nowPlaying: NowPlayingRail? = null,
    onNowPlaying: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = OwnTVTheme.colors
    var hasFocus by remember { mutableStateOf(false) }
    val allowEntryRedirect by rememberUpdatedState(redirectEntryFocus)
    val scope = rememberCoroutineScope()
    // Phase 2 — the nav is a FIXED icon rail: it never expands or collapses, so the layout never jumps on
    // the D-pad. The profile avatar is pinned at the bottom (Phase 1). Full section labels live in the panes.
    val expanded = false
    // Phase 4 — Search left the rail for the top bar, so when Search is the active section there's no nav
    // item to receive the entry-focus redirect below. Fall back to Home so BACK / left out of Search still
    // lands in the rail instead of stranding focus in the content area.
    // v4.3.0 — the selected section may also be hidden (Nav menu customization); if so, land focus on the
    // first visible browse item (or Settings if every browse item is hidden) so the rail always has a target.
    // Plan Z — Settings no longer has a rail item of its own: it lives behind More, so the rail's
    // target for both of them is the More item.
    val focusSection = when {
        selected == MainSection.SEARCH -> MainSection.HOME
        selected == MainSection.SETTINGS || selected == MainSection.MORE -> MainSection.MORE
        selected in visibleSections -> selected
        else -> MainSection.browseOrder.firstOrNull { it in visibleSections } ?: MainSection.MORE
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .onFocusChanged {
                // D-pad focus search is spatial — entering the panel from the content area would
                // land on whatever item happens to be horizontally aligned. Redirect every entry to
                // the SELECTED section instead (internal up/down moves don't re-trigger this).
                // Deferred a frame: requesting focus inside onFocusChanged is rejected mid-transaction.
                val entered = it.hasFocus && !hasFocus
                hasFocus = it.hasFocus
                if (it.hasFocus) onFocused()
                if (entered && allowEntryRedirect) scope.launch {
                    withFrameNanos { }
                    // A fullscreen return may have started, or focus may already have left the rail.
                    if (hasFocus && allowEntryRedirect) runCatching { selectedItemFocusRequester.requestFocus() }
                }
            }
            .focusGroup()
            .width(Dimens.SidebarWidthCollapsed)
            // The top bar owns the complete top strip. The plate starts below it and shares the main
            // content panel's 6 dp bottom inset; the horizontal inset keeps the existing shell gap.
            .padding(start = 6.dp, top = topInset, end = 6.dp, bottom = 6.dp)
            .roundedPanel(fillColor = RailPanelFill, surface = GlassSurface.SIDEBAR)
            // Interior spacing leaves the rail's width and focus targets unchanged.
            .padding(top = 12.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The one way back into a docked mini player from every screen (§8 tier 1). Sits directly under
        // the brand mark, above the browse block, and only exists while there is something to return to.
        // It is NOT a MainSection: OK moves focus into the mini window instead of navigating anywhere,
        // so Nav menu customization neither hides it nor counts it.
        if (nowPlaying != null) {
            NowPlayingItem(state = nowPlaying, onClick = onNowPlaying)
            Spacer(Modifier.height(10.dp))
        }

        // Phase 3 — the nav is vertically centered between the logo and the profile, BUT the rail
        // scrolls when UI zoom makes the fixed item list taller than the panel (otherwise the top/bottom
        // items get clipped and become unreachable). A scrollable Box with Center alignment centers the
        // nav when it fits and pans through it when it overflows; Compose brings each item into view as
        // D-pad focus moves to it.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center,
        ) {
            if (expanded) {
                SectionLabel(stringResource(CoreR.string.common_browse))
                Spacer(Modifier.height(4.dp))
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                MainSection.browseOrder.filter { it in visibleSections }.forEach { section ->
                    NavItem(
                        section = section,
                        active = section == selected,
                        expanded = expanded,
                        count = counts(section),
                        onClick = { onSelect(section) },
                        modifier = if (section == focusSection) {
                            Modifier.focusRequester(selectedItemFocusRequester)
                        } else Modifier,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                // More closes out the nav block (Plan Z — it used to be Settings, which is now the
                // first row inside More). It stays lit while Settings itself is open, because that
                // is where the user is: one level in from here.
                NavItem(
                    section = MainSection.MORE,
                    active = selected == MainSection.MORE || selected == MainSection.SETTINGS,
                    expanded = expanded,
                    count = 0,
                    onClick = { onSelect(MainSection.MORE) },
                    modifier = if (focusSection == MainSection.MORE) {
                        Modifier.focusRequester(selectedItemFocusRequester)
                    } else Modifier,
                )
            }
        }

        // Phase 1 — profile relocated to the bottom of the rail (was top). A divider groups the account
        // avatar apart from the nav items above it.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .height(1.dp)
                .background(colors.outlineVariant),
        )
        ProfileCard(
            expanded = expanded,
            avatarId = avatarId,
            avatarPath = avatarPath,
            profileName = profileName,
            sourceSummary = sourceSummary,
            onPickAvatar = onPickAvatar,
            onSwitchProfile = onSwitchProfile,
        )
    }
}

/**
 * What the rail's "Now Playing" item shows: the docked channel's logo, or the equalizer while Audio
 * Mode is running (there is no picture to stand for then).
 */
data class NowPlayingRail(val logoUrl: String?, val audioMode: Boolean, val playing: Boolean, val playlistLogoUrl: String? = null, val sourceId: Long? = null)

/**
 * The Now Playing rail item — a logo tile inside a pulsing accent ring, with the label below it.
 *
 * The ring pulses so a docked window that is otherwise off in a corner announces itself; the pulse is
 * dropped entirely when the user has turned animations off, leaving a static ring at the same weight.
 */
@Composable
private fun NowPlayingItem(
    state: NowPlayingRail,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = OwnTVTheme.colors
    val shape = RoundedCornerShape(13.dp)
    val pulse = 0.7f
    FocusableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        selectedContainerColor = Color.Transparent,
        surface = GlassSurface.SIDEBAR,
        showFocusBorder = false,
        contentAlignment = Alignment.Center,
    ) { focused ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(39.dp)
                    .clip(shape)
                    .glass(surface = GlassSurface.SIDEBAR, baseFill = Color.Transparent, shape = shape)
                    .background(
                        if (focused) colors.primary else colors.primary.copy(alpha = 0.18f),
                        shape,
                    )
                    .border(
                        width = if (focused) 2.dp else 1.5.dp,
                        color = if (focused) colors.onPrimary else colors.primary.copy(alpha = pulse),
                        shape = shape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val content = if (focused) colors.onPrimary else colors.primary
                when {
                    state.audioMode -> tv.own.owntv.player.Equalizer(
                        playing = state.playing,
                        color = content,
                        modifier = Modifier.width(22.dp).height(16.dp),
                    )
                    !state.logoUrl.isNullOrBlank() -> ChannelLogoImage(
                        model = state.logoUrl,
                        playlistLogoUrl = state.playlistLogoUrl,
                        sourceId = state.sourceId,
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        modifier = Modifier.size(26.dp),
                    )
                    else -> OwnTVIcon(OwnTVIcon.PLAY, tint = content, filled = true, modifier = Modifier.size(20.dp))
                }
            }
            Text(
                stringResource(CoreR.string.shell_now_playing),
                style = MaterialTheme.typography.labelSmall,
                color = if (focused) colors.onSurface else colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ProfileCard(
    expanded: Boolean,
    avatarId: Int,
    avatarPath: String = "",
    profileName: String,
    sourceSummary: String?,
    onPickAvatar: () -> Unit,
    onSwitchProfile: () -> Unit,
) {
    val colors = OwnTVTheme.colors
    val sourceLabel = sourceSummary ?: stringResource(CoreR.string.shell_no_source)

    if (!expanded) {
        // Fixed nav: just the avatar — click opens the profile switcher ("who's watching"), long-press
        // changes the avatar picture. Pinned top-left, always in the same spot.
        AvatarButton(
            avatarId = avatarId, avatarPath = avatarPath, sizeDp = 56, onClick = onSwitchProfile, onLongClick = onPickAvatar,
            label = stringResource(CoreR.string.common_switch_profile),
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(colors.surfaceContainerHighest),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .background(colors.primaryContainer.copy(alpha = 0.45f)),
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AvatarButton(avatarId = avatarId, avatarPath = avatarPath, sizeDp = 64, onClick = onPickAvatar)
            Spacer(Modifier.height(10.dp))
            Text(
                profileName.ifBlank { stringResource(CoreR.string.common_own_tv_user) },
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                sourceLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            // Switch profile without quitting the app (routes back to the "Who's watching?" gate).
            FocusableSurface(
                onClick = onSwitchProfile,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                focusedContainerColor = colors.surfaceContainerHigh,
                unfocusedContainerColor = colors.surfaceContainer,
                contentAlignment = Alignment.Center,
                surface = GlassSurface.SIDEBAR,
            ) { focused ->
                val c = if (focused) colors.onSurface else colors.onSurfaceVariant
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OwnTVIcon(icon = OwnTVIcon.PERSON, tint = c, modifier = Modifier.size(18.dp))
                    Text(
                        stringResource(CoreR.string.common_switch_profile),
                        style = MaterialTheme.typography.labelLarge,
                        color = c,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).then(
                            if (focused) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AvatarButton(
    avatarId: Int, avatarPath: String, sizeDp: Int, onClick: () -> Unit, onLongClick: (() -> Unit)? = null,
    /** What the button does, shown beside it while it has the cursor. */
    label: String? = null,
) {
    FocusableSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.size(sizeDp.dp),
        shape = CircleShape,
        focusedScale = 1.02f,
        focusedContainerColor = OwnTVTheme.colors.surfaceContainerHighest,
        unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
        selectedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentAlignment = Alignment.Center,
        surface = GlassSurface.SIDEBAR,
    ) { focused ->
        if (focused && label != null) NavLabel(label)
        OwnTVAvatar(avatarId = avatarId, imagePath = avatarPath, modifier = Modifier.size((sizeDp - 4).dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = OwnTVTheme.colors.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp),
    )
}

@Composable
private fun NavItem(
    section: MainSection,
    active: Boolean,
    expanded: Boolean,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = OwnTVTheme.colors
    // Approved compact beacon: the focus owner still spans the rail for reliable D-pad targeting,
    // while the visible selection is a centered 48 dp tile with its own marker and soft halo.
    val shape = RoundedCornerShape(13.dp)
    FocusableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().testTag("owntv_nav_${section.name}"),
        selected = active,
        shape = shape,
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        selectedContainerColor = Color.Transparent,
        // The visible fill is rendered by the inner nav ladder, but the outer focus owner still
        // needs to know this is glass so it does not create a scale/shadow layer while scrolling.
        surface = GlassSurface.SIDEBAR,
        showFocusBorder = false,
        renderSelectionContainer = false,
        contentAlignment = Alignment.Center,
    ) { focused ->
        val ladder = rememberNavLadderColors(
            selected = active,
            focused = focused,
        )
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // The rail shows icons only, so the item under the cursor says its name beside it.
            if (focused) NavLabel(stringResource(section.labelRes))
            // A separate 3 dp marker stays readable after focus moves away, in solid and glass modes.
            NavAccentBar(visible = ladder.showAccentBar, height = 22.dp)
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(39.dp)
                    .then(
                        if (active) Modifier.shadow(
                            elevation = 6.dp,
                            shape = shape,
                            ambientColor = colors.primary.copy(alpha = 0.30f),
                            spotColor = colors.primary.copy(alpha = 0.30f),
                            clip = false,
                        ) else Modifier
                    )
                    .clip(shape)
                    // Material follows the active mode; compact geometry stays identical in both.
                    .glass(surface = GlassSurface.SIDEBAR, baseFill = ladder.container, shape = shape)
                    .then(
                        if (active) Modifier.background(
                            Brush.linearGradient(
                                listOf(
                                    colors.primary.copy(alpha = 0.64f),
                                    colors.primaryContainer.copy(alpha = 0.76f),
                                ),
                            ),
                            shape,
                        ) else Modifier
                    )
                    .then(
                        when {
                            active -> Modifier.border(
                                1.dp,
                                colors.primary.copy(alpha = if (focused) 0.95f else 0.72f),
                                shape,
                            )
                            ladder.focusBorder != null -> Modifier.border(tv.own.owntv.ui.theme.LocalFocusBorderWidth.current, ladder.focusBorder, shape)
                            else -> Modifier
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                // Monochrome duotone nav icon — tints via the shared ladder (muted idle, white cursor,
                // accent when active). No per-frame animation on the always-visible nav.
                NavDuotoneIcon(
                    section = section,
                    color = if (active) colors.onPrimaryContainer else ladder.icon,
                    modifier = Modifier.size(
                        if (section == MainSection.LIVE_TV || section == MainSection.EPG ||
                            section == MainSection.SETTINGS || section == MainSection.MORE) 28.dp else 24.dp,
                    ),
                )
            }
        }
    }
}

/** Name of the rail item under the cursor, drawn outside the rail so the rail itself never resizes. */
@Composable
private fun NavLabel(text: String) {
    val colors = OwnTVTheme.colors
    val shape = RoundedCornerShape(10.dp)
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
    val position = remember(gap) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize,
            ) = androidx.compose.ui.unit.IntOffset(
                if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) anchorBounds.left - gap - popupContentSize.width
                else anchorBounds.right + gap,
                anchorBounds.top + (anchorBounds.height - popupContentSize.height) / 2,
            )
        }
    }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = position,
        // Never takes the cursor: it only names the item that has it.
        properties = androidx.compose.ui.window.PopupProperties(focusable = false),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(shape)
                .background(colors.surfaceContainerHigh)
                .border(1.dp, colors.focusBorder, shape)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

private val MainSection.navIcon: OwnTVIcon
    get() = when (this) {
        MainSection.SEARCH -> OwnTVIcon.SEARCH
        MainSection.HOME -> OwnTVIcon.HOME
        MainSection.LIVE_TV -> OwnTVIcon.LIVE_TV
        MainSection.MOVIES -> OwnTVIcon.MOVIES
        MainSection.SERIES -> OwnTVIcon.SERIES
        MainSection.DOWNLOADS -> OwnTVIcon.DOWNLOADS
        MainSection.EPG -> OwnTVIcon.EPG
        MainSection.SETTINGS -> OwnTVIcon.SETTINGS
        MainSection.MORE -> OwnTVIcon.MORE
    }
