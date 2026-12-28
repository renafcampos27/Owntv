package tv.own.owntv.features.shell.components

import tv.own.owntv.core.R as CoreR

import tv.own.owntv.core.epg.displayLogoUrl
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.own.owntv.features.live.liveMetadataWindow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.own.owntv.core.i18n.HorizontalDirection
import tv.own.owntv.core.i18n.horizontalDirection
import tv.own.owntv.core.database.entity.ChannelEntity
import tv.own.owntv.ui.components.FocusableSurface
import tv.own.owntv.ui.components.ContentPanelFill
import tv.own.owntv.ui.components.modalScrim
import tv.own.owntv.ui.components.roundedPanel
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.ui.components.ProviderChip
import tv.own.owntv.core.theme.GlassSurface
import tv.own.owntv.ui.theme.OwnTVTheme

/**
 * A channel list that slides in over the playing video. Two instances exist in the player: Left opens
 * the playing channel's own provider category (anchored left), Right opens the profile's watch history
 * (anchored right). Browse with the D-pad, OK switches channel, Back — or pushing outwards past the
 * list edge — closes it, all without leaving full-screen. The current channel is highlighted and
 * focused first; for the history list nothing may be current, so the newest row takes focus.
 */
@Composable
fun ChannelListOverlay(
    channels: List<ChannelEntity>,
    currentId: Long?,
    onSelect: (ChannelEntity) -> Unit,
    onDismiss: () -> Unit,
    nowPlaying: Map<Long, String> = emptyMap(),
    title: String? = null,
    alignEnd: Boolean = false,
    showNumbers: Boolean = true,
    providerNames: Map<Long, String> = emptyMap(),
    onOpenCategories: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onGuideWindow: ((List<ChannelEntity>, Boolean) -> Unit)? = null,
) {
    val colors = OwnTVTheme.colors
    val layoutDirection = LocalLayoutDirection.current
    val dismissDirection = if (alignEnd) HorizontalDirection.END else HorizontalDirection.START
    val channelIds = remember(channels) { channels.map { it.id } }
    val numberWidth = tv.own.owntv.ui.components.channelNumberWidth(
        remember(channels) { tv.own.owntv.ui.components.channelNumberDigits(channels.asSequence().map { it.number }) },
    )
    val initialIndex = remember(channelIds, currentId) {
        quickListFocusIndex(channelIds, browsingId = null, playingId = currentId) ?: 0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (initialIndex - 2).coerceAtLeast(0))
    val focusRequester = remember { FocusRequester() }
    var requestedId by remember { mutableStateOf(channelIds.getOrNull(initialIndex)) }
    var browsingId by remember { mutableStateOf<Long?>(null) }
    var focusedId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(channelIds, currentId) {
        // Give the keyed LazyColumn a frame to retain focus on the same row after catalogue changes.
        withFrameNanos { }
        if (focusedId?.let(channelIds::contains) == true) return@LaunchedEffect
        val index = quickListFocusIndex(channelIds, browsingId, currentId) ?: return@LaunchedEffect
        requestedId = channelIds[index]
        if (listState.layoutInfo.visibleItemsInfo.none { it.key == requestedId }) {
            listState.scrollToItem((index - 2).coerceAtLeast(0))
        }
        repeat(5) {
            withFrameNanos { }
            if (focusedId?.let(channelIds::contains) == true ||
                runCatching { focusRequester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(50)
        }
    }
    if (onGuideWindow != null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val readGuide by rememberUpdatedState(onGuideWindow)
        LaunchedEffect(lifecycle, listState, channels) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                fun visibleWindow(): IntRange {
                    val items = listState.layoutInfo.visibleItemsInfo
                    if (items.isEmpty()) return IntRange.EMPTY
                    return liveMetadataWindow(items.first().index, items.last().index, channels.size)
                }

                fun read(window: IntRange, refresh: Boolean) {
                    if (!window.isEmpty()) readGuide(channels.slice(window), refresh)
                }

                read(snapshotFlow { visibleWindow() }.first { !it.isEmpty() }, refresh = true)
                launch { snapshotFlow { visibleWindow() }.collect { read(it, refresh = false) } }
                while (true) {
                    delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
                    read(visibleWindow(), refresh = true)
                }
            }
        }
    }
    BackHandler { onDismiss() }

    Box(modifier = modifier.fillMaxSize().modalScrim(strength = 0.58f)) {
        Column(
            modifier = Modifier
                .align(if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart)
                .fillMaxHeight()
                .width(380.dp)
                .roundedPanel(radius = 22.dp, fillColor = ContentPanelFill, surface = GlassSurface.DIALOGS)
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key.horizontalDirection(layoutDirection) == dismissDirection) {
                        // Pushing outward from the Start panel opens categories when they are wired;
                        // pushing outward from the End panel closes it. Back always closes.
                        if (!alignEnd && onOpenCategories != null) onOpenCategories() else onDismiss()
                        true
                    } else false
                }
                .padding(vertical = 18.dp),
        ) {
            Text(
                title ?: stringResource(CoreR.string.content_channel_overlay_title),
                style = MaterialTheme.typography.titleMedium,
                color = colors.primary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(channels, key = { it.id }, contentType = { "channel" }) { ch ->
                    val isCurrent = ch.id == currentId
                    val onRowClick = remember(ch, onSelect) { { onSelect(ch) } }
                    ChannelRow(
                        channel = ch,
                        isCurrent = isCurrent,
                        nowTitle = nowPlaying[ch.id],
                        showNumber = showNumbers,
                        numberWidth = numberWidth,
                        providerName = providerNames[ch.sourceId],
                        onClick = onRowClick,
                        modifier = Modifier
                            .then(if (ch.id == requestedId) Modifier.focusRequester(focusRequester) else Modifier)
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    focusedId = ch.id
                                    browsingId = ch.id
                                } else if (focusedId == ch.id) {
                                    focusedId = null
                                }
                            },
                    )
                }
            }
        }
    }
}

