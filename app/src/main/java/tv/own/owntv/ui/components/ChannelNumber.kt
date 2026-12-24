package tv.own.owntv.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.own.owntv.ui.theme.TabularDigits

/** Width of the channel-number strip. Fits four digits at [MaterialTheme.typography.bodyMedium]. */
private val NumberColumnWidth = 44.dp

/** Digits the strip must hold for [numbers]; never under three, so short lists keep a steady strip. */
internal fun channelNumberDigits(numbers: Sequence<Int?>): Int =
    maxOf(3, numbers.maxOfOrNull { it?.toString()?.length ?: 0 } ?: 0)

/** Strip width that holds [digits] digits in the user's own typeface and text size. */
@Composable
fun channelNumberWidth(digits: Int): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TabularDigits)
    return remember(measurer, density, style, digits) {
        with(density) { measurer.measure("0".repeat(digits), style, maxLines = 1).size.width.toDp() } + 2.dp
    }
}

/**
 * The provider channel number, drawn as a fixed-width right-aligned strip that sits ahead of the
 * channel name in a list row.
 *
 * Fixed width and right alignment are the whole point: a list mixing "7" with "101" would otherwise
 * start every name at a different x, and the column of names reads as ragged while scrolling. For the
 * same reason a channel with **no** number still reserves the strip rather than collapsing it —
 * partially-numbered playlists keep their names aligned.
 *
 * Callers gate visibility themselves (Settings → "Channel numbers"); this draws whenever composed.
 */
@Composable
fun ChannelNumberColumn(number: Int?, color: Color, modifier: Modifier = Modifier, width: Dp = NumberColumnWidth) {
    Box(modifier.width(width), contentAlignment = Alignment.CenterEnd) {
        if (number != null) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TabularDigits),
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}
