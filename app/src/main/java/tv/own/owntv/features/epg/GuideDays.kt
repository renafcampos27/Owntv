package tv.own.owntv.features.epg

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tv.own.owntv.R
import tv.own.owntv.core.database.entity.EpgProgrammeEntity
import tv.own.owntv.ui.components.OwnTVButton
import tv.own.owntv.ui.components.OwnTVButtonStyle
import tv.own.owntv.ui.theme.PopupFontTheme
import tv.own.owntv.ui.components.dialogPanel
import tv.own.owntv.ui.components.modalScrim
import tv.own.owntv.ui.components.trapAllFocusExit
import tv.own.owntv.ui.format.rememberBestDateFormatter
import tv.own.owntv.ui.theme.OwnTVTheme
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A calendar day the guide can show: its first instant and how many days it is from today. */
internal data class GuideDay(val startMs: Long, val fromToday: Int)

/** Every calendar day the guide window touches as the viewer's clock sees it, the latest first. */
internal fun guideDays(windowStart: Long, windowEnd: Long, now: Long, zone: ZoneId): List<GuideDay> {
    if (windowEnd <= windowStart) return emptyList()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val first = Instant.ofEpochMilli(windowStart).atZone(zone).toLocalDate()
    val last = Instant.ofEpochMilli(windowEnd - 1).atZone(zone).toLocalDate()
    return generateSequence(last) { it.minusDays(1) }.takeWhile { !it.isBefore(first) }
        .map { GuideDay(it.atStartOfDay(zone).toInstant().toEpochMilli(), ChronoUnit.DAYS.between(today, it).toInt()) }
        .toList()
}

/** How many calendar days [timeMs] is from today. */
internal fun guideDayFromToday(timeMs: Long, now: Long, zone: ZoneId): Int = ChronoUnit.DAYS.between(
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), Instant.ofEpochMilli(timeMs).atZone(zone).toLocalDate()).toInt()

/** How much of each programme of one channel was watched, by programme start: up to 1, which is to the end. */
internal fun seenShares(
    programmes: List<EpgProgrammeEntity>,
    channelId: Long,
    marks: Map<Pair<Long, Long>, ReplayPositionStore.Entry>,
): Map<Long, Float> {
    if (marks.isEmpty()) return emptyMap()
    val shares = HashMap<Long, Float>()
    for (p in programmes) {
        val mark = marks[channelId to p.startMs] ?: continue
        val length = p.stopMs - p.startMs
        if (length <= 0) continue
        shares[p.startMs] = if (mark.done) 1f else ((mark.atMs - p.startMs).toFloat() / length).coerceIn(0f, 1f)
    }
    return shares
}

/** Today, yesterday and tomorrow by name; any other day by its weekday and date. */
@Composable
internal fun guideDayLabel(day: GuideDay, skeleton: String): String = when (day.fromToday) {
    0 -> stringResource(R.string.guide_day_today)
    -1 -> stringResource(R.string.guide_day_yesterday)
    1 -> stringResource(R.string.guide_day_tomorrow)
    // Noon keeps the label on the right day when the clocks change.
    else -> rememberBestDateFormatter(skeleton)(day.startMs + 12 * 3_600_000L).replaceFirstChar { it.titlecase() }
}

/** Pick the day to look at, instead of stepping back one day at a time. */
@Composable
internal fun GuideDayDialog(days: List<GuideDay>, current: Int, onPick: (GuideDay) -> Unit, onDismiss: () -> Unit) {
    val colors = OwnTVTheme.colors
    val focus = remember { FocusRequester() }
    val shown = days.indexOfFirst { it.fromToday == current }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (shown - 2).coerceAtLeast(0))
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = onDismiss) {
        BackHandler { onDismiss() }
        PopupFontTheme(fontScale = 0.7f) {
            Box(Modifier.fillMaxSize().modalScrim().trapAllFocusExit().focusGroup(), contentAlignment = Alignment.Center) {
                Column(Modifier.dialogPanel(width = 340.dp, corner = 16.dp, padding = 18.dp, scroll = false)) {
                    Text(stringResource(R.string.guide_day_title), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Spacer(Modifier.height(12.dp))
                    LazyColumn(Modifier.heightIn(max = 300.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(days, key = { _, day -> day.startMs }) { index, day ->
                            OwnTVButton(
                                guideDayLabel(day, "EEEEdMMM"), onClick = { onPick(day) }, compact = true,
                                style = if (index == shown) OwnTVButtonStyle.PRIMARY else OwnTVButtonStyle.SECONDARY,
                                modifier = if (index == shown) Modifier.fillMaxWidth().focusRequester(focus) else Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}
