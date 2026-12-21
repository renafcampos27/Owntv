package tv.own.owntv.features.more

import tv.own.owntv.core.R as CoreR

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.androidx.compose.koinViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.own.owntv.core.live.LiveKey
import tv.own.owntv.features.live.LiveScreen
import tv.own.owntv.features.settings.data.BrowseContainerPadding
import tv.own.owntv.ui.components.ContentPanelFill
import tv.own.owntv.ui.components.OwnTVButton
import tv.own.owntv.ui.components.OwnTVButtonStyle
import tv.own.owntv.ui.components.roundedPanel
import tv.own.owntv.ui.components.trapVerticalFocusExit
import tv.own.owntv.ui.theme.OwnTVTheme

/** Live channel favourites; legacy saved movie/series data remains in storage. */
@Composable
fun FavoritesScreen(
    onFullscreen: () -> Unit,
    onChildFocused: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val counts = koinViewModel<MoreCountsViewModel>()
    val counted by counts.favorites.collectAsStateWithLifecycle()
    val tabFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { tabFocus.requestFocus() } }
    BackHandler { onBack() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .roundedPanel(fillColor = ContentPanelFill)
            .padding(BrowseContainerPadding)
            // And it owns the vertical trap the pinned pane gave up, so Up out of the list lands on
            // the tab strip and still cannot escape past it to the shell's top bar.
            .trapVerticalFocusExit()
            .onFocusChanged { if (it.hasFocus) onChildFocused() }
            .focusGroup(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(CoreR.string.content_category_favorites),
                style = MaterialTheme.typography.headlineMedium,
                color = OwnTVTheme.colors.onSurface,
                modifier = Modifier.padding(end = 10.dp),
            )
            OwnTVButton(
                label = stringResource(CoreR.string.common_nav_live_tv) + stringResource(CoreR.string.content_epg_bits_separator) + counted.live,
                onClick = { }, style = OwnTVButtonStyle.PRIMARY, selected = true, compact = true,
                modifier = Modifier.focusRequester(tabFocus),
            )
        }
        Spacer(Modifier.height(10.dp))
        LiveScreen(
            onFullscreen = onFullscreen, onChildFocused = onChildFocused,
            lockedKey = LiveKey.Favorites, modifier = Modifier.fillMaxSize(),
        )
    }
}