internal fun quickListFocusIndex(channelIds: List<Long>, browsingId: Long?, playingId: Long?): Int? {
    if (channelIds.isEmpty()) return null
    val browsed = channelIds.indexOfFirst { it == browsingId }
    return if (browsed >= 0) browsed else channelIds.indexOfFirst { it == playingId }.coerceAtLeast(0)
}

@Composable
private fun ChannelRow(
    channel: ChannelEntity,
    isCurrent: Boolean,
    onClick: () -> Unit,
    nowTitle: String? = null,
    showNumber: Boolean = true,
    numberWidth: androidx.compose.ui.unit.Dp,
    providerName: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = OwnTVTheme.colors
    FocusableSurface(
        onClick = onClick,
        selected = isCurrent,
        modifier = modifier.fillMaxWidth(),
    ) { focused ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            tv.own.owntv.ui.components.ChannelLogoTile(
                logoUrl = channel.displayLogoUrl,
                playlistLogoUrl = channel.logoUrl,
                sourceId = channel.sourceId,
                modifier = Modifier
                    .size(40.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)),
                fallback = {
                    OwnTVIcon(OwnTVIcon.LIVE_TV, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                },
            )
            // Fixed-width number strip, so names stay aligned whatever the digit count (see LiveScreen).
            if (showNumber) {
                tv.own.owntv.ui.components.ChannelNumberColumn(
                    number = channel.number,
                    color = colors.onSurfaceVariant,
                    width = numberWidth,
                )
            }
            // Name + (optional) current programme subtitle, shown only when guide data exists.
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    channel.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = when {
                        isCurrent -> colors.primary
                        focused -> colors.onSurface
                        else -> colors.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().then(
                        if (focused) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier,
                    ),
                )
                if (!nowTitle.isNullOrBlank()) {
                    Text(
                        nowTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            providerName?.let { ProviderChip(name = it, maxWidth = 104.dp, compact = true) }
        }
    }
}
